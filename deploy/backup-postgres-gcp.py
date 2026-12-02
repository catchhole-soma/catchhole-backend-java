#!/usr/bin/env python3
"""Memory-bounded PostgreSQL backups. Never print database or notification secrets."""

import argparse
import fcntl
import hashlib
import json
import os
import re
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import quote, urlencode, urlsplit
from urllib.request import Request, urlopen

CHUNK = 1024 * 1024


class BackupError(Exception):
    pass


def memory_available():
    path = Path("/proc/meminfo")
    if path.exists():
        for line in path.read_text().splitlines():
            if line.startswith("MemAvailable:"):
                return int(line.split()[1]) * 1024
    return None


def check_memory():
    available = memory_available()
    if available is not None and available < 96 * 1024 * 1024:
        raise BackupError("LOW_AVAILABLE_MEMORY")


@contextmanager
def memory_guard():
    stopped = threading.Event()
    reason = ["BACKUP_INTERRUPTED"]

    def interrupt(_signum, _frame):
        raise BackupError(reason[0])

    def watch():
        while not stopped.wait(1):
            try:
                check_memory()
            except Exception:
                reason[0] = "LOW_AVAILABLE_MEMORY"
                if not stopped.is_set():
                    os.kill(os.getpid(), signal.SIGTERM)
                return

    original = {sig: signal.signal(sig, interrupt) for sig in (signal.SIGTERM, signal.SIGINT)}
    watcher = threading.Thread(target=watch, daemon=True)
    watcher.start()
    try:
        yield
    finally:
        stopped.set()
        watcher.join(timeout=2)
        for sig, handler in original.items():
            signal.signal(sig, handler)


def digest(stream):
    size, checksum = 0, hashlib.sha256()
    for block in iter(lambda: stream.read(CHUNK), b""):
        size += len(block)
        checksum.update(block)
    return size, checksum.hexdigest()


def write_metrics(path, attempt, success):
    previous = {}
    if path.exists():
        for line in path.read_text().splitlines():
            fields = line.split()
            if len(fields) == 2 and fields[0].startswith("catchhole_db_backup_"):
                previous[fields[0]] = int(fields[1])
    prefix = "catchhole_db_backup_"
    last_success = attempt if success is True else previous.get(prefix + "last_success_timestamp_seconds", 0)
    result = previous.get(prefix + "last_run_success", 0) if success is None else int(success)
    content = (f"{prefix}last_success_timestamp_seconds {last_success}\n"
               f"{prefix}last_attempt_timestamp_seconds {attempt}\n"
               f"{prefix}last_run_success {result}\n")
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(content)
    temporary.chmod(0o644)
    os.replace(temporary, path)


def try_write_metrics(path, attempt, success):
    try:
        write_metrics(path, attempt, success)
    except (OSError, ValueError):
        # Telemetry failure must neither suppress an alert nor prevent a backup.
        pass


def encrypt_process(args, destination, password, log):
    """Pipe an export through encryption, hashing without retaining the plaintext."""
    producer = encryptor = None
    try:
        with destination.open("xb") as output:
            producer = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=log)
            encryptor = subprocess.Popen(
                ["openssl", "enc", "-aes-256-cbc", "-salt", "-pbkdf2", "-iter", "200000",
                 "-pass", "file:" + str(password)],
                stdin=subprocess.PIPE, stdout=output, stderr=log,
            )
            checksum, size = hashlib.sha256(), 0
            for block in iter(lambda: producer.stdout.read(CHUNK), b""):
                check_memory()
                size += len(block)
                checksum.update(block)
                encryptor.stdin.write(block)
            producer.stdout.close()
            encryptor.stdin.close()
            if producer.wait(timeout=60) != 0 or encryptor.wait(timeout=60) != 0:
                raise BackupError("DATABASE_EXPORT_FAILED")
        with destination.open("rb") as ciphertext:
            encrypted_size, encrypted_hash = digest(ciphertext)
        return {"plainBytes": size, "plainSha256": checksum.hexdigest(),
                "bytes": encrypted_size, "sha256": encrypted_hash}
    except (OSError, subprocess.SubprocessError):
        raise BackupError("DATABASE_EXPORT_FAILED") from None
    finally:
        for process in (producer, encryptor):
            if process is not None and process.poll() is None:
                process.kill()
                process.wait()
            if process is not None:
                for stream in (process.stdin, process.stdout):
                    if stream is not None:
                        try:
                            stream.close()
                        except OSError:
                            pass


def wrap_password(password, certificate, destination):
    result = subprocess.run(
        ["openssl", "pkeyutl", "-encrypt", "-certin", "-inkey", str(certificate),
         "-in", str(password), "-out", str(destination),
         "-pkeyopt", "rsa_padding_mode:oaep", "-pkeyopt", "rsa_oaep_md:sha256"],
        capture_output=True, timeout=30,
    )
    if result.returncode:
        raise BackupError("KEY_WRAP_FAILED")


def metadata_token():
    request = Request(
        "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token",
        headers={"Metadata-Flavor": "Google"},
    )
    with urlopen(request, timeout=10) as response:
        return json.load(response)["access_token"]


class GcsStore:
    def __init__(self, bucket, token_provider=metadata_token, base_url="https://storage.googleapis.com"):
        self.bucket, self.token_provider, self.base_url = bucket, token_provider, base_url

    def put_verified(self, path, name):
        with path.open("rb") as stream:
            size, checksum = digest(stream)
        token = self.token_provider()
        url = self.base_url + "/upload/storage/v1/b/" + quote(self.bucket, safe="") + "/o?"
        url += urlencode({"uploadType": "resumable", "ifGenerationMatch": "0"})
        request = Request(url, data=json.dumps({"name": name}).encode(), method="POST",
                          headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        with urlopen(request, timeout=30) as response:
            upload = response.headers["Location"]
        # A resumable URL is a credential. Neither log it nor send it to another host.
        if urlsplit(upload)[:2] != urlsplit(self.base_url)[:2]:
            raise BackupError("INVALID_UPLOAD_DESTINATION")
        with path.open("rb") as stream:
            request = Request(upload, data=stream, method="PUT",
                              headers={"Content-Length": str(size), "Content-Type": "application/octet-stream"})
            with urlopen(request, timeout=900) as response:
                uploaded = json.load(response)
        generation = uploaded["generation"]
        url = self.base_url + "/storage/v1/b/" + quote(self.bucket, safe="")
        url += "/o/" + quote(name, safe="") + "?" + urlencode({"alt": "media", "generation": generation})
        request = Request(url, headers={"Authorization": "Bearer " + self.token_provider()})
        with urlopen(request, timeout=900) as response:
            remote_size, remote_hash = digest(response)
        if int(uploaded["size"]) != size or remote_size != size or remote_hash != checksum:
            raise BackupError("GCS_READBACK_MISMATCH")
        return {"object": name, "generation": generation, "bytes": size, "sha256": checksum}


def pg_command(args, program, *options):
    # The existing PostgreSQL local socket authenticates the host's maintenance role.
    # No connection URL, password argument or new database role is needed.
    return ["docker", "exec", "-i", "-e", "PGOPTIONS=-c default_transaction_read_only=on -c work_mem=2MB",
            "-e", "PGAPPNAME=" + args.application_name,
            args.container, program, "--username=" + args.user, *options]


def cancel_backup_sessions(args):
    """Cancel only this backup's uniquely named database sessions, never app sessions."""
    tag = args.application_name
    if not re.fullmatch(r"catchhole_backup_[a-f0-9]{32}", tag):
        return False
    base = ["docker", "exec", "-i", args.container, "psql", "--username=" + args.user,
            "--dbname=postgres", "-X", "-qAt", "-v", "ON_ERROR_STOP=1", "-c"]
    predicate = "application_name='" + tag + "' AND pid<>pg_backend_pid()"
    try:
        result = subprocess.run(base + ["SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE " + predicate],
                                stdin=subprocess.DEVNULL, capture_output=True, timeout=15)
        if result.returncode:
            return False
        for _ in range(5):
            result = subprocess.run(base + ["SELECT count(*) FROM pg_stat_activity WHERE " + predicate],
                                    stdin=subprocess.DEVNULL, capture_output=True, timeout=10)
            if result.returncode == 0 and result.stdout.strip() == b"0":
                return True
            time.sleep(1)
    except (OSError, subprocess.SubprocessError):
        pass
    return False


def snapshot_metadata(args, log):
    process = subprocess.Popen(
        pg_command(args, "psql", "--dbname=" + args.database, "-X", "-qAt", "-v", "ON_ERROR_STOP=1"),
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, text=True, bufsize=1,
    )
    try:
        process.stdin.write("BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;\nSELECT pg_export_snapshot();\n")
        process.stdin.flush()
        snapshot = process.stdout.readline().strip()
        if not snapshot or any(c not in "0123456789ABCDEF-" for c in snapshot):
            raise BackupError("SNAPSHOT_UNAVAILABLE")
        process.stdin.write(r"""SELECT format('SELECT json_build_object(''kind'',''table'',''schema'',%L,''name'',%L,''rows'',count(*)) FROM %I.%I;',schemaname,tablename,schemaname,tablename) FROM pg_tables WHERE schemaname='public' ORDER BY tablename
\gexec
SELECT format('SELECT json_build_object(''kind'',''sequence'',''schema'',%L,''name'',%L,''last_value'',last_value,''is_called'',is_called) FROM %I.%I;',schemaname,sequencename,schemaname,sequencename) FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename
\gexec
SELECT json_build_object('kind','extensions','extensions',json_agg(json_build_object('name',extname,'version',extversion))) FROM pg_extension;
SELECT json_build_object('kind','database','name',datname,'encoding',pg_encoding_to_char(encoding),'collate',datcollate,'ctype',datctype,'owner',pg_get_userbyid(datdba)) FROM pg_database WHERE datname=current_database();
SELECT json_build_object('kind','complete');
""")
        process.stdin.flush()
        rows = []
        while True:
            line = process.stdout.readline()
            if not line:
                raise BackupError("SNAPSHOT_METADATA_FAILED")
            row = json.loads(line)
            if row.get("kind") == "complete":
                break
            rows.append(row)
        return process, snapshot, rows
    except Exception:
        process.kill()
        process.wait()
        for stream in (process.stdin, process.stdout):
            try:
                stream.close()
            except OSError:
                pass
        raise


def check_config(args, notification=True):
    check_memory()
    for executable in ("docker", "openssl"):
        if shutil.which(executable) is None:
            raise BackupError("REQUIRED_EXECUTABLE_MISSING")
    if not args.certificate.is_file():
        raise BackupError("RECIPIENT_CERTIFICATE_MISSING")
    result = subprocess.run(["openssl", "x509", "-in", str(args.certificate), "-noout"],
                            capture_output=True, timeout=10)
    if result.returncode:
        raise BackupError("RECIPIENT_CERTIFICATE_INVALID")
    if notification:
        if not args.webhook.is_file() or args.webhook.stat().st_mode & 0o077:
            raise BackupError("PRIVATE_NOTIFICATION_CONFIGURATION_REQUIRED")
        url = urlsplit(args.webhook.read_text().strip())
        if url.scheme != "https" or url.hostname not in {"discord.com", "discordapp.com"} or not url.path.startswith("/api/webhooks/"):
            raise BackupError("INVALID_NOTIFICATION_CONFIGURATION")
    if shutil.disk_usage(args.workdir).free < 2 * 1024 ** 3:
        raise BackupError("INSUFFICIENT_BACKUP_DISK_SPACE")
    return {"recipientCertificateSha256": hashlib.sha256(args.certificate.read_bytes()).hexdigest()}


def backup(args):
    # Notification setup must not prevent an explicitly requested data backup.
    # Full scheduler readiness is checked separately by check-config.
    identity = check_config(args, notification=False)
    started = datetime.now(timezone.utc)
    backup_id = started.strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:12]
    args.application_name = "catchhole_backup_" + uuid.uuid4().hex
    prefix = "daily/postgresql/" + started.strftime("%Y/%m/%d/") + backup_id + "/"
    with tempfile.TemporaryDirectory(prefix="backup-", dir=args.workdir) as work, \
            tempfile.TemporaryDirectory(prefix="key-", dir=args.runtime) as keydir:
        work, keydir = Path(work), Path(keydir)
        password = keydir / "password"
        password.write_text(secrets.token_hex(32))
        wrap_password(password, args.certificate, work / "password.rsa")
        manifest = {"schemaVersion": 1, "backupId": backup_id, "database": args.database,
                    "startedUTC": started.isoformat(), **identity,
                    "encryption": {"cipher": "AES-256-CBC", "kdf": "PBKDF2-HMAC-SHA256", "iterations": 200000,
                                   "keyWrap": "RSA-OAEP-SHA256"},
                    "sequenceConsistency": "Sequences are not MVCC; values may advance during live backups."}
        with (work / "private.log").open("wb") as log:
            try:
                session, snapshot, rows = snapshot_metadata(args, log)
                try:
                    database = encrypt_process(
                        pg_command(args, "pg_dump", "--dbname=" + args.database,
                                   "--format=custom", "--compress=6", "--snapshot=" + snapshot),
                        work / "database.enc", password, log,
                    )
                finally:
                    session.stdin.write("ROLLBACK;\n\\q\n")
                    session.stdin.flush()
                    session.communicate(timeout=30)
                if session.returncode:
                    raise BackupError("SNAPSHOT_SESSION_FAILED")
                roles = encrypt_process(pg_command(args, "pg_dumpall", "--roles-only"),
                                        work / "roles.enc", password, log)
                # Counts refer to the dump's exported snapshot, not a later live query.
                (keydir / "metadata.json").write_text(json.dumps(rows))
                metadata = encrypt_process(["cat", str(keydir / "metadata.json")],
                                           work / "metadata.enc", password, log)
            except Exception:
                if not cancel_backup_sessions(args):
                    raise BackupError("BACKUP_SESSION_CLEANUP_FAILED") from None
                raise
        password.unlink()
        store = GcsStore(args.bucket)
        manifest["files"] = {}
        for filename, detail in (("password.rsa", {}), ("database.enc", database),
                                 ("roles.enc", roles), ("metadata.enc", metadata)):
            manifest["files"][filename] = {**detail, **store.put_verified(work / filename, prefix + filename)}
        manifest["completedUTC"] = datetime.now(timezone.utc).isoformat()
        (work / "manifest.json").write_text(json.dumps(manifest, indent=2))
        # A manifest denotes a complete, independently read-back-verified backup.
        commit = store.put_verified(work / "manifest.json", prefix + "manifest.json")
        return {"state": "BACKUP_VERIFIED", "backupId": backup_id, "manifest": commit["object"],
                "encryptedDatabaseBytes": database["bytes"], **identity}


def notify_failure(args):
    # Used only by systemd OnFailure. No test messages or successful-backup messages.
    webhook = args.webhook.read_text().strip()
    try_write_metrics(args.metrics, int(time.time()), False)
    request = Request(webhook, method="POST", headers={"Content-Type": "application/json"},
                      data=json.dumps({"content": "CatchHole GCP DB 일일 백업 실패. catchhole-db-backup.service 로그를 확인해 주세요.",
                                       "allowed_mentions": {"parse": []}}).encode())
    with urlopen(request, timeout=15) as response:
        if response.status not in (200, 204):
            raise BackupError("FAILURE_NOTIFICATION_FAILED")
    return {"state": "FAILURE_NOTIFICATION_SENT"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("check-config", "backup", "notify-failure"))
    parser.add_argument("--bucket", default="catchhole-prod-backups-20261129")
    parser.add_argument("--database", default="catchhole")
    parser.add_argument("--user", default="migration_admin")
    parser.add_argument("--container", default="catchhole-postgres")
    parser.add_argument("--certificate", type=Path, default=Path("/etc/catchhole-backup/transfer-certificate.pem"))
    parser.add_argument("--webhook", type=Path, default=Path("/etc/catchhole-backup/discord-webhook"))
    parser.add_argument("--workdir", type=Path, default=Path("/var/lib/catchhole-db-backup"))
    parser.add_argument("--runtime", type=Path, default=Path("/run/catchhole-db-backup"))
    parser.add_argument("--metrics", type=Path, default=Path("/var/lib/node_exporter/textfile_collector/catchhole-db-backup.prom"))
    args = parser.parse_args()
    os.umask(0o077)
    attempt = int(time.time())
    try:
        if args.mode == "check-config":
            result = {"state": "CONFIG_VALID", **check_config(args)}
        elif args.mode == "notify-failure":
            result = notify_failure(args)
        else:
            with memory_guard(), (args.runtime / "backup.lock").open("a") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                try_write_metrics(args.metrics, attempt, None)
                result = backup(args)
                try_write_metrics(args.metrics, attempt, True)
        print(json.dumps(result, sort_keys=True))
        return 0
    except BackupError as exc:
        print(json.dumps({"state": "FAILED", "code": str(exc)}))
    except Exception:
        print(json.dumps({"state": "FAILED", "code": "BACKUP_OPERATION_FAILED"}))
    if args.mode == "backup":
        try_write_metrics(args.metrics, attempt, False)
    return 2


if __name__ == "__main__":
    sys.exit(main())

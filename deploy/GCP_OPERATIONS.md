# GCP 운영 배포와 DB 백업

CatchHole 운영 환경은 GCP 서울 리전의 API 두 대, Worker, PostgreSQL, Redis, 모니터링 VM으로 구성된다. VM 관리는 IAP를 사용한다. 외부 HTTPS 요청은 Google 로드밸런서를 거쳐 API VM의 Caddy에 전달된다. 원고 객체는 버전 관리가 활성화된 S3에 저장된다.

## API

API 배포 디렉터리는 `/opt/catchhole`이다. 두 노드에 같은 API 이미지 태그와 아래 순서의 Compose 파일을 사용한다. API 2에는 주기 작업이 중복 실행되지 않도록 [두 번째 노드 설정](compose.api.secondary.yml)을 마지막에 추가한다.

1. [기본 API](compose.api.prod.yml)
2. [공유 Redis](compose.api.shared-redis.yml)
3. [로드밸런서 프록시의 기본 구성](compose.api.alb.yml)
4. [GCP 설정](compose.api.gcp.yml)과 [GCP Caddyfile](Caddyfile.gcp)

`ALB_TARGET_BIND_ADDRESS`에는 각 API VM의 사설 주소를, `ALB_SUBNET_CIDRS`에는 운영에서 허용한 Google 프록시 주소 범위와 로드밸런서 공인 IP의 `/32`를 넣는다. 이 변수명은 프록시 기본 구성과 공유한다. Worker의 내부 API 요청은 API VM의 사설 8080으로 연결한다.

공유 Redis 주소·포트는 [API 환경변수 예시](api.env.example)를 따르고 실제 환경설정은 서버의 `api.env`와 `s3.env`에 둔다. `s3.env`에는 Spring의 S3 전용 자격을 설정한다. 아래 명령은 환경변수를 렌더링해 출력하지 않고 Compose 구성을 검사한다.

```sh
cd /opt/catchhole
docker compose --env-file api.env --env-file s3.env \
  -f compose.api.prod.yml -f compose.api.shared-redis.yml \
  -f compose.api.alb.yml -f compose.api.gcp.yml config --quiet
```

API 2에서는 `config --quiet` 앞에 `-f compose.api.secondary.yml`을 추가한다. 노드 교체 때는 로드밸런서 대상 제외와 연결 종료 대기, 기동 상태와 `/actuator/health` 확인, 대상 재등록을 한 대씩 수행한다. `main`의 GHCR 이미지 발행과 GCP VM 배포는 별도다. 현재 AWS API 배포 workflow는 비활성화돼 있고 GCP 자동 순차 배포는 검증 전이다.

## Worker와 색인

[GCP 실행 어댑터](manage-ai-runtime-gcp.py)는 지정한 AI release와 원본 실행기의 SHA-256을 대조한 뒤 실행한다. 기존 release의 기본 Compose에 [Worker 설정](compose.worker.gcp.yml)과 [색인 설정](compose.retrieval.gcp.yml)을 각각 합친다. `worker.env`, `retrieval.env`, 읽기 권한의 S3 자격만 담은 `s3-worker.env`는 서버의 비공개 배포 경로에 둔다.

```sh
sudo -u ubuntu python3 /opt/catchhole/manage-ai-runtime-gcp.py validate \
  --directory /opt/catchhole \
  --release /opt/catchhole/releases/2224096347a5a4981fa369313afaa3c516ae95ee
systemctl status catchhole-retrieval-backfill-gcp.timer
journalctl -u catchhole-retrieval-backfill-gcp.service -n 30
```

색인은 Worker VM의 [systemd 서비스](catchhole-retrieval-backfill-gcp.service)와 [타이머](catchhole-retrieval-backfill-gcp.timer)로 5분마다 실행한다. 두 유닛은 Worker VM의 `/etc/systemd/system`에서 관리한다. release를 교체할 때는 어댑터가 기대하는 release와 원본 해시, 서비스가 사용하는 경로를 함께 검증한다.

## PostgreSQL 백업

DB VM의 [백업 스크립트](backup-postgres-gcp.py)는 같은 PostgreSQL 스냅샷에서 행 수와 논리 덤프를 얻고, 덤프·역할·대조 메타데이터를 스트리밍 암호화한다. DB VM 서비스 계정으로 GCS에 저장해 다시 읽은 파일의 SHA-256을 검증한 뒤 `manifest.json`을 마지막에 쓴다. 완료된 백업은 `daily/postgresql/YYYY/MM/DD/<backup-id>/` 아래에 있다.

DB VM의 `/opt/catchhole`에 스크립트를, `/etc/systemd/system`에 [서비스](catchhole-db-backup.service), [타이머](catchhole-db-backup.timer), [실패 알림 서비스](catchhole-db-backup-notify.service)를 설치한다. `/etc/catchhole-backup`의 복구용 공개 인증서와 알림 설정은 운영 비공개 경로에서 관리한다. 복호화 개인키는 승인된 복구 환경에서만 사용한다. 백업은 매일 04:10 KST부터 최대 60초 분산해 시작하며, 가용 메모리가 96MiB 아래로 내려가면 이 백업의 PostgreSQL 세션만 정리한다. 새 VM에서 사전 확인을 실행할 때는 systemd 작업 디렉터리인 `/var/lib/catchhole-db-backup`을 먼저 root 소유 권한 0700으로 만든다.

```sh
sudo python3 /opt/catchhole/backup-postgres-gcp.py check-config
systemctl list-timers catchhole-db-backup.timer
systemctl status catchhole-db-backup.service
journalctl -u catchhole-db-backup.service -n 30
```

node_exporter는 `/var/lib/node_exporter/textfile_collector`에서 성공 시각, 마지막 시도 시각, 마지막 결과를 수집한다. Prometheus에서 `catchhole_db_backup_last_success_timestamp_seconds`, `catchhole_db_backup_last_attempt_timestamp_seconds`, `catchhole_db_backup_last_run_success`를 확인한다. 실패 시 systemd 서비스에서 기존 인프라 Discord 알림을 보낸다.

### 복구 검증

1. 별도 VM에 운영과 호환되는 PostgreSQL 및 pgvector를 준비한다. GCS의 완료 manifest와 그 manifest가 지정한 객체를 같은 세대로 내려받고 파일 크기·SHA-256, 수신 인증서 지문을 대조한다.
2. 승인된 개인키로 `password.rsa`를 RSA-OAEP/SHA-256으로 복호화한다. 덤프·역할·대조 메타데이터는 manifest에 기록된 AES-256-CBC와 PBKDF2-HMAC-SHA256 조건으로 스트리밍 복호화해 평문 SHA-256도 대조한다. 별도 검증 DB에 필요한 역할과 확장을 준비한 뒤 덤프를 `pg_restore`로 복구한다. 복호화와 복구의 종료 코드를 각각 확인한다.
3. 복구 DB의 표 행 수를 같은 백업의 대조 메타데이터와 확인한다. 시퀀스는 덤프에 기록된 값과 복구한 기본키 최댓값을 함께 대조한다. 확장 버전과 검증 결과를 기록하고 임시 복구 DB와 복호화 비밀을 정리한다.

GCS 논리 백업과 데이터 디스크 스냅샷은 보존 정책을 각각 확인한다. 운영 복구 근거에는 사용한 완료 manifest와 대상 객체의 세대를 기록한다.

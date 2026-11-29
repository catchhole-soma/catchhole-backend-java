# GCP 이전 기록 — 2026-11-29

**2026-11-29 23:28 KST에 운영 API와 모니터링 도메인을 GCP로 전환했다.** 일반 DNS 경로의 HTTPS와 인증 조회가 성공했다. Spring 두 대와 기존 Worker 11개 프로세스가 실행 중이며, 같은 앱 이미지로 198화 조회 18종과 새 시험 작품 1화 분석을 확인했다. GCP 알림과 일일 백업 타이머를 적용했고, 첫 백업의 별도 DB 복구도 대조했다. 11월 30일 00:44 KST에 과거 Prometheus의 Grafana 조회 연결까지 마쳤다. (나) 부하 측정은 하지 않았다. main에는 병합·푸시하지 않는다.

## AWS 삭제 전 보존과 최종 전환

사용자에게 AWS 계정 삭제까지 약 80분 남았다는 안내를 받은 뒤, 60분 이내 보존을 우선했다. 22:39 KST에 AWS의 새 쓰기·Worker·Spring을 중단하고 최종 DB와 상태를 보존했다. AWS용 API·Worker 배포 workflow도 비활성화했다. 서버 원본 파일과 AWS 자원을 삭제하지 않았다.

23:00:30 KST에 Mac 사본을 독립적으로 다시 해시 검증했다. 보존 마감 23:27보다 약 26분 빨랐다. 최종 DB, 호스트 설정·로그·Worker 상태, Prometheus·Grafana, S3·CloudWatch 자료를 합친 43개 주요 보존 파일은 4,594,692,797바이트이며 SHA-256이 모두 일치했다. 중간·최종 사본이 함께 포함된 용량으로, 순수 사용자 데이터 크기가 아니다. 암호화 자료는 별도 GCP 백업 버킷에도 보관했다.

| 검증 | 결과 |
| --- | --- |
| 쓰기 중단 후 DB | 내보내기 107.612초, 덤프 685,268,094바이트, GCP 복구 684초 |
| 최종 데이터 대조 | 88개 표 행 수·시퀀스 4개 모두 일치, PostgreSQL 16.14 / vector 0.8.2 |
| Worker 상태 | 파일 11개·SQLite 3개 무결성 및 소유권 검증. 타깃 DB 연결 메타데이터 두 파일만 새 설정으로 변환 |
| Redis | 최종 235바이트 RDB 복구. 키 1개의 값 해시와 절대 만료 시각 일치 |
| 원고 S3 | 8,110개 버전·현재 8,079개·487,120,638바이트. 기존 null 버전 예외 542개를 제외한 새 차이 없음 |
| Prometheus 원자료 | 26개 블록과 WAL/head를 별도 GCP 컨테이너에서 실제 복구. 과거 및 최신 WAL 구간 조회 성공, 복구 경고·손상 0 |
| CloudWatch | 188개 지표·통계 조합의 세 해상도 구간, 2,170,937개 원시 점. 해상도 구간 중복 포함. PI 집계 별도 보존 |

보존 근거는 비공개 실행 폴더의 `PRESERVATION-COMPLETE.json`, `urgent-db/final/`, `urgent-hosts/`, `urgent-monitoring/`, `urgent-s3/`, `urgent-cloudwatch/`에 있다. RSA 복호화 키는 Mac의 비공개 `secrets/transfer-private.pem`에만 두고 저장소에는 넣지 않는다. GCS의 `urgent-20261129/` 보존 자료는 일일 백업과 분리한다.

23:42~23:48 KST 재확인에서도 43개 파일의 크기·SHA-256이 모두 일치했고, RSA로 감싼 키 42개를 모두 복호화했다. 새 S3의 기존 8,110개 버전은 누락·변경 0이며, 1화 기능 확인으로 생긴 2개 버전을 더해 8,112개가 있었다. 이 자료의 복구에는 옛 AWS 계정 접속이 필요하지 않다.

보존 한계도 남긴다. 과거 Tempo 목록의 45개 키는 보존 시작 때 이미 S3에 없었으므로 해당 객체 내용은 복구하지 못했다. compaction 등 원인은 확정하지 않았다. 조회 권한이 없는 AWS 리전·일부 IAM 상세는 조사 완료로 기록하지 않는다. 실제 서비스 자료의 보존 증거와 계정 전체의 전수 조사 여부를 구별한다.

최종 복구 뒤 작은 초기 통계(`default_statistics_target=1`)로 88개 표를 ANALYZE했고, 임시로 껐던 autovacuum은 다시 켰다. 표준 통계 수준의 전체 ANALYZE는 아직 남아 있다. 향후 (나) 측정 전에 통계 수집을 끝내고 조건을 기록해야 한다. 원격 실행 도구가 Docker 표준입력 때문에 후속 명령을 누락한 것을 발견해, 전체 스크립트를 먼저 읽고 실행하도록 고쳤으며 autovacuum 상태를 별도 조회로 검증했다.

## 실제 기능 확인

- 최종 DB에서 기존 테스트 계정의 refresh 세션으로 로그인 토큰을 발급하고, 198화 작품 소유자와 일치함을 확인했다.
- 23:15:52~23:16:26 KST에 18개 조회를 경로별 한 번씩 실행해 18/18 정상 응답과 업무 데이터를 확인했다. 단건 0.054~3.857초였으며 부하 시험이나 p95 비교값이 아니다. 초기 사본에서 45초 제한에 걸렸던 배치 목록도 최종 복구·초기 통계 생성 뒤 2.127초에 응답했다. 이 차이를 코드 개선이나 통계만의 효과로 단정하지 않는다.
- 새 시험 작품에 원고 13,135바이트를 1화로 업로드했다. 분석은 23:16:48~23:21:02 KST, 253.835초 뒤 `SUCCEEDED`였고 자동 반영까지 완료했다. 인물 51명·세계관 설정 4개가 저장됐으며 인물 비교·세계관 비교·관계 실패는 모두 0이었다. 기존 198화·9화 작품은 수정하지 않았다.
- Worker 11개 프로세스의 실행 상태를 확인했고 관측 시점 OOM·재시작은 0이었다. 사용자 결정에 따라 동시 처리·장시간 안정성 시험은 하지 않았다.
- SMTP TLS 연결과 기존 자격 인증은 성공했다. 이메일·문자는 시험 발송하지 않았으므로 실제 수신까지 검증했다고 기록하지 않는다.
- 11월 30일 00:17 KST에 공용 세계관 이미지의 썸네일·원본 표본을 공개 API에서 읽었다. 28,334·98,376바이트, HTTP 200이었으며 두 파일 모두 카탈로그의 SHA-256과 일치했다. 이 표본 확인을 이미지 전체의 실호출 검증으로 확대하지 않는다.
- 가비아에서 인증서 확인 CNAME 두 건을 저장했고 Google 관리형 인증서가 `ACTIVE`, 두 도메인의 DNS 권한이 `AUTHORIZED`가 된 뒤 LB에 연결했다. 최초 주소 저장 오류는 설정 화면을 새로 불러온 후 해결했다.
- 23:28:48 KST에 권위 DNS 및 일반 요청에서 `api.catchhole.com`, `monitoring.catchhole.com` 모두 `8.233.1.101`을 확인했고 HTTPS 200·인증서 검증 성공이었다. 이후 인증 조회도 같은 주소에서 200이었다. 쓰기 중단부터 이 확인까지 약 50분이다.

## 구성

프로젝트는 `catchhole-prod-20261129`, 리전은 서울 `asia-northeast3`, 초기 배치는 `asia-northeast3-a` 한 존이다. VM에는 공인 IP가 없으며 IAP로 관리한다. 두 API로 한 노드씩 교체할 수 있지만 존 장애에 대비한 구성은 아니다.

| 역할 | VM | 메모리 | 사설 주소 | 디스크(pd-balanced) |
| --- | --- | ---: | --- | ---: |
| API 1 | e2-small | 2GiB | 10.0.0.10 | 20GiB |
| API 2 | e2-small | 2GiB | 10.0.0.11 | 20GiB |
| Worker | e2-small | 2GiB | 10.0.0.20 | 20GiB |
| PostgreSQL | e2-micro | 1GiB | 10.0.0.30 | OS 10GiB + 데이터 20GiB |
| Redis | e2-micro | 1GiB | 10.0.0.40 | 10GiB |
| 모니터링 | e2-small | 2GiB | 10.0.0.50 | 30GiB |

- 외부 HTTPS 로드밸런서: `8.233.1.101`. 고정 NAT 출구: `34.64.194.51`(실제 외부 요청으로 확인).
- Spring: `sha-682233b`, 실제 JVM `-Xms256m -Xmx1024m`. AWS의 1.5GiB 최대 힙과 다른 조건이다.
- Worker: `sha-2224096`, AWS 이미지와 다이제스트가 일치한다. 기존 11개 앱 컨테이너 구성과 동시성을 유지했다. 색인 진행 위치·예산을 보존하고 5분 주기 타이머를 재개했다.
- PostgreSQL: `pgvector/pgvector:0.8.2-pg16`, 실제 PostgreSQL 16.14 / vector 0.8.2, 시간대 Asia/Seoul, TLS, 최대 연결 100. `shared_buffers=128MB`, `work_mem=2MB`, `maintenance_work_mem=64MB`, `effective_cache_size=512MB`다. 앱 풀 크기는 바꾸지 않는다.
- Redis: `redis:7.4.10-alpine3.21`, 기존 인증·64MB/noeviction·비영속 설정. 쓰기 중단 후의 최종 카운터와 만료 시각을 다시 복원했다.
- 원고는 복제한 새 AWS S3에 둔다. 사용자의 별도 승인으로 Spring·Worker 전용 IAM 사용자와 키를 하나씩 발급했다. Spring은 대상 버킷 읽기·쓰기·버전 관리, Worker는 읽기만 가능하다. 값은 비공개 파일과 서버 env에만 둔다.

## 전환 전 사본 검증 기록

| 항목 | 결과와 범위 |
| --- | --- |
| 운영 DB 내보내기 | 읽기 전용 스냅샷, 112.669초, 압축 덤프 685,268,092바이트 |
| GCP DB 복구 | 1,348초(22분 28초), pg_restore 종료 코드 0 |
| 데이터 대조 | 같은 스냅샷의 88개 표 행 수 및 시퀀스 4개 모두 일치 |
| DB 용량 | 원본 2,297,822,231바이트, 복구 후 1,666,194,455바이트. 물리 파일 복사 아닌 논리 복구이며 행 수 일치와 구분한다 |
| 복구 메모리 | 198개 표본 중 가용 메모리 최소 178,958,336바이트(약 171MiB). 복구 중 PostgreSQL OOM 미관측 |
| Spring 기동 | 두 대 모두 기존 이미지 다이제스트 일치, 최대 힙 1GiB, DB·Redis health 정상 |
| 인증 | 사본에 복사한 기존 refresh 세션으로 새 토큰 발급 및 본인 조회 성공. 198화 fixture 소유자와 일치 |
| 한 API 제외 | API 1을 그룹에서 제외하고 정지한 뒤 API 2로 본인 조회 성공. 전후 합계 7건 성공, API 1 재기동·그룹 복귀 |
| 공개 경계 | health 200, 내부 API 403, Prometheus 경로 404, 무인증 본인 조회 401 |
| 모니터링 | 서버 6대·DB·Redis 수집 정상. 기존 Grafana 대시보드 4개와 알림 규칙 14개 보존. 새 LB의 HTTPS 경유 health 정상 |
| 설정 | 두 API의 Compose/Caddy 및 Worker·색인 Compose 검증 통과. 별도 읽기 전용 코드 리뷰에서 조치할 지적 없음 |

한 API 제외 확인은 공개 전 GCP 사본에서 제어한 경로 제거·수동 정지 시험이다. 자동 순차 배포나 갑작스러운 장애 중 무중단을 검증한 결과로 사용하지 않는다. 이후 회차 원문과 설정집 본문을 새 S3의 DB 저장 버전 번호로 읽어 해시를 대조했고, 최종 18종 조회 결과는 위에 별도로 기록했다. (나) 부하 측정은 하지 않았다.

사본 검증 때는 설정 가능한 정리·색인·알림 스케줄을 모두 껐다. `ChatDispatcher.recover`에는 끄는 속성이 없어 복구 대상 0건을 확인하고 24시간 간격으로 두었다. 실제 `scheduledtasks`에는 이 작업 하나가 있었으므로 스케줄러 0개라고 기록하지 않는다. 메일 목적지는 loopback, 문자·알림·챗봇 실행은 비활성화했고 인증 외 쓰기를 프록시에서 막았다. **운영 전환 때 이 clone overlay와 clone env를 제거했다.** API 1은 원래 주기 작업 설정, API 2만 secondary 설정을 사용하며 두 노드 모두 쓰기 가능한 Spring S3 자격을 사용한다.

큰 CMS 파일을 1GiB DB 호스트에서 복호화하던 도구가 복구 시작 전에 OOM 종료됐다. PostgreSQL은 계속 실행됐으며, 파일 전체를 버퍼링하지 않는 AES/PBKDF2 스트림과 RSA-OAEP로 감싼 무작위 비밀을 사용하는 방식으로 바꿨다. 암호문·복호화된 덤프의 SHA-256을 대조한 뒤 복구했다. 이 준비 실패와 이후 DB 복구 성공을 구분한다.

진단 예외에서 원본 DB 접속정보 일부가 출력된 일이 있어, GCP의 앱 DB 역할에는 새 비밀번호를 생성하고 대상 API·Worker 설정에만 반영했다. 이후 접속 예외 원문은 표시하지 않는다. AWS 운영 자격은 변경하지 않았다.

## 배포 파일 적용 경계

이전 당시 AWS 서버의 API 기본 Compose 3개는 이 브랜치의 파일과 일치했다. GCP에는 그 위에 [API overlay](compose.api.gcp.yml)를 추가하고 [GCP Caddyfile](Caddyfile.gcp)을 같은 배포 디렉터리에 둔다. `ALB_SUBNET_CIDRS`에는 Google 프록시 대역과 LB 공인 IP `/32`를 모두 넣는다. Worker는 공개 프록시를 거치지 않고 API 사설 8080을 쓴다.

아래는 비밀값을 출력하지 않는 설정 검증 명령이다. 실제 env 파일은 서버의 비공개 경로에만 둔다. API 2에만 secondary overlay를 추가하고, 사본에서는 두 대 모두 secondary 및 별도 clone 설정을 적용한다.

```sh
docker compose --env-file api.env --env-file s3.env \
  -f compose.api.prod.yml -f compose.api.shared-redis.yml \
  -f compose.api.alb.yml -f compose.api.gcp.yml config --quiet

docker compose --env-file worker.env --env-file s3-worker.env \
  -f compose.worker.prod.yml -f compose.worker.gcp.yml config --quiet

docker compose --env-file worker.env --env-file retrieval.env \
  --env-file s3-worker.env \
  -f compose.retrieval.prod.yml -f compose.retrieval.gcp.yml config --quiet
```

Worker/색인의 기본 Compose는 새 코드를 빌드하는 대신 실행 중이던 AI release의 파일을 사용한다. [GCP 실행 어댑터](manage-ai-runtime-gcp.py)가 원본 실행기의 SHA-256을 확인하고 Worker·색인에만 GCP overlay와 비공개 S3 env를 추가한다. 10개 실행 계약 검증과 실제 타깃 Compose·preflight·기동 검증을 통과했다. 실행 계약 검증 도구는 비공개 보존 폴더의 `evidence/runtime-contract-tests/`에 보존한다. AWS 배포 workflow 두 개는 비활성화했으며 GCP 자동 배포는 아직 만들지 않았다.

```sh
sudo -u ubuntu python3 /opt/catchhole/manage-ai-runtime-gcp.py deploy \
  --directory /opt/catchhole \
  --release /opt/catchhole/releases/2224096347a5a4981fa369313afaa3c516ae95ee
```

두 API는 한 대씩 동일한 Compose 조합으로 갱신한다. API 2에는 `-f compose.api.secondary.yml`을 추가한다. 실제 운영 배포 시에는 LB에서 대상 제외·연결 종료 대기·기동 확인·재등록을 구현해야 한다. 현재 수동 명령만으로 무중단 배포가 자동 보장된다고 간주하지 않는다.

## GCP DB 백업 방식

[백업 도구](backup-postgres-gcp.py)는 DB VM의 로컬 PostgreSQL 소켓으로 읽기 전용 스냅샷을 만들고, 같은 스냅샷의 88개 표 행 수와 `pg_dump`를 함께 보존한다. 덤프·역할·대조 메타데이터는 스트리밍 AES-256-CBC/PBKDF2로 암호화한다. 무작위 암호화 비밀은 복구용 공개 인증서의 RSA-OAEP로 감싸며, 복호화 개인키는 DB VM에 두지 않는다. 시퀀스는 MVCC 대상이 아니므로 복구 대조에는 덤프에 실제 기록된 `setval`과 복구한 표의 최댓값을 사용한다.

저장 경로는 백업 버킷의 `daily/postgresql/YYYY/MM/DD/<backup-id>/`다. 객체를 새 이름으로만 생성하고 내려받은 파일의 SHA-256을 대조한 뒤 `manifest.json`을 마지막에 저장한다. 완료 manifest의 암호문·평문 해시와 인증서 지문은 향후 복구할 파일·키를 식별하는 기준이다. 기존 긴급 보존 자료인 `urgent-20261129/`는 별도 경로에 유지한다.

GCS 논리 백업에는 자동 삭제 lifecycle를 추가하지 않았다. 아래의 **7일 보존은 DB 데이터 디스크 스냅샷만** 가리킨다. 논리 백업 보관량은 계속 증가하므로 보존기간을 별도로 결정할 때 `daily/postgresql/`과 긴급 보존 자료의 범위를 구분해야 한다.

[서비스](catchhole-db-backup.service)는 04:10 KST부터 최대 60초 분산한 [일일 타이머](catchhole-db-backup.timer)로 실행하도록 구성했다. 호스트 가용 메모리가 96MiB 미만이면 중단하고 이 실행의 고유 `PGAPPNAME`에 속한 세션만 종료한다. 세 지표(`catchhole_db_backup_last_success_timestamp_seconds`, `catchhole_db_backup_last_attempt_timestamp_seconds`, `catchhole_db_backup_last_run_success`)를 node_exporter textfile에 기록한다. systemd 실패는 기존 인프라 Discord로 통지하며 지표 파일을 쓸 수 없어도 통지를 시도한다. 시험 메시지는 보내지 않았다.

```sh
sudo python3 /opt/catchhole/backup-postgres-gcp.py check-config
systemctl status catchhole-db-backup.timer catchhole-db-backup.service
systemctl list-timers catchhole-db-backup.timer
```

최초 백업은 906초에 완료됐고 암호화 덤프 686,114,784바이트를 GCS에서 다시 읽어 검증했다. 최소 가용 메모리는 114,749,440바이트였으며 메모리 중단은 없었다. 관측 중 DB CPU는 약 93%까지 올라가고 PostgreSQL exporter 수집이 일시 실패했지만, 동시에 확인한 공개 health·본인·작품 목록 조회는 모두 200이었다. 이 관측을 지속 부하 안정성 검증으로 해석하지 않는다.

11월 30일 00:04:32 KST에 별도 검증 DB의 첫 복구는 가용 메모리 100,139,008바이트(약95.5MiB)로 96MiB 보호 기준에 걸려 중단됐다. 정확히 검증 DB·복구 프로그램·유지보수 사용자에 속한 세션 1개만 종료했고, 검증 DB 제거·운영 DB OID 유지·전역 autovacuum=on·잔여 검증 세션 0을 확인했다. 암호문·복호문 해시 검증은 통과했지만 이 첫 시도를 실제 데이터 복구 성공으로 기록하지 않는다. 중단 후 공개 health·본인 조회는 각각 0.091·0.081초에 200이었다. 당시 관측한 세션 3개의 backend_type을 저장하지 않았으므로 이들을 autovacuum으로 확정하지 않는다. 재시도는 검증 DB의 pre-data만 먼저 복구하고 그 안의 표·TOAST에만 autovacuum을 비활성화한 뒤 data/post-data를 순서대로 복구하는 방식으로 수행했다. 운영 DB와 전역 설정은 유지했다.

일회성 복구 도구는 `PGOPTIONS`의 application_name이 pg_restore 기본 이름으로 덮이는 것을 발견해 실제 세션을 확인하고 보호 대상을 보정했다. 수정한 도구는 `PGAPPNAME`을 사용한다. 저장소의 일일 백업 도구는 처음부터 `PGAPPNAME`을 사용하며 실제 DB의 읽기 전용 probe로 값 유지도 확인했다.

재시도는 1,202.254초에 실제 복구 대조를 마쳤다(data 959.897초, post-data 189.228초). 88개 표 행 수 불일치 0, 덤프에 기록한 시퀀스 4개 및 확장 버전 일치였고 각 시퀀스의 다음 값이 복구한 기본키 최댓값보다 컸다. 최소 가용 메모리는 128,684,032바이트(약122.7MiB)이며 보호 중단은 없었다. 검증용 DB·일회용 복호화 비밀을 제거했고 운영 DB OID와 전역 autovacuum=on을 유지했다. 이 재시도 결과를 운영 DB의 autovacuum 설정 변경이나 장시간 부하 시험으로 해석하지 않는다.

배포한 최신 백업 도구·unit 3개의 SHA-256은 저장소 파일과 일치한다. `check-config`와 `systemd-analyze verify`가 통과했고 타이머는 enabled/active이며 다음 실행은 2026-11-30 04:10:40 KST로 확인했다. 최초 백업 이후 보호·실패 통지 경로를 보완했으며 암호화 형식은 같다. 최신 설치본으로 정기 백업을 추가 실행한 것은 아니므로 예정된 첫 정기 실행 성공까지 확인했다고 쓰지 않는다.

DB node_exporter 한 개에 textfile collector 경로를 추가하고 같은 이미지 다이제스트로 재생성했다. PostgreSQL의 컨테이너 ID·시작 시각·재시작 횟수는 그대로였다. exporter와 Prometheus 모두 백업 성공 시각·시도 시각·결과의 세 지표를 수집했고, `node_textfile_scrape_error=0`이었다. 이후 백업 알림 3개를 활성화해 실제 평가의 health 정상·오류 없음을 확인했다.

비공개 `f1-backup/`에 첫 백업의 manifest·대조 메타데이터·복구 도구와 `F1-completion-summary.json`을 보존했다. `retry2-final-verification-result.json`, `retry2-restore-memory.jsonl`, `retry2-downloaded-evidence-manifest.json`이 복구 대조와 파일 검증 근거다. 부분 섹션 복구의 소비자는 종료 코드 0, 생산자는 파이프 종료와 부합하는 코드 1을 남겼다. 전체 평문·암호문 해시와 data 단계의 복호화 종료 코드 0을 별도로 확인했고, 복호화 손상·pg_restore 오류 로그는 없었다. 단계별 stderr 구분 표시는 없다는 한계도 보존했다.

`evidence/backup-contract-tests/`의 12개 고유 시나리오를 포함한 26회 로컬 실행은 모두 통과했다. 암호화 왕복, 전송 손상 거절, 완료 manifest 순서, 메모리 부족·종료 신호 때 키와 전용 DB 세션 정리, 지표 쓰기 실패 시 알림 지속을 확인했다. 실제 백업·복구 결과와 모의 검증 결과를 구분한다.

## 과거 Prometheus 기록 조회

[Grafana의 AWS 기록 폴더](https://monitoring.catchhole.com/dashboards/f/catchhole-aws-history)에 기존 대시보드의 사본 4개를 만들었다. 데이터 범위는 **2026-10-10 09:00:00.055~2026-11-29 22:40:17.091 KST**다. 기본 조회는 마지막 6시간의 고정 시각이며 자동 갱신을 끄고, 과거 조회용 datasource를 기본값으로 지정하지 않았다. 현재 GCP 대시보드 4개의 내용 해시·Grafana/현재 Prometheus의 기동 시각·Discord 연락처와 정책 해시는 유지됐다.

검증된 26개 블록과 WAL에서 113개 파일·3,185,836,828바이트를 별도 `/srv/catchhole-prometheus-aws-history/data`에 복사하고 파일별 SHA-256을 대조했다. Mac/GCS 원본과 기존 검증본은 유지한다. 별도 Prometheus는 새 수집·알림 규칙 없이 내부 Docker 네트워크에서만 동작하며 공개 포트가 없다. 조회용 사본의 자동 압축으로 26개 블록이 8개가 된 뒤에도 최초·최종 시각, 대표 쿼리 10개의 전체 응답, 51개 일일 조회 결과가 동일했다.

Grafana 경유 과거 대표 쿼리 11개와 현재 GCP의 API RPS·CPU·up 조회를 확인했다. 과거 Redis 자료는 Lettuce 클라이언트 지표 6종이며 Redis 서버 exporter 자료로 해석하지 않는다. 원래 대시보드 94개 패널 중 88개가 Prometheus이고 나머지는 텍스트·구조 패널이다. CloudWatch·Tempo datasource 패널은 없으며, 별도 CloudWatch JSON을 Grafana datasource로 가져온 것은 아니다. 모든 패널의 모든 시간 범위를 전수 검사한 결과는 아니다.

추가 VM 없이 384MiB·0.5CPU로 제한했다. 압축 중 cgroup 최대 메모리는 402,657,280바이트로 상한에 가까웠고 OOM·OOM kill은 0이었다. 최종 사용량은 244,293,632바이트, 호스트 가용 메모리는 957,784,064바이트였다. 쿼리는 동시 1개·최대 1,000,000 samples·30초 제한이므로 넓은 범위의 무거운 조회는 제한 오류가 날 수 있다. 과거 서비스만 `unless-stopped`로 설정했으며 실제 호스트 재부팅 시험은 하지 않았다. `100y` 보존 설정은 별도 원본 보관을 대체하지 않는다.

운영 구성은 `/opt/catchhole-monitoring-history/`의 `compose.aws-history.yml`, `prometheus.yml`, `grafana-network.override.yml`이다. Mac 사본과 서버 파일의 SHA-256이 일치한다. Grafana의 기존 기본 네트워크를 유지하면서 과거 조회용 내부 네트워크만 추가했다. 실제 구성·등록 입력·비교 결과는 비공개 `monitoring-history/`의 `RESULT.md`, `completion-summary.json`, `final-verification.json` 및 `prepared/`에 보존한다. 이 연결 후에도 현재 수집 대상은 17/17 정상이었다.

## 비공개 근거와 복구 자료

Mac의 `~/Library/Application Support/CatchHole/gcp-migration/run-20261129-204604/`에 보존한다. 저장소에는 원본 설정, 쿠키, 키, DB 덤프, 작품 식별자가 들어 있는 응답을 넣지 않는다.

- `inventory/clone-db-export-2.json`, `clone-db-verification.json`: 원본 덤프 해시·시간, 88개 표·시퀀스 대조.
- `inventory/restore-evidence-summary.json`, `restore-memory.log`, `restore-result.json`: 서버와 Mac에서 해시를 대조한 복구 근거.
- `inventory/clone-api-safety-{1,2}.json`, `clone-auth-verification.json`, `single-api-verification.json`, `gcp-public-boundaries.json`: 기동·인증·스케줄·한 API 제외 및 공개 경계 확인.
- `inventory/mac-db-preservation.json`, `mac-grafana-preservation.json`: AWS 밖 암호화 사본 검증. 원본 설정 5묶음도 암호화해 가져와 해시를 대조했다.
- `inventory/worker-state-snapshot.json`: 전환 전 중간 보존본. 실제 운영 복원에는 쓰기 중단 뒤 만든 `urgent-hosts/`의 최종 사본과 `restore/` 대조표를 사용했다.
- `scripts/`, `logs/`, `progress.md`: 실제 생성·전송·검증 명령과 결과. 비밀을 다루는 실행 도구를 공개 저장소에 통째로 복사하지 않는다.

## 운영 설정 완료와 후속 작업

1. 일일 암호화 DB 백업의 최초 실행·별도 DB 복구 대조·timer 활성화를 마쳤다. 데이터 디스크에 매일 05:00 KST 시작 창·7일 보존·원본 디스크 삭제 후 유지 스냅샷 정책을 부착했다. 디스크 스냅샷은 crash-consistent 방식이며 논리 복구 검증을 대신하지 않는다.
2. 기존 RDS 전용 알림 14개를 일시정지하고 GCP 인프라 알림 14개와 백업 알림 3개를 활성화했다. 백업 알림은 11월 30일 00:35 KST 활성화 후 실제 평가를 확인했다. 기존 Discord 연락처·정책은 그대로 유지했고 시험 메시지는 보내지 않았다. Grafana는 23:37에 약 22초 재시작했으며 이후 공개 health·로그인 경로 200, 수집 대상 17/17 정상을 확인했다. 백업 알림 추가 때는 Grafana·Prometheus를 재시작하지 않았다. 일일 백업의 최신성 감시는 RDS PITR의 10/15분 복원 가능 시각과 동등하지 않다.
3. 복원한 색인 상태는 기존 원고·설정집 준비 상태와 사용량 한도를 유지한다. GCP 최초 실행은 기존 진행 위치에서 이어 갔고 실행 시간 한도로 `TIME_LIMIT`, 추가 임베딩 호출 0·미확정 시도 없음이었다. 5분 주기 타이머를 재개했고 23:45:43~23:46:49 실행은 종료 코드 0이었다. 이 종료 코드만으로 전체 sweep 완료를 주장하지 않는다.
4. 향후 (나) 측정 전 전체 표준 통계 수집을 완료하고, 같은 입력·실행 조건을 확인한다. 오늘은 부하 측정·앱 코드 개선·자동 순차 배포 구현을 하지 않는다.

Google 관리형 인증서가 발급돼 운영 LB에 연결됐다. 이전의 자체 관리 인증서도 삭제하지 않고 남겼으며, 실제 사용 경로는 관리형 certificate map이다. 새 DNS CNAME을 유지해야 자동 발급·갱신 권한이 유지된다.

## 비용

730시간 기준 VM·LB $96.69, 디스크 130GiB $16.90, NAT $6.13, NAT IP $3.65로 **월 고정 소계 $123.38**다. 백업·LB/NAT 처리량·외부 트래픽·세금·새 AWS S3는 별도이며 전체 확정 비용이 아니다. 시작 시 확인한 체험 크레딧은 ₩402,977, 만료일은 2027-02-28이다. 크레딧 차감 전 비용을 보는 월 ₩200,000 예산과 50/90/100% 알림 기준을 만들었다. 크레딧 이후 월 6만 원 목표를 충족한 구성은 아니다.

근거: [Compute Engine 요금](https://cloud.google.com/products/compute/pricing/general-purpose), [디스크 요금](https://cloud.google.com/compute/disks-image-pricing), [Cloud NAT 요금](https://cloud.google.com/nat/pricing).

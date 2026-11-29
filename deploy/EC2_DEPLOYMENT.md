# CatchHole API 서버 운영 배포

OpenTelemetry Java Agent의 이미지 포함·기본 OFF·사설 전송·단계적 활성화와 롤백은
[API 추적 안내](API_TRACING.md)를 따른다. 기존 SHA 배포·lock·health 검증은 유지한다.

이 문서는 API 서버용 Amazon EC2 인스턴스에서 Caddy, Spring Backend, Redis만 실행하는 절차를 설명한다. PostgreSQL은 Amazon RDS를 사용하고 인공지능 작업 프로세스는 별도의 Worker 서버용 Amazon EC2 인스턴스에서 실행한다.

2026-09-10에 분리 운영과 SHA 이미지 실행을 확인했다. 실제 사양·연결·백업·비용 및 확인 방법은 [운영 현황표](../docs/operations-status-2026-09-10.md)를 참고한다. 이 문서의 최초 데이터 전환·초기화·기존 PostgreSQL 중지 절차는 당시의 전환 안내이며, 현재 운영의 일반 재배포 절차는 **GitHub Actions 자동 배포** 항목이다. 과거 안내에 적힌 모든 보존·정리 작업의 실제 수행 여부를 이번 점검에서 확인한 것은 아니다.

현재 RDS의 RPO·RTO 목표, 백업 보존·삭제 보호, 계획 삭제 시 최종 스냅샷 절차와 확인 권한은 [RDS 백업·삭제 보호 정책](../docs/rds-backup-policy.md)을 따른다. RTO 2시간은 미실측 목표이며 운영 DB 복원·전환을 이 배포 문서의 일반 재배포 절차로 실행하지 않는다.

## 서버 파일

API 서버에는 다음 파일을 둔다.

```text
/opt/catchhole
├── compose.api.prod.yml
├── Caddyfile
└── api.env
```

- `compose.api.prod.yml`과 `Caddyfile`은 백엔드 저장소에서 내려받는다.
- `api.env`는 `deploy/api.env.example`을 기준으로 서버에서 직접 작성하고 커밋하지 않는다.
- `BACKEND_IMAGE`에는 발행이 성공한 이미지의 `sha-<short-sha>` 태그를 넣는다. 자동 배포는 이 값을 배포 대상 SHA로 갱신한다.
- 2026-09-10 조회에서 기존 `.env`와 `compose.prod.yml` 파일은 남아 있지만 PostgreSQL 컨테이너·전용 Docker 볼륨은 발견되지 않았다. 파일 존재만으로 예전 DB 복구가 가능하다고 판단하지 않는다.
- 잔존 파일의 보존·정리와 과거 DB의 별도 백업 여부는 담당자 확인 항목이다. 현재 배포에는 `api.env`와 `compose.api.prod.yml`을 사용한다.

## 로컬 로그 보관

운영 컨테이너는 표준 출력과 표준 오류를 Docker `journald` 로그 드라이버로 전달한다. systemd journal은 API 서버용 Amazon EC2 인스턴스의 로컬 디스크에 최대 14일 또는 1GB까지만 보관한다. 컨테이너 재생성과 인스턴스 재부팅 후에도 로그를 조회할 수 있지만, 인스턴스 또는 루트 Amazon EBS 볼륨을 삭제하면 로그도 삭제된다.

API 서버에서 다음 설정을 적용한다.

```bash
sudo install -d -m 0755 /etc/systemd/journald.conf.d
```

```bash
sudo tee /etc/systemd/journald.conf.d/catchhole.conf > /dev/null <<'EOF'
[Journal]
Storage=persistent
SystemMaxUse=1G
MaxRetentionSec=14day
Compress=yes
EOF
```

```bash
sudo install -d -m 2755 /var/log/journal
```

```bash
sudo systemd-tmpfiles --create --prefix /var/log/journal
```

```bash
sudo systemctl restart systemd-journald
```

```bash
sudo journalctl --flush
```

설정과 현재 사용량을 확인한다.

```bash
sudo cat /etc/systemd/journald.conf.d/catchhole.conf
```

```bash
sudo journalctl --disk-usage
```

## 데이터 전환 결정 (최초 전환 이력)

NVM-317 최초 전환은 기존 로컬 PostgreSQL 데이터를 Amazon RDS로 이전하지 않고 빈 데이터베이스에서 새로 시작한다. 따라서 전환 후에는 기존 회원, 작품, 회차, 분석 작업과 Amazon S3 객체를 참조하던 메타데이터가 새 서비스에 표시되지 않는다. Amazon S3 객체 자체는 삭제하지 않지만 새 데이터베이스에는 이를 가리키는 기존 행이 없다.

이 전환은 기존 운영 데이터를 보존해야 한다면 진행하면 안 된다. 보존 요구가 생기면 `DATABASE_URL`을 변경하기 전에 배포를 중단하고 `pg_dump`, Amazon RDS 복원, 행 수와 주요 엔티티 검증을 포함한 별도 이전 계획을 먼저 승인받는다. 기존 PostgreSQL 볼륨은 현재의 신규 시작 결정과 무관하게 롤백 보존 기간이 끝날 때까지 유지한다.

## 네트워크 계약

- Caddy는 인터넷에서 TCP 80번과 443번 포트를 받는다.
- Spring Backend의 TCP 8080번 포트는 호스트에 게시하지만, API 서버 보안 그룹은 Worker 서버 보안 그룹에서 시작된 요청만 허용한다.
- 운영 Actuator는 컨테이너의 TCP 8081을 사용한다. 호스트 게시 주소는 기본 `127.0.0.1`이며, 모니터링 EC2를 연결할 때 API 서버 SG의 8081 인바운드를 모니터링 SG에만 허용한 후 `API_METRICS_BIND_ADDRESS`를 API EC2 사설 IPv4로 바꾼다. Worker에는 8081 접근을 허용하지 않는다. 상세 절차는 [운영 모니터링 배포](MONITORING_DEPLOYMENT.md)를 따른다.
- 기존 API 포트의 `/actuator/health`는 전체 health group의 `/healthz`로 내부 전달해 유지한다. 공개 Caddy는 `/actuator/health`를 제외한 `/actuator` 경로를 404로 차단한다.
- 서비스 간 연결은 Amazon RDS의 TCP 5432번 포트에 API 서버 SG와 Worker 서버 SG를 허용한다. 2026-09-10 실제 설정에는 운영 접근용 IPv4 `/32` 두 개가 추가로 허용되어 있고 RDS 공개 접근도 활성화되어 있다. SG 설명상 팀원 자택·SW 사무실 Wi-Fi에서 DB에 직접 접속하는 허용이며, SSM 접속을 위한 인바운드 규칙은 아니다. 현재 사용 여부·유지 기간은 확인 필요하며 이 현황 기록이 예외의 상시 허용을 결정한 것은 아니다. 원문 IP·리소스 식별자는 비공개 운영 기록에서 관리한다.
- Redis는 Docker 네트워크 안에서만 접근하며 호스트 포트를 게시하지 않는다.

## API 서버 인스턴스 역할과 메타데이터 설정

Spring Backend 컨테이너는 고정 AWS 액세스 키 대신 API 서버용 Amazon EC2 인스턴스 역할로 Amazon S3에 접근한다. API 서버용 Amazon EC2 인스턴스에 Amazon S3 버킷 읽기·쓰기 권한이 있는 역할을 연결한다.

Docker 브리지 네트워크 안의 컨테이너가 Instance Metadata Service Version 2 응답을 받을 수 있도록 API 서버용 Amazon EC2 인스턴스의 메타데이터 응답 홉 제한을 `2`로 설정한다. Amazon EC2 콘솔에서 인스턴스를 선택한 뒤 **작업 → 인스턴스 설정 → 인스턴스 메타데이터 옵션 수정**에서 다음과 같이 설정한다.

- Instance Metadata Service: 활성화
- Instance Metadata Service Version 2: 필수
- 메타데이터 응답 홉 제한: `2`

AWS Command Line Interface로 수정할 때는 아래 인스턴스 ID를 실제 API 서버용 Amazon EC2 인스턴스 ID로 바꾼다.

```bash
aws ec2 modify-instance-metadata-options \
  --instance-id replace-with-api-ec2-instance-id \
  --http-endpoint enabled \
  --http-tokens required \
  --http-put-response-hop-limit 2 \
  --region ap-northeast-2
```

적용 상태를 확인한다.

```bash
aws ec2 describe-instances \
  --instance-ids replace-with-api-ec2-instance-id \
  --region ap-northeast-2 \
  --query 'Reservations[0].Instances[0].MetadataOptions.{Endpoint:HttpEndpoint,Tokens:HttpTokens,HopLimit:HttpPutResponseHopLimit,State:State}' \
  --output table
```

`Endpoint=enabled`, `Tokens=required`, `HopLimit=2`, `State=applied`여야 한다. 호스트에서의 AWS 자격 증명 검증만으로 대체하지 않고, API 서버에서 Docker 컨테이너를 직접 실행해 역할과 Amazon S3 권한을 확인한다. 버킷 이름은 `api.env`의 `AWS_S3_BUCKET` 실제 값으로 바꾼다.

```bash
sudo docker run --rm \
  -e AWS_REGION=ap-northeast-2 \
  public.ecr.aws/aws-cli/aws-cli:latest \
  sts get-caller-identity
```

```bash
sudo docker run --rm \
  -e AWS_REGION=ap-northeast-2 \
  public.ecr.aws/aws-cli/aws-cli:latest \
  s3api get-bucket-location \
  --bucket replace-with-s3-bucket-name \
  --region ap-northeast-2
```

첫 번째 명령은 API 서버용 인스턴스 역할의 ARN을 포함한 응답을 반환해야 하고, 두 번째 명령은 버킷 위치를 오류 없이 반환해야 한다. `Unable to locate credentials`가 나오면 인스턴스 역할 연결과 메타데이터 홉 제한을 다시 확인한다. `AccessDenied`가 나오면 인스턴스 역할의 Amazon S3 정책을 확인한다.

## 환경변수 계약

`api.env`의 데이터베이스 항목은 다음 형식을 사용한다.

```dotenv
APP_TIMEZONE=Asia/Seoul
DATABASE_URL=jdbc:postgresql://replace-with-rds-endpoint:5432/catchhole?sslmode=require
DATABASE_USERNAME=catchhole_admin
DATABASE_PASSWORD=replace-with-strong-rds-password
DATABASE_POOL_MAXIMUM_SIZE=10
DATABASE_POOL_MINIMUM_IDLE=2
```

`INTERNAL_API_KEY`는 Worker 서버의 `SPRING_INTERNAL_API_KEY`와 정확히 같은 값이어야 한다. 실제 데이터베이스 비밀번호, 내부 API 키, JSON Web Token 서명키, 문자 발송 자격 증명은 GitHub와 저장소에 올리지 않는다.

2026-10-26 실행 설정 기준 Spring Backend의 HikariCP 최대 연결 수는 10개다. 분석·비교 Worker의 SQLAlchemy 17개와 챗봇 검색 2개를 합친 **상시 앱 풀 예산은 29개**이며, 일회성 검색 백필 실행 시 별도 2개를 더해 31개다. 관리자 도구·별도 작업·추가 replica의 연결은 별도로 계산한다. 일반 Spring 기동 Flyway는 주 DataSource를 사용하며, 실제 API의 별도 Flyway 연결 override가 없음을 확인했다. DB 한도 181·예약 5, 최근 연결 기준선과 경보 근거는 [RDS 자원·백업 알림](RDS_BACKUP_MONITORING.md)을 따른다.

## 검수 실행 켜기 (#344)

검수 실행은 `api.env`의 `VALIDATION_EXECUTION_ENABLED`와 `SPRING_APPLICATION_JSON` 두 값으로 켜고 끈다. Compose는 두 값을 backend 컨테이너에 그대로 넘기며 기본값은 `false`와 빈 문자열이다. 꺼진 동안에는 검수 리포트가 접수돼도 Job이 생기지 않는다. 예산 수치는 애플리케이션 YAML·Java 코드에 기본값으로 두지 않고 [`validation-execution.prod.example.json`](validation-execution.prod.example.json)을 한 줄 JSON으로 넣는다. 이 수치는 #349 개편 결정(2026-11-02, 호출 200·조회 300·60분·호출당 입력 8만·1만 자 구간)과 역할별 모델(계획 Terra medium, 판정 Luna high, 오탈자 Terra medium)이며 계약은 [검수 실행 문서](../docs/validation-execution-v1.md)의 "실행 설정과 사용량"을 따른다.

2026-11-08 사용자 결정(#404)으로 TYPO 추론 강도만 low에서 medium으로 정정했다. 기존 운영 환경은 예시 파일 수정만으로 바뀌지 않으므로 아래 배포 lock 안에서 `SPRING_APPLICATION_JSON.validation.execution.roles.TYPO.reasoning-effort`만 바꾸고 backend를 재생성한다. 다른 설정은 보존한다. 새 검수에 적용되며 저장된 기존 Job 설정은 바꾸지 않는다.

전제 조건:

- AI Worker 서버 Compose의 `ai-validation-worker`가 켜져 있어야 실제 검사가 수행된다. 켜지 않으면 Job은 대기 상태로 남는다. 절차는 AI 저장소의 `deploy/WORKER_EC2_DEPLOYMENT.md`를 따른다.
- 켜기 전에 [검수 검토 문서](../docs/validation-review-v1.md)의 "B1 이전 자료 점검(배포 전 1회)" SQL이 0행인지 확인한다. 행이 있으면 같은 절의 처리 방법을 먼저 수행한다.

켜는 순서:

1. 저장소에서 `jq -c . deploy/validation-execution.prod.example.json`으로 한 줄 JSON을 만든다. 결과에 `$`가 없어야 Compose 보간과 충돌하지 않는다. 예시의 `roles.QUERY_EMBEDDING`과 `query-embedding-model`은 AI 검수 Worker를 `--query-embedding`으로 실행해 의미 검색을 켤 때만 필요하다. 켜지 않으면 두 값을 함께 빼도 된다. 역할만 남기고 모델을 빼면 기동이 실패한다. `roles.INDEX_EMBEDDING`은 접수 때 색인 채우기(2026-11-02 결정)의 서비스 부담 임베딩 cap이며 AI 검수 Worker의 `VALIDATION_INDEX_DATABASE_URL`을 켤 때만 쓰인다. QUERY_EMBEDDING 없이 INDEX_EMBEDDING만 두면 기동이 실패한다(`검수 색인 채우기에는 검색 임베딩(QUERY_EMBEDDING) 예산이 필요합니다.`). 쓰지 않으면 INDEX_EMBEDDING만 빼도 된다.
2. 자동 배포·챗봇 bootstrap과 같은 `.api-deploy.lock`을 잡은 셸에서 3~5를 끝낸다. `api.env`는 비공개로 백업하고 `BACKEND_IMAGE` 등 다른 값은 바꾸지 않는다.

   ```bash
   cd /opt/catchhole
   sudo -u ubuntu flock -w 300 .api-deploy.lock bash
   cp -p api.env "api.env.bak-$(date +%Y%m%d%H%M%S)"
   ```

3. `api.env`에 두 값을 함께 넣는다. 이미 있는 키는 중복으로 추가하지 않고 수정한다. JSON은 따옴표로 감싸지 않는다. Compose env-file은 값을 그대로 읽는다.

   ```dotenv
   VALIDATION_EXECUTION_ENABLED=true
   SPRING_APPLICATION_JSON={"validation":{"execution":{"lease-duration":"60s",...}}}
   ```

4. 값을 출력하지 않는 검사로 확인한 뒤 backend만 재생성한다.

   ```bash
   docker compose --env-file api.env -f compose.api.prod.yml config --quiet
   docker compose --env-file api.env -f compose.api.prod.yml up -d backend
   docker compose --env-file api.env -f compose.api.prod.yml exec -T backend printenv VALIDATION_EXECUTION_ENABLED
   ```

5. health를 확인한 뒤 lock 셸을 종료한다.

   ```bash
   curl -fsS http://127.0.0.1:8080/actuator/health
   curl -fsS https://api.catchhole.com/actuator/health
   exit
   ```

6. 켜기 전에 이미 접수된 리포트는 Job이 없다. 앱은 기동할 때 과거 리포트를 일괄로 queue하지 않으므로 작가가 화면의 "다시 시도"(retry)를 눌러 Job을 만든다.

검수 grid v2 배포(#349): SETTING grid가 전체 설정 페이지 선별에서 주체 매칭과 `SUBJECT_RESOLUTION` 단계로 바뀐다. 운영 예산 키(`RELATED_SELECTION` 역할 포함)는 그대로다. 배포 전에 SETTING grid가 저장된 Job은 배포 뒤 첫 SETTING 게시에서 `VALIDATION_SOURCE_VERSION_CONFLICT`로 끝나고, 작가가 화면에서 "다시 시도"(공개 retry)를 누르면 서버가 SETTING 분기 사본을 버리고 v2 grid로 자동 전환한다. 전환 시 설정 분기 finding과 그 판단은 삭제되고 재검사로 다시 생성된다(오탈자 분기·정정 receipt·사용량 누계는 유지). `RUNNING` 검수 Job이 없을 때 배포하는 것이 좋고, [검수 실행 문서](../docs/validation-execution-v1.md)의 "grid v2와 SUBJECT_RESOLUTION" 절 조회는 남은 v1 grid Job 진단용이다. AI 검수 Worker도 같은 계약 버전으로 함께 배포한다.

검수 grid v3 배포(#349 후속): SETTING grid가 `gridVersion` 3이 된다. 모양은 v2와 같고 기계 주체 매칭에서 1글자 이름·별칭을 빼는 규칙만 다르다. 배포 전에 v2 SETTING grid가 저장된 Job(첫 운영 실행의 Job 포함)도 배포 뒤 첫 SETTING 게시에서 `VALIDATION_SOURCE_VERSION_CONFLICT`로 끝나고, 공개 retry가 v1과 같은 루틴으로 SETTING 분기 사본을 버리고 v3 grid로 자동 전환한다(설정 분기 finding과 판단은 재검사로 다시 생성, 오탈자 분기는 유지). 위 절의 진단 조회는 v1·v2 grid Job을 함께 찾는다. AI 검수 Worker는 `gridVersion` 3을 받는 버전(2와 3을 모두 받는다)을 먼저 또는 함께 배포하고, `RUNNING` 검수 Job이 없을 때 배포하는 것이 좋다.

검수 판정 bundle 배포(#349 후속): 판정 게시(`/units`)의 `evidence_bundle.settings`가 항목 전체 사본 대신 `entry_ref`·`subject_ref`만 담는다. 운영 캐릭터 항목 하나가 게시 상한(131,072 bytes)을 넘어 그 대상의 판정이 `VALIDATION_RESULT_INVALID`로 끝났기 때문이다. 새 서버는 이전 Worker의 전체 행도 받는다. Backend와 AI를 검수 Job이 `RUNNING`이 아닐 때 함께 배포한다(새 Worker는 새 서버가 필요).

검수 grid v4·configuration v2 배포(#349 개편): SETTING은 1만 자 기준 구간마다 PLANNER와 MERGED_PLAN만 요구하고(설정집·지칭 해소·COVERAGE·기계 단서 없음), 역할별 출력 상한·모델·추론 강도가 설정으로 옮겨진다. 예시 JSON의 키가 바뀌었다(setting/typo의 `output-tokens`·`catalogue-page-size` 삭제, roles의 PLANNER·JUDGE·TYPO에 `output-tokens`·`model`·`reasoning-effort` 추가, RELATED_SELECTION·COVERAGE 삭제). **옛 JSON을 그대로 두고 켠 채 새 이미지를 올리면 기동이 실패한다**(`검수 grid v4에서 없어진 역할 … 예산은 설정에서 빼야 합니다.` 또는 `검수 생성 역할에는 출력 상한·모델·추론 강도가 필요합니다.`). 순서: (1) QUEUED·RUNNING 검수 Job이 없는지 확인한다. (2) 위 2~3 절차로 `api.env`의 `SPRING_APPLICATION_JSON`을 새 예시로 바꾼다(새 이미지 배포와 같은 lock 아래). (3) Backend(Flyway V113 `run_start_generation` 포함)와 AI 검수 Worker를 같은 release로 올린다. 옛 Worker는 `projectionVersion: 2`, 새 Worker는 `1`과 configuration v2가 아닌 claim을 거절한다. 배포 때 남은 legacy 설정 Job은 새 Worker가 시작하지 않아 lease 회수 한도 뒤 FAILED가 되고, PARTIAL·FAILED legacy Job과 함께 작가의 "다시 시도"가 SETTING 분기를 버리고 v4로 다시 만든다(오탈자 분기·정정 receipt·사용량 원장 유지). 진단 조회는 [검수 실행 문서](../docs/validation-execution-v1.md)의 "legacy grid(v1~v3)와 legacy 설정의 retry 전환" 절에 있다.

접수 때 색인 채우기 배포(2026-11-02 결정): Flyway V114(`retrieval_setting_book_sources`·`retrieval_setting_book_chunks`)을 포함한 Backend와 AI 검수 Worker를 같은 release로 올린다. V114 이후 접수한 report만 설정집 manifest에 `currentRevision`이 있어 설정집이 검색 범위에 들어간다(이전 report는 회차만 채운다). AI 쪽은 읽기 전용 reader에 두 표 SELECT를 주고(`app.retrieval.bootstrap` 재실행) `worker.env`의 `VALIDATION_INDEX_DATABASE_URL`을 켠다(AI `deploy/WORKER_EC2_DEPLOYMENT.md`). 되돌릴 때는 `roles.INDEX_EMBEDDING`을 빼거나 Worker 쪽 URL을 비우면 채우기만 꺼지고 검수는 지금처럼 동작한다.

검수 현재 설정 읽기와 확정 설정 잠금 배포(#381): 검수 접수가 확정 설정을 복사하지 않고 판정이 현재 확정 설정을 읽는다. 검수 접수부터 검토 종료까지는 설정 화면 수정이 409 `VALIDATION_SETTINGS_LOCKED`다. 예시 JSON에 `settings-lock-queued-timeout`(`10m`)이 추가됐고, **실행을 켠 채 이 키 없이 새 이미지를 올리면 `검수 실행 제한을 명시적으로 설정해야 합니다.`로 기동이 실패한다**. 순서: (1) AI 검수 Worker를 먼저 배포한다. 고정 출처 검색 SQL이 seed를 요구하지 않게 바뀌었다. 옛 Worker는 seed 없는 report에서 검색을 제안하지 않는다. 새 Worker는 이전 report도 그대로 찾는다. (2) 위 2~3 절차로 `api.env`의 `SPRING_APPLICATION_JSON`에 키를 넣는다(새 이미지 배포와 같은 lock 아래). (3) Backend(Flyway V119)를 올린다. 옛·새 Backend가 동시에 검수 접수를 받지 않게 한다. 옛 Backend는 seed 없는 report에 Job을 만들지 않는다. 배포 전에 접수한 report는 저장 기준으로 계속 실행된다. 결정과 잠금 규칙은 [ADR-0004](../docs/adr/0004-validation-live-settings-lock.md).

끄기: 같은 lock 아래에서 `VALIDATION_EXECUTION_ENABLED=false`로 바꾸거나 두 값을 함께 지운 뒤 4~5와 같이 backend를 재생성한다. 꺼진 앱은 새 Job 생성을 하지 않고 검수 Worker의 claim과 retry를 `VALIDATION_RUNTIME_DISABLED`로 거절한다. 이미 만든 Job과 리포트는 지우지 않는다.

실패 신호: 예산 JSON 없이 `true`로 켜면 기동 로그에 `검수 실행 제한을 명시적으로 설정해야 합니다.`가 남고 health가 실패한다. 일부 예산이 빠졌거나 범위를 벗어나면 `검수 실행 예산을 명시적으로 설정해야 합니다.` 또는 `검수 역할 예산이 필요합니다.`, JSON이 깨졌으면 기동 초기의 JSON 파싱 오류가 남는다. 이때는 백업한 `api.env`로 되돌리고 backend를 다시 재생성한다.

```bash
docker compose --env-file api.env -f compose.api.prod.yml logs --tail=200 backend
```

## 자동 누적 claim 입력 format 2 (#387)

자동 반영 순차 분석의 claim이 확정 설정 전체를 복사하지 않고 설정 지문과 참고 정보만 저장한다. 플래그 `ANALYSIS_AUTOMATIC_INPUT_LIVE_SETTINGS_ENABLED`는 base YAML과 Compose 모두 기본 true라서 새 이미지와 함께 켜진다(2026-11-07 결정). `api.env`에 넣을 값은 없고 AI Worker도 바꾸지 않는다. 배포 전에 claim한 분석 Job은 저장된 사본으로 그대로 끝난다.

끄기: `.api-deploy.lock`을 잡은 셸에서 `api.env`를 백업하고 `ANALYSIS_AUTOMATIC_INPUT_LIVE_SETTINGS_ENABLED=false`를 넣는다. 그다음 backend만 재생성하고 값을 확인한다.

```bash
docker compose --env-file api.env -f compose.api.prod.yml up -d backend
docker compose --env-file api.env -f compose.api.prod.yml exec -T backend printenv ANALYSIS_AUTOMATIC_INPUT_LIVE_SETTINGS_ENABLED
```

끄면 새 claim만 이전 형식(설정 사본)이 되고 이미 claim한 Job은 저장된 형식으로 끝난다. 이 변경 이전 이미지로 되돌리는 것은 끄기와 다르다. 이전 이미지는 새 형식 Job을 읽지 못하므로 [ADR-0005](../docs/adr/0005-automatic-analysis-live-settings-input.md) 6.4의 확인 SQL이 0이어야 한다.

## Amazon RDS와 연결 session 시간대

Amazon RDS의 PostgreSQL session 시간대는 `Asia/Seoul`로 고정한다. Amazon RDS 콘솔의 **파라미터 그룹**에서 실제 PostgreSQL 주 버전과 같은 패밀리의 사용자 정의 DB 파라미터 그룹을 만들고 `timezone=Asia/Seoul`로 설정한다. 예를 들어 PostgreSQL 16을 사용하면 `postgres16` 패밀리를 선택한다. 기본 DB 파라미터 그룹은 직접 수정하지 않는다.

생성한 DB 파라미터 그룹을 `catchhole-prod-postgres` Amazon RDS 인스턴스에 연결하고 인스턴스가 `사용 가능` 상태가 될 때까지 기다린다. Amazon RDS 콘솔이 `pending-reboot`를 표시하면 서비스 중단 가능 시간에 재부팅한 뒤 다음 쿼리로 검증한다.

```sql
SHOW timezone;
```

결과는 `Asia/Seoul`이어야 한다. 추가로 Spring Backend는 HikariCP가 새 물리 연결을 만들 때마다 `api.env`의 `APP_TIMEZONE`을 PostgreSQL session에 적용한다. Amazon RDS가 시작될 때의 기본값과 애플리케이션이 만든 연결의 값을 둘 다 `Asia/Seoul`로 유지한다.

## 최초 전환 전 확인 (이력)

아래는 통합 Compose에서 역할별 배포로 처음 옮길 때 안내한 절차다. 현재는 전환이 완료되어 있으며 운영 재배포 시 반복하지 않는다.

다음 항목을 먼저 기록한다.

1. 현재 실행 중인 백엔드 이미지의 정확한 SHA 태그
2. 현재 실행 중인 인공지능 작업 이미지의 정확한 SHA 태그
3. 현재 Flyway 버전
4. `PENDING`과 `RUNNING` 상태의 분석 작업 수
5. 기존 PostgreSQL Docker 볼륨 이름
6. API 서버용 Amazon EC2 인스턴스 ID와 사설 IPv4 주소
7. Worker 서버용 Amazon EC2 인스턴스 ID와 사설 IPv4 주소
8. Amazon RDS 엔드포인트, 포트, 데이터베이스 이름, 사용자 이름

API 서버의 기존 통합 배포 디렉터리에서 실행 중인 작업을 확인하고, `RUNNING` 작업이 0이 된 다음 기존 Worker를 종료한다.

```bash
cd /opt/catchhole
```

```bash
sudo docker compose --env-file .env -f compose.prod.yml stop -t 210 ai-worker ai-character-comparison-worker ai-world-comparison-worker
```

종료 상태를 확인한다.

```bash
sudo docker compose --env-file .env -f compose.prod.yml ps ai-worker ai-character-comparison-worker ai-world-comparison-worker
```

기존 Worker가 멈추기 전에는 API 서버를 Amazon RDS로 전환하지 않는다. 기존 Worker가 로컬 PostgreSQL을 사용하고 새 API 서버가 Amazon RDS를 사용하면 한 작업의 상태와 결과가 서로 다른 데이터베이스에 기록될 수 있다.

## API 서버 배포 파일 검증

배포 파일을 준비한 뒤 API 서버에서 다음 명령을 실행한다.

```bash
cd /opt/catchhole
```

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml config --quiet
```

오류가 없으면 이미지를 내려받는다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml pull
```

API 서버 구성만 실행한다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml up -d
```

실행 상태를 확인한다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml ps
```

다음 세 서비스가 실행 중이어야 한다.

```text
caddy
backend
redis
```

세 컨테이너의 로그 드라이버가 `journald`인지 확인한다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml ps -q caddy backend redis \
  | xargs -r sudo docker inspect --format '{{.Name}} {{.HostConfig.LogConfig.Type}}'
```

현재 백엔드 로그는 Docker Compose로 확인한다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml logs --tail=100 backend
```

컨테이너 재생성 전 로그를 포함한 서버 보관 로그는 systemd journal로 확인한다.

```bash
sudo journalctl CONTAINER_NAME=catchhole-backend-1 --since '14 days ago' --no-pager
```

## Amazon RDS 초기화 검증 (최초 전환 이력)

새 Amazon RDS는 빈 데이터베이스이므로 Spring Backend가 처음 시작될 때 Flyway가 스키마를 생성한다. 백엔드 로그에서 Flyway와 Hibernate 검증 결과를 확인한다.

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml logs --tail=300 backend
```

API 서버에서 PostgreSQL 클라이언트로 접속한다. 아래 명령의 엔드포인트와 사용자 이름은 실제 값으로 바꾸며, 비밀번호는 프롬프트에서 입력한다.

```bash
psql "host=replace-with-rds-endpoint port=5432 dbname=catchhole user=catchhole_admin sslmode=require" -W
```

접속한 PostgreSQL 프롬프트에서 다음 쿼리를 각각 실행한다.

```sql
SELECT installed_rank, version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
```

```sql
SELECT extname, extversion FROM pg_extension WHERE extname = 'vector';
```

```sql
SELECT current_database(), current_user, inet_server_addr(), inet_server_port();
```

```sql
SHOW timezone;
```

확인 기준은 다음과 같다.

- 가장 높은 Flyway 버전이 저장소의 최신 마이그레이션 버전과 같다.
- `vector` 확장 버전이 `0.8.2`다.
- 현재 데이터베이스가 `catchhole`이다.
- PostgreSQL session 시간대가 `Asia/Seoul`이다.
- 애플리케이션 기동 로그에 Hibernate 스키마 검증 오류가 없다.

PostgreSQL 프롬프트를 종료한다.

```sql
\q
```

## API 서버 통신 검증

API 서버 안에서 Spring Backend 상태를 확인한다.

```bash
curl -fsS http://127.0.0.1:8080/actuator/health
```

외부 HTTPS 상태를 확인한다.

```bash
curl -fsS https://api.catchhole.com/actuator/health
```

Worker 서버에서 API 서버의 사설 IPv4 주소로 확인한다. 아래 주소는 실제 API 서버 사설 IPv4 주소로 바꾼다.

```bash
curl -fsS http://replace-with-api-private-ip:8080/actuator/health
```

세 요청 모두 정상 응답을 반환해야 한다. Worker 서버가 사설 8080번 포트에 연결하지 못하면 다음 항목을 확인한다.

1. API 서버에 `catchhole-api-prod-sg` 보안 그룹이 연결되어 있는지 확인한다.
2. Worker 서버에 `catchhole-worker-prod-sg` 보안 그룹이 연결되어 있는지 확인한다.
3. API 서버 보안 그룹의 TCP 8080번 인바운드 소스가 Worker 서버 보안 그룹인지 확인한다.
4. `compose.api.prod.yml`의 `8080:8080` 포트 게시가 적용되었는지 확인한다.

## 기존 로컬 PostgreSQL 보존 (최초 전환 이력)

전환 당시 문서는 아래 보존 절차를 안내했다. 2026-09-10 Docker 조회에서는 PostgreSQL 컨테이너·전용 볼륨이 확인되지 않았으며, 별도 백업·과거 정리 이력은 미확인이다. 현재 DB 복구는 RDS 백업을 기준으로 #175에서 검증한다.

새 API 서버와 Worker 서버의 읽기·쓰기 검증이 끝나면 기존 로컬 PostgreSQL 컨테이너만 중지한다.

```bash
sudo docker compose --env-file .env -f compose.prod.yml stop postgres
```

컨테이너와 볼륨은 즉시 삭제하지 않는다. 기존 볼륨 이름을 기록하고 합의한 보존 기간이 끝날 때까지 유지한다.

## GitHub Actions 자동 배포

`.github/workflows/deploy-api-ec2.yml`은 `main` push에서 시작된 `Publish Backend Image`가 성공했을 때만 API 서버용 Amazon EC2 인스턴스를 배포한다. 수동 이미지 발행은 API 배포로 이어지지 않는다.

배포 Workflow는 `Publish Backend Image` 실행의 commit SHA를 기준으로 `compose.api.prod.yml`과 `Caddyfile`을 내려받고 같은 SHA의 `sha-<short-sha>` 이미지 태그를 `api.env`에 기록한다. `main` 태그나 실행 시점의 최신 배포 파일을 사용하지 않으므로 서로 다른 커밋의 이미지와 설정이 섞이지 않는다.

백엔드 저장소의 GitHub Actions 비밀값은 다음 이름을 사용한다.

```text
AWS_REGION=ap-northeast-2
API_EC2_INSTANCE_ID=replace-with-api-ec2-instance-id
API_EC2_DEPLOY_PATH=/opt/catchhole
API_EC2_DEPLOY_USER=ubuntu
```

AWS OpenID Connect 역할을 사용하는 경우 다음 값도 설정한다.

```text
AWS_ROLE_TO_ASSUME=replace-with-github-actions-deploy-role-arn
```

기존 액세스 키 방식을 임시로 유지하는 경우 다음 두 값이 필요하다.

```text
AWS_ACCESS_KEY_ID=replace-with-access-key-id
AWS_SECRET_ACCESS_KEY=replace-with-secret-access-key
```

GitHub Actions가 사용하는 AWS Identity and Access Management 사용자 또는 역할에는 API 서버용 Amazon EC2 인스턴스를 대상으로 `ssm:SendCommand`를 실행하고 결과를 조회할 권한이 있어야 한다. 대상 인스턴스 권한에 기존 인스턴스 ID만 적혀 있다면 현재 API 서버용 인스턴스 ID에 맞게 갱신해야 한다.

## 이전 백엔드 이미지로 되돌리기

데이터베이스 마이그레이션이 이전 이미지와 호환되는지 먼저 확인한다. 호환되지 않는 마이그레이션이 적용됐다면 이전 이미지를 단순 실행하지 말고 호환 코드를 새 이미지로 배포한다.

**V83(#252) 이후에는 정수 토큰 계정을 사용하는 이전 Java 이미지로 되돌리지 않는다.** 계정이 소수형이고 예약 정책 컬럼이 필수이므로 소수 잔액을 읽고 예약 당시 정책을 지키는 호환 수정본으로 배포한다. 적용 시에도 구 Java writer를 중지하고 새 Java를 시작한다. 현재 단일 backend Compose 교체 방식을 유지하며 별도 구버전 API 인스턴스를 병행하지 않는다. 상세 정책은 [AI 사용량 문서](../docs/ai-token-usage.md)를 따른다.

#387 이전 이미지로 되돌릴 때는 새 형식 claim 입력을 가진 미완료 분석 Job이 없어야 한다([ADR-0005](../docs/adr/0005-automatic-analysis-live-settings-input.md) 6.4).

호환되는 경우 `api.env`의 `BACKEND_IMAGE`를 기록해 둔 SHA 태그로 변경한다.

```dotenv
BACKEND_IMAGE=ghcr.io/catchhole-soma/catchhole-backend-java:sha-replace-with-previous-short-sha
```

그다음 백엔드만 다시 생성한다.

```bash
cd /opt/catchhole
```

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml pull backend
```

```bash
sudo -u ubuntu docker compose --env-file api.env -f compose.api.prod.yml up -d --force-recreate backend
```

```bash
curl -fsS https://api.catchhole.com/actuator/health
```

롤백 원인을 해결한 뒤에는 수정 커밋을 `main`에 배포하거나 현재 `main` SHA에 대응하는 `Deploy API EC2` 실행을 다시 실행한다. Workflow는 배포 대상 SHA와 현재 `main`이 다르면 오래된 배포를 건너뛰므로, 과거 성공 run 재실행만으로 과거 이미지가 복원되지는 않는다. 호환되는 과거 이미지 복원에는 위 수동 절차를 사용한다. 이후 새로운 `main` 이미지 발행이 성공하면 `BACKEND_IMAGE`가 새 SHA로 자동 갱신된다.

## 종료 신호 전달

백엔드 이미지는 셸 안에서 Java 프로세스를 `exec`로 실행한다. Docker가 보내는 종료 신호가 Java 프로세스에 직접 전달되므로 종료 시 셸 프로세스 때문에 전체 제한 시간을 기다리는 문제를 방지한다.

## 이메일 인증 전환 (#181)

[이메일 발송 운영·비용 문서](../docs/email-delivery.md)에 따라 `EMAIL_*` 설정과 별도 해시 secret을 준비한다. 초기 발신 계정은 `aicatchhole@gmail.com`이며 `api.env.example`에 Gmail SMTP 서버·사용자 이름·발신 주소를 반영했다. 실제 서버 `/opt/catchhole/api.env`에는 해당 계정의 앱 비밀번호와 별도 해시 secret을 직접 주입해야 한다. 예제 수정만으로 운영 연결이 완료되지는 않으며 EMAIL 모드의 운영 기동은 설정 누락을 거절한다. 새 유료 서비스 가입이나 자동 결제는 애플리케이션이 수행하지 않는다.

무중단 기존 로그인 유지 및 가입 전환 순서:

1. Backend 새 이미지를 `SIGNUP_VERIFICATION_METHOD=PHONE`으로 배포하여 V42와 `signup-policy`를 먼저 제공한다.
2. EMAIL/PHONE 두 모드를 지원하는 Frontend를 배포한다.
3. SMTP 설정이 준비되면 `SIGNUP_VERIFICATION_METHOD=EMAIL`로 Backend를 재기동한다.
4. 관리자가 지정한 테스트 수신자에서 실제 메일 도착·스팸함·코드 확인·가입을 검증한다. 기존 로그인도 확인한다.

PHONE으로 되돌릴 때에는 SOLAPI 설정과 전화 인증 hash secret을 활성화한다. V42 schema와 이메일로 가입한 회원은 그대로 유지하며 DB에 다시 전화번호 NOT NULL을 걸지 않는다. 코드 롤백과 가입 정책 변경을 동일하게 취급하지 않는다.

가입 공백을 허용한다면 `api.env`에 EMAIL·SMTP 설정을 준비한 뒤 양쪽 PR을 연이어 머지할 수 있다. Backend 배포 Workflow가 저장된 비밀값을 보존하고 새 Compose와 이미지를 적용하므로 별도 수동 컨테이너 재생성은 필요 없다. 다만 새 Frontend가 먼저 배포되면 구 Backend에 `signup-policy`가 없어 가입이 잠기고, EMAIL Backend가 먼저 배포되면 구 Frontend의 전화 인증 요청이 거절된다. 양쪽 배포가 완료되면 EMAIL 계약이 일치한다. health check는 SMTP 접수나 메일 수신을 검증하지 않으므로 4번의 실제 가입 점검을 수행한다.

## 공유 Redis와 ALB 대상 포트

`compose.api.prod.yml`의 기본 구성은 단일 API 노드와 로컬 Redis다. 분리 단계에서는 같은 파일에 `compose.api.shared-redis.yml`를 겹쳐 Spring만 새 저장소를 사용하게 한다. 여기에 `compose.api.alb.yml`를 겹치면 사설 대상 포트 8082로 요청을 받는다. 대상 그룹은 HTTP 8082의 `/readyz`가 반환하는 200을 확인한다. 종합 `/actuator/health`는 DB와 Redis를 포함한다. 전환 전에는 Spring 이미지가 이 readiness 경로를 제공하는지 노드 자체에서 확인한다.

| 환경 설정 | 값과 적용 이유 |
| --- | --- |
| `SHARED_REDIS_HOST`, `SHARED_REDIS_PORT` | 두 노드가 같은 사설 Redis 주소와 포트를 사용한다. 기존 `REDIS_PASSWORD`는 비공개 설정에서 주입한다. |
| `ALB_TARGET_BIND_ADDRESS` | 해당 API 노드의 사설 IPv4다. 8082의 인바운드는 ALB 보안 그룹에서만 허용한다. |
| `ALB_SUBNET_CIDRS` | ALB에 지정한 서브넷 CIDR을 공백으로 구분한다. ALB는 기본 append 방식으로 클라이언트 주소를 전달하고 Caddy가 신뢰하는 마지막 프록시부터 주소를 판독한다. |
| `RETRIEVAL_INDEX_LAG_ALERT_SCHEDULING_ENABLED` | 변경 전의 알림 설정을 S1에 유지하고 S2는 false로 둔다. 두 노드가 동일한 알림을 보내는 상황을 피한다. |

두 번째 Spring에만 `compose.api.secondary.yml`을 설치한다. 최초 기동 시 마지막 `-f`로 추가하고, 이후 순차 배포는 같은 파일을 자동으로 읽는다. 주기적인 탈퇴·원고 정리, 관계·집계 작업은 첫 번째 노드가 수행한다. 두 노드의 HTTP 업무 요청 및 JVM/HTTP 지표는 각각 처리한다. 첫 번째 노드를 장기간 중단할 때는 주기 작업의 담당 노드도 전환한다.

AWS 자원의 생성이나 DNS 변경 없이 파일 조합을 확인할 수 있다. 해당 노드의 보호된 `api.env`를 사용하고 출력에는 설정값이 포함되지 않도록 한다.

```bash
docker compose --env-file api.env -f compose.api.prod.yml \
  -f compose.api.shared-redis.yml -f compose.api.alb.yml config --quiet
```

DNS 전환 중 기존 HTTPS 진입점도 함께 운영하는 S1은 `--profile legacy-edge`를 추가한다. S2는 ALB용 프록시와 Spring을 실행한다. Redis 승격 전에 두 노드가 공유 저장소의 인증 상태·한도·TTL을 읽는지 확인한다. 기존 Redis는 마지막 쓰기와 복제 오프셋을 확인한 뒤 승격하며, 새 저장소에서 쓰기를 받았다면 최신 데이터를 보존하는 방향으로 복구한다. 전환 기간에 `down`이나 `--remove-orphans`로 기존 Redis를 지우지 않는다.

ALB 리스너는 `/api/internal`과 하위 경로에 Worker의 실제 고정 출구 IP 조건을 함께 적용하고, 다른 출발지에서 해당 경로로 온 요청에는 403을 반환한다. 공개 일반 경로는 그 아래 우선순위에서 전달한다. 내부 키·작업 권한 검사는 Spring이 수행한다. 기존 도메인·사설 직접 경로의 접근 범위는 전환 시 따로 점검한다. [ALB 조건](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/rule-condition-types.html) · [프록시 주소 처리](https://caddyserver.com/docs/caddyfile/options#trusted-proxies)

`rolling-api-alb.yml`은 리스너·대상 그룹·전용 보안 그룹을 생성하는 CloudFormation 템플릿이다. 운영 스택에 적용하기 전에 두 가용 영역의 서브넷, API 전용 보안 그룹, 두 도메인을 포함한 서울 ACM 인증서, Worker의 실제 고정 출구 /32, 요청에 맞는 ALB idle timeout을 파라미터로 준비한다. 스택 생성만으로 API 대상을 등록하거나 운영 DNS를 바꾸지는 않는다. 8082는 ALB에서 API 보안 그룹으로 접근할 수 있고 Redis 6379는 API 보안 그룹에서만 접근할 수 있다. Worker 허용 규칙은 같은 경로의 기본 차단보다 먼저, 일반 공개 API는 그 뒤에 평가한다.

2026-11-28 서울 계정의 변경 전 조회에서 ALB와 ACM 인증서는 각각 0개였다. 기존 VPC에는 4개 가용 영역의 서브넷이 있었고 NAT 게이트웨이와 VPC 엔드포인트는 없었다. Worker에는 공인 IPv4가 있지만 연결된 Elastic IP는 0개였다. DNS의 권한 네임서버는 가비아다. 운영 반영 전 Worker 고정 출구를 확보하고 기존 연결 영향을 확인하며, 인증서 DNS 검증과 검증용 HTTPS 호스트를 준비한다. 공인 IP가 없는 Redis 노드의 설치·관리에 필요한 경로와 비용도 먼저 확정한다.

인증서가 아직 검증 중이면 `CertificateArn`을 비워 **대상 미등록 상태의 대상 그룹만** 먼저 생성할 수 있다. 이 단계는 ALB·리스너·보안 그룹을 만들거나 운영 노드에 연결하지 않는다. 인증서가 발급된 후 같은 스택을 갱신한다. Worker 고정 출구가 준비되기 전에는 `WorkerEgressCidr`를 비워 ALB의 내부 경로를 모두 차단하고 기존 Worker의 사설 직접 경로를 유지한다. 공개 Spring 검증을 먼저 수행할 수 있다.

### 순차 배포 활성화

두 대상이 실제로 서비스하고 각 노드가 저장소의 공유 Redis·ALB용 Compose 파일을 사용하도록 먼저 설치한다. 같은 배포 디렉터리 아래 `bin/probe-rolling-work`에 이 저장소의 `deploy/probe-rolling-work`를 설치한다. 이 스크립트는 해당 노드의 8080에서 인증된 작품 조회를 실제로 검증한다. 반복 운영에는 전용 합성 작품만 소유한 테스트 계정의 `email`, `password`, `workId` JSON을 루트 전용 `/etc/catchhole/rolling-canary.json`에 제공한다. 각 점검에서 로그인 후 작품을 읽고 해당 세션을 로그아웃한다. 단기 실험은 루트 전용 `/run/catchhole-rolling/access`와 `work-id`로 대신할 수 있다. 파일은 소유자 외 접근을 차단하고 코드·워크플로·SSM 명령·로그에 자격 증명을 넣지 않는다.

`API_EC2_INSTANCE_ID`는 기존 노드다. 두 노드가 healthy이고 사전 작품 조회에 성공하면 저장소 Actions 변수 `API_ROLLING_TARGET_GROUP_ARN`, `API_EC2_SECOND_INSTANCE_ID`를 함께 설정한다. 기존 두 값을 비워 두면 기존 단일 노드 배포 경로를 사용한다. 배포 역할에는 두 노드 한정 SSM 실행·결과 조회와 지정한 대상 그룹의 상태 조회·등록·해제 권한이 필요하다. 운영자를 포함해 동시에 한 배포만 수행한다.

워크플로는 직렬화된 기존 배포 작업에서 양쪽에 동일한 이미지 digest를 먼저 확보한다. 반대편이 healthy일 때 이전 digest를 노드에 기록하고 대상을 해제한다. 등록 해제 종료 후 새 버전의 노드 자체 readiness·종합 health·전용 작품을 확인하고 등록한다. 재등록된 대상이 healthy이고 인증된 작품이 조회된 뒤에만 다음 노드를 교체한다. 정상화에 실패하면 격리한 노드를 보관한 digest로 복귀시키고 회차를 실패로 기록한다. SSM 명령의 종료 여부를 확정할 수 없으면 먼저 명령 상태를 확인한다. 정상 peer에 배포를 계속하지 않는다. 명령 상태를 확정한 뒤 동일 릴리스를 재실행하면 격리된 대상부터 처리한다.

`api.env`의 이미지 참조는 노드 자체 검증 후 원자적으로 교체한다. 다른 구성·DB 마이그레이션 변경은 두 버전이 공존할 수 있도록 별도 준비한다. 설정 적용과 실제 트래픽 무중단 판정은 서로 다른 기록이다. 공개 HTTPS에서 배포 중 첫 응답과 쓰기 반영까지 측정한 뒤 결과를 남긴다.

### 기존 이미지로 두 Spring을 비교할 때

`rolling-api-nodes.yml`은 두 번째 Spring과 선택 가능한 사설 Redis를 만든다. Spring에는 기존 노드와 같은 Ubuntu AMI·인스턴스 프로파일을 지정한다. 두 번째 Spring 인바운드는 ALB의 8082와 Prometheus의 8081로 제한한다. Redis는 전용 인스턴스 역할과 공인 IPv4 한 개로 AWS Systems Manager에 아웃바운드 HTTPS 연결을 연다. 인바운드 SSH 규칙은 두지 않으며 6379는 두 Spring 보안 그룹에서만 허용한다. 앱은 Redis의 사설 IP를 사용한다. Redis 복제에 필요한 임시 인바운드는 복제 구간에만 적용한다. AWS 자원 생성과 Spring·Redis 설정 적용은 각각 검증한다.

기존 운영 digest에서는 앱 포트의 `/readyz`가 401, `/actuator/health`가 200이었다. 같은 앱의 성능을 비교하는 B·C 동안은 ingress 스택의 `TargetHealthPath`에 `/actuator/health`를 사용한다. DB 또는 Redis 상태가 나쁘면 이 경로도 비정상이 될 수 있으므로 의존성 장애 중에는 배포·측정을 중단한다. 두 노드에 readiness를 제공하는 버전을 배포하고 각각 200을 확인한 후 헬스체크를 `/readyz`로 전환한다.


Redis의 외부 통신에는 AWS가 할당하는 일반 공인 IPv4를 사용한다. 운영 주소는 사설 IPv4다. 서울 계정의 Elastic IP는 5개 모두 사용 중이었다. 인스턴스 교체 또는 고정 IP 할당 없이, 스택 반영 후 Redis의 기본 ENI에 `aws ec2 modify-network-interface-attribute --network-interface-id "$REDIS_ENI" --associate-public-ip-address`를 적용한다. 적용 전에 해당 보안 그룹에 CIDR 기반 인바운드와 SSH 규칙이 없는지 확인한다. 적용 후 EC2의 사설 IP 유지, 공인 IPv4 할당, SSM Online, Redis의 사설 IP 바인딩을 각각 확인한다.

# 서울 EC2의 Spring 기준선 한 회 측정

[18개 GET의 근거와 응답 계약](../../../docs/load-tests/2026-11-28-grafana-api-mix.md) · [AWS 1~4단계 계획](../../../docs/superpowers/plans/2026-11-28-spring-rolling-aws.md)

이 실행기는 1단계 AWS A의 한 회를 측정한다. 같은 버전의 k6와 실행기, 같은 전용 계정과 작품으로 3회 실행한다. 매 회차 계정별 18개 사전 확인 → 목표 VU까지 2분 증가 → 10분 유지 순서다. `--vus 20|50|100`으로 인원만 바꾼다. `--accounts 1`은 기존 단일 계정 대조군이고, `--accounts`를 VU 수와 맞추면 사람마다 다른 자료를 조회한다. 다음 회차는 최소 2분간 쉬고 API CPU와 DB 풀 대기가 평상시로 회복된 뒤 시작한다.

## 발생기와 데이터

1. 서울 리전의 독립 Linux EC2에 Python 3.9 이상과 k6를 준비한다. API·Worker와 다른 인스턴스를 사용한다. 발생기 CPU·메모리·네트워크 여유와 시계 동기화, Grafana의 API·JVM·Hikari 및 RDS 관측을 확인한다. 모니터링 호스트를 쓰면 Prometheus 스크레이프 누락도 확인한다.
2. 발생기에서 전용 계정이 소유한 합성 작품을 지정한다. [fixture.example.json](fixture.example.json)의 필드에 그 작품의 실제 기대값을 담은 사본을 저장한다. 예시는 오프라인 계약 검사에 쓰는 가상 값이다. 설정집은 UTF-8 본문 바이트와 SHA-256, 인물은 등록된 캐릭터 설정의 fact ID, 가계도는 노드·관계가 있는 그래프 반환 분기를 사용한다. 세계관·캐릭터 후보는 지정한 묶음의 첫 페이지에 있어야 한다. 두 공개 분석 Job은 이미 성공한 상태여야 한다. 토큰 원장 초기화와 데이터 준비는 정식 계측 전에 끝내고, 세 번의 회차 사이 데이터가 바뀌지 않게 한다.
3. 토큰 파일에는 그 계정의 액세스 토큰 한 개를 넣는다. 원장 기생성을 확인하고 매 회차 토큰의 남은 유효 시간을 확인한다. 실행기는 시작 시 15분 이상 남았는지, JWT 회원과 fixture 회원이 같은지 확인하고 실제 서버 인증 응답도 검증한다. 세 입력 파일은 발생기에서 소유자만 읽을 수 있게 둔다. 운영 비밀과 업무 데이터는 Git과 이슈에 올리지 않는다.

비공개 환경 기록 JSON에는 아래 필드를 넣는다. 실행기는 EC2 IMDSv2의 인스턴스 신원 문서에서 리전과 발생기 ID를 대조한다. 세 호스트의 역할은 AWS 자원 목록에서 확인한 값으로 채운다.

| 필드 | 기록할 값 |
| --- | --- |
| `generatorId`, `apiId`, `workerId` | 각 EC2 인스턴스 ID |
| `apiDigest`, `workerDigest`, `apiType`, `jvmHeap`, `hikariMax`, `rdsClass`, `redisVersion` | 실행 중인 버전과 실제 설정 |
| `trafficBefore`, `metricsWindow`, `creditBalance` | 직전 실사용 RPS와 구간, 관측 대시보드·시간대, 버스터블 인스턴스의 크레딧. 수집할 수 없는 값에는 사유를 쓴다. |
| `aiTokenAccountInitialized` | 테스트 회원의 원장을 준비하고 확인한 뒤 `true` |

### 독립 계정 비교 회차

`--accounts 20`으로 실행할 때는 fixture JSON에 회원별 객체 20개를 배열로 담고, 토큰 파일에는 같은 순서로 정식 로그인에서 얻은 액세스 토큰을 한 줄씩 넣는다. 기존 1계정 파일과 별도 실행 ID를 쓴다. 가입·원장 초기화·로그인은 계측 전에 끝낸다. 20개 토큰 모두 360개 사전 조회가 끝난 시점에 15분 이상 유효해야 한다.

VU는 회차 내내 같은 번호의 회원과 작품을 사용한다. 서울 검증 ALB에서 두 Spring의 상태도 확인하려면 관측기에 `--accounts 20` 또는 `--accounts 50`과 각각의 `--account-inputs`를 준다. 각 입력 디렉터리에는 동일한 순서의 고유 작품 배열과 액세스 토큰을 넣는다. 목표 VU와 계정 수가 다르면 실행을 거절한다. 실행기는 중복 회원·작품·토큰을 거르고 계정별 회원 정보와 작품 상세부터 18개 응답을 확인한다. 정식 구간의 1,000슬롯 배분, 2분 증가·10분 유지, 응답 후 1초 대기는 단일 계정 회차와 같다. 각 VU가 열 개의 1분 구간 모두에 자기 계정으로 요청을 보냈는지 검사한다. `summary.json`의 `accounts`에는 슬롯 번호별 시도·성공·오류·지연이 남는다.

비교 시 계정별 작품 목록 크기, 회차·후보·관계 수와 설정집 본문 크기를 맞추고 차이를 기록한다. 테스트 프로필의 페이크 이메일 발송기는 격리된 가입 환경에서만 사용한다. 운영 Spring의 EMAIL 가입은 SMTP를 요구한다. 별도 AWS 환경을 사용하면 같은 환경에서 1계정 대조군도 다시 측정한다. [환경별 이메일 발송](../../../docs/email-delivery.md)

## 실행과 중단

기존 EC2에서 다음 명령으로 한 회를 실행한다. 같은 실행 ID로 다시 실행하면 기존 기록을 보호하기 위해 중단한다. 다른 구성으로 전환하기 전에 세 회차와 미완료 회차를 모두 보존한다.

```sh
python3 scripts/load-tests/spring-baseline/baseline.py \
  --run-id aws-a-01 --output ~/catchhole-results \
  --fixture ~/catchhole-private/fixture.json \
  --token ~/catchhole-private/access-token \
  --manifest ~/catchhole-private/manifest.json
```

HTTP 5xx 또는 전송 실패가 발생기에서 관측한 응답 순서로 두 건 연속이면 신규 부하를 중단한다. DB 풀 획득 실패, 예기치 않은 컨테이너 재시작, 실사용 장애 신호는 함께 보고 있는 운영자가 Ctrl-C로 중단한다. 401·예상 밖 상태·본문 불일치는 실패로 보존한다. 중단 시 다음 회차를 자동 실행하지 않는다.

각 디렉터리에 환경과 도구 버전을 담은 `manifest.json`, 요청 시작과 응답을 담은 `events.ndjson`, 집계한 `summary.json`이 남는다. 원시 이벤트에는 경로 별칭, VU·반복 순번, 시각, HTTP·TLS·연결 시간, UTF-8 디코딩 본문 바이트, 업무 검사 결과를 기록한다. 논리 요청 ID와 Spring이 응답 헤더에 돌려준 요청 ID를 함께 저장해 서버 로그와 대조한다. 클라이언트 종단 지연은 HTTP 호출 시작부터 본문 수신 완료까지이며 JSON 검증 시간은 제외한다. 성공 응답의 p50·p95·p99·최대값과 오류 유형을 별도로 표시한다. 성공 RPS의 분모는 완주한 600초다. 발사·응답 쌍의 전체 수를 k6의 독립 HTTP 카운터와 대조한다. 18개 사전 검증, 10분의 각 분에 관측된 목표 VU 요청, 실제 종료시각을 확인하며 기록 누락이나 부하 미달은 정상 회차에서 제외한다. 집계의 `complete`는 실행 창 완주, `evidenceComplete`는 경로별 발사·응답 확보, `checksPassed`는 업무 검증과 작품 조회 지연 기준까지 충족한 경우다. 발행 전에 발생기 자원 포화와 서버 관측 누락을 대조한다.

관계 후보 목록·가계도 두 경로에서 중단된 장편 작품을 이어서 측정할 때는 `--route-mix without-relationships`를 지정한다. 사전 확인과 정식 구간 모두 같은 16개 경로만 호출한다. 원래 각 5슬롯인 두 경로를 제외해 한 주기가 990슬롯이며, 실행 결과의 `routeMix`로 원래 18개 측정과 구분한다.

운영 도메인 전환 전 ALB 비교에는 `--ingress rolling`을 사용한다. 이 옵션은 인증된 작품 요청을 `https://api-rolling.catchhole.com`으로 보내고 선택한 진입점을 회차 manifest에 기록한다. 기본값 `production`은 기존 운영 도메인을 사용한다. 실행 전 ALB 대상 수와 두 경로의 응답을 확인한다.

198화 두 노드의 50 VU에서 실패가 기록된 경로를 분리한 추가 시험은 `--route-mix remaining-11`을 쓴다. 18개 중 관계 후보·가계도·인물 상세·설정집·회원 조회·작품 목록·설정 후보를 제외한다. 남은 조회의 원래 687슬롯과 응답 후 1초 대기를 유지한다. 첫 실패 응답은 즉시 중지한다. 노드별 관측기는 10초 간격의 표본에서 DB 연결 대기 발생, Spring 프로세스 CPU 85% 이상 또는 필수 지표 누락이 보이면 중지한다. 앞선 50 VU에서 연속 오류 조건이 발동하기 전에 회원 조회까지 지연된 점을 반영한 기준이다. 종료 시각·실제 동시성·완료되지 않은 요청을 함께 기록한다.

## 인프라 이전 전후 재측정

이전 전에는 현재 코드·현재 AWS 구성을 (가)로 기록한다. 이전 직후 같은 앱 이미지로 새 인프라에서 (나)를 실행한다. 코드 변경 후 동일한 새 인프라에서 (다)를 실행한다. 각 비교는 같은 경로 집합과 데이터, k6 `v2.1.0`, 5초 요청 제한, 실행 모드를 사용한다.

**입력 준비.** 운영에서 측정할 주소와 단계·시간을 먼저 확인받는다. 대상과 독립된 발생기에 회원의 전용 테스트 토큰, 9화와 198화 작품의 별도 fixture JSON, 현재 구성의 private manifest를 둔다. 파일 권한은 600으로 한다. `approvedTarget`은 사용할 HTTPS origin, `generatorRegion`·`generatorType`은 실제 발생기 환경을 기록한다. `apiDigest`, `workerDigest`, `apiType`, `jvmHeap`, `hikariMax`, `rdsClass`, `redisVersion`, `trafficBefore`, `metricsWindow`, `creditBalance`는 현재 값으로 갱신한다. 클라우드나 사양에 따라 지표가 없으면 수집되지 않은 사유를 문자열로 기록한다. 기존 진입점을 쓰는 서울 AWS 감독 실행기는 현재 EC2·대상 그룹을 대조하고 별도 manifest를 작성한다.

데이터베이스 이전에 해당 테스트 계정과 두 작품이 포함돼 있다면 복원 뒤 실제 로그인과 작품 소유권부터 확인한다. 별도로 복원할 경우 기존 테스트 작품의 scoped DB 내보내기와 원고·설정집 객체를 같은 버전으로 복원하고 회원·작품·회차·인물·후보·분석·관계 참조를 검증한다. 198화의 회차 1–198과 저장 본문 해시, 인물 1,443행(활성 1,440명), 세계관 550개, 설정 후보 9,445개, 설정집 해시, 관계 후보·그래프를 [기준 확인 기록](../../docs/load-tests/results/2026-11-28-spring-rolling/sanguo-198-review-verification.json)과 대조한다. 9화도 기존 fixture에서 설정집 해시와 그래프·기대 ID를 대조한다. 이전 후 ID가 달라지면 fixture 참조를 재매핑하고 양쪽 데이터 일치 근거를 기록한다. 원본과 인증 정보는 비공개 보관 경로에 둔다.

이전 전 검증한 범위는 [작품 재현 검증 JSON](../../docs/load-tests/results/2026-11-28-aws-migration-baseline/fixture-replay-verification.json)에 있다. 팀 장비의 제한된 백업에는 두 작품의 관련 DB 행과 설정집 내용, SHA-256이 일치하는 1–198화 원고 압축본이 있다. 별도 복원이 필요하면 다음 순서로 진행한다.

1. 팀의 비공개 경로에서 `work-cases.cms`를 복호화한다. 두 묶음은 각각 `meta.json`의 기존 fixture·행 수·설정집 객체 정보, `src-*.gz`의 테이블별 행 JSON, `setting-book-object`의 본문을 포함한다. 마지막 분석 묶음·완료 작업·관계 후보를 `meta.json`과 대조한다.
2. 동일 Flyway 버전의 테스트 DB에서 작품·회차·설정집 및 종속 데이터부터 복원하고 FK와 객체 키를 점검한다. 계정은 승인된 전용 회원에 매핑한다. `manuscript-001-198.zip`의 각 파일을 회차별 `content_hash`와 SHA-256으로 대조한 뒤 새 버킷의 객체에 연결한다. 두 설정집은 보관된 본문 바이트와 해시를 복구한다.
3. 대상의 정상 로그인 토큰으로 지정 계정과 각 작품이 연결되는지 확인한다. 사전 확인의 18개 응답 모두를 통과한 뒤 세 모드의 요청량을 비교한다.

백업 복호화와 아카이브 읽기를 검증했다. `archive_dir`에 백업이 저장된 비공개 디렉터리를 지정하면 복원 전 아카이브 목록을 확인할 수 있다.

```bash
openssl cms -decrypt -binary -inform DER -in "$archive_dir/work-cases.cms" \
  -recip "$archive_dir/work-cases-cert.pem" -inkey "$archive_dir/work-cases-key.pem" \
  | tar -tzf -
```

두 작품의 응답 외에 계정 단위 조회도 대조한다. 기존 테스트 계정의 작품 목록은 측정 시 41개였다. DB 전체를 이전하면 같은 목록이 조회되는지 확인한다. 두 작품을 별도 복원하는 경우에는 작품 목록 수와 응답 크기, 토큰 원장 잔액, 결제 자료 접근 여부도 사전 확인한다. 이 조건이 달라진 경로는 결과에 차이를 기록하고 해당 경로와 전체 혼합의 증감률을 미확정으로 둔다.

```bash
# 발생기의 기존 테스트 계정 입력과 확인받은 대상 주소를 제공한다.
target=https://api-rolling.catchhole.com
python3 baseline.py --mode fixed --rate 5 --route-mix all --target "$target" \
  --fixture "$input/198/fixture.json" --token "$input/198/access" --manifest "$input/manifest.json" \
  --run-id ga198-fixed5-1 --output "$results"

python3 baseline.py --mode vu --vus 20 --route-mix all --target "$target" \
  --fixture "$input/198/fixture.json" --token "$input/198/access" --manifest "$input/manifest.json" \
  --run-id ga198-vu20-all-1 --output "$results"

python3 baseline.py --mode idle --route-mix all --target "$target" \
  --fixture "$input/9/fixture.json" --token "$input/9/access" --manifest "$input/manifest.json" \
  --run-id ga9-idle-1 --output "$results"
```

각 실행은 새 실행 ID를 쓴다. 고정률은 승인된 5→10→20→30 RPS 각 300초이며 단계마다 실제 운영 상태를 확인한다. k6는 예약·시작·발생기 누락을 대조하도록 고정률의 VU를 `rate × 5 + 2`개로 제한한다. 고정률에서 대기 시간은 요청 발사 간격으로 결정된다. VU는 `--vus 20` 또는 `50`, `--route-mix all` 또는 `without-relationships`를 지정한다. 1 VU는 두 fixture에서 각각 18종 × 30건을 순차 실행하며 응답 뒤 1초 쉰다. 사전 호출은 집계에서 제외한다.

운영에서는 자동 중단 감독기를 함께 사용한다. 서울 AWS의 두 대상은 `guarded_round.py --base "$base" --topology "$topology" --name ga198-fixed5-1 --mode fixed --rate 5 --mix all`로 실행한다. `--guard-check cpu`와 `--guard-check pool`은 5 RPS에서 발사가 시작된 뒤 각각 CPU 85%·Hikari 대기 표본을 감독기의 판단에만 주입한다. 실제 노드 계측은 그대로 기록한다. 발사가 시작됐고 종료 신호 뒤 새 시작이 멈췄는지 보호 시험 결과로 보존한다. 감독기 없는 예시는 격리 대상에 사용한다. 새 인프라의 운영 측정에서도 동일 신호의 중단과 종료를 먼저 확인한다.

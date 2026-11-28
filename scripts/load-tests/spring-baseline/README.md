# 서울 EC2의 Spring 기준선 한 회 측정

[18개 GET의 근거와 응답 계약](../../../docs/load-tests/2026-11-28-grafana-api-mix.md) · [AWS 1~4단계 계획](../../../docs/superpowers/plans/2026-11-28-spring-rolling-aws.md)

이 실행기는 1단계 AWS A의 한 회를 측정한다. 같은 버전의 k6와 실행기, 같은 전용 계정과 작품으로 3회 실행한다. 매 회차 18개 사전 확인 → 2분에 걸쳐 20 VU 도달 → 20 VU 10분 순서다. 다음 회차는 최소 2분간 쉬고 API CPU와 DB 풀 대기가 평상시로 회복된 뒤 시작한다.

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

각 디렉터리에 환경과 도구 버전을 담은 `manifest.json`, 요청 시작과 응답을 담은 `events.ndjson`, 집계한 `summary.json`이 남는다. 원시 이벤트에는 경로 별칭, VU·반복 순번, 시각, HTTP·TLS·연결 시간, UTF-8 디코딩 본문 바이트, 업무 검사 결과를 기록한다. 논리 요청 ID와 Spring이 응답 헤더에 돌려준 요청 ID를 함께 저장해 서버 로그와 대조한다. 클라이언트 종단 지연은 HTTP 호출 시작부터 본문 수신 완료까지이며 JSON 검증 시간은 제외한다. 성공 응답의 p50·p95·p99·최대값과 오류 유형을 별도로 표시한다. 성공 RPS의 분모는 완주한 600초다. 발사·응답 쌍의 전체 수를 k6의 독립 HTTP 카운터와 대조한다. 18개 사전 검증, 10분의 각 분에 관측된 20 VU 요청, 실제 종료시각을 확인하며 기록 누락이나 부하 미달은 정상 회차에서 제외한다. 집계의 `complete`는 실행 창 완주, `evidenceComplete`는 경로별 발사·응답 확보, `checksPassed`는 업무 검증과 작품 조회 지연 기준까지 충족한 경우다. 발행 전에 발생기 자원 포화와 서버 관측 누락을 대조한다.

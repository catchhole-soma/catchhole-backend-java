# AWS 부하테스트에 사용할 공개 Spring API

2026-11-28 기준 [#446](https://github.com/catchhole-soma/catchhole-backend-java/issues/446)의 1~4단계에서 같은 부하를 재현하는 데 사용하는 표다. 다음 운영 관측값과 AWS 합성 부하 결과는 각각 보존한다. [단계별 계획](../superpowers/plans/2026-11-28-spring-rolling-aws.md) · [AWS 실행 기록](2026-11-28-rolling-api.md)

## 운영에서 관측한 요청

**2026-11-21 10:00부터 11-28 10:00까지(KST)** 운영 Grafana의 ‘사용자 API별 사용량 · 성능’에서 `prod`, 전체 API 인스턴스를 선택했다. 공개 버전 경로에서 관리자 경로를 제외하고 호출이 있었던 메서드·경로 116개 행을 확인했다. 이 표의 모든 메서드 합은 약 5,353.07회, GET 합은 약 3,932.07회였다. 기존 작품 목록과 단건 조회는 283.01회로 GET의 **7.20%**였다. 아래 18개는 3,256.07회로 **공개 GET의 82.81%**, 모든 메서드의 **60.83%**를 차지했다. 호출 수는 Prometheus `increase`의 구간 경계 보간과 표 표시 자릿수를 반영한 근삿값이다. 사용자 수, 동시성, 순간 피크와는 단위가 다르다. [고정 구간의 운영 패널](https://monitoring.catchhole.com/d/catchhole-api/db0d4b1?viewPanel=17&from=2026-11-21T01%3A00%3A00.000Z&to=2026-11-28T01%3A00%3A00.000Z&var-environment=prod&var-api_instance=%24__all) · [패널 쿼리 정의](../../deploy/monitoring/grafana/dashboards/catchhole-api.json)

호출 수·평균·오류율은 패널에서 확인했다. 전체 경로를 한꺼번에 조회한 패널의 지연 히스토그램 쿼리가 시간 초과되어 p95는 Grafana Explore에서 같은 데이터 소스·종료 시각에 아래와 같이 선정 경로를 2~4개씩 묶어 재조회했다. `uri`에는 정확한 라우트 템플릿을 사용한다. p95는 서버 측 히스토그램의 추정치다. 이 구간의 전체 스크레이프 공백 여부는 미확인이므로 관측된 요청을 분모로 사용한다.

```promql
1000 * histogram_quantile(0.95,
  sum by (le, uri) (increase(http_server_requests_seconds_bucket{
    job="catchhole-backend", application="catchhole-backend", environment="prod",
    method="GET", uri=~"/api/v1/works/[^/]+/(family-tree/explore|relationship-candidates)"
  }[7d]))
)
```

## 운영 피크와 테스트 강도

위 7일 구간에 대해 Grafana와 같은 서울 모니터링 EC2의 Prometheus에서 1분 간격 10,080개 시점의 `sum(rate(...))`를 계산했다. 첫 평가는 11월 21일 10:01, 마지막 평가는 11월 28일 10:00(KST)이다. 5분 창은 각 평가 시각 직전 5분을 사용한다. 운영 A 합성 시험은 이 구간 이후에 시작했다.

| 범위 | 1분 평균 최고 RPS · KST | 5분 평균 최고 RPS · KST |
| --- | --- | --- |
| 공개 API 전체 메서드 | 1.48889 · 11/21 20:43 | 0.70877 · 11/27 06:03 |
| 공개 GET 전체 | 1.20000 · 11/21 20:43 | 0.65965 · 11/23 05:25 |
| 측정 대상 18개 GET | 1.11111 · 11/27 20:50 | 0.65965 · 11/23 05:25 |

공개 범위는 패널 17과 같은 `job="catchhole-backend",application="catchhole-backend",environment="prod",uri=~"/api/v[0-9]+/.*",uri!~"/api/v[0-9]+/admin(/.*)?"`이다. 전체·GET·선정 GET 각각의 `http_server_requests_seconds_count`에 `rate`를 먼저 적용한 뒤 모든 인스턴스를 합산했다. GET은 `method="GET"`을 추가하고 선정 GET은 아래 표의 정확한 18개 URI 템플릿만 포함했다. 각 구간의 최댓값은 발생 시각과 함께 기록했다. 같은 평가 시점에서 `min(min_over_time(up{job="catchhole-backend",environment="prod"}[1m]))`은 10,080회 모두 1이었다. 이 검사는 매 순간의 수집이나 1초 순간 피크까지 보장하지 않는다. [고정 구간 Grafana](https://monitoring.catchhole.com/d/catchhole-api/db0d4b1?viewPanel=17&from=2026-11-21T01%3A00%3A00.000Z&to=2026-11-28T01%3A00%3A00.000Z&var-environment=prod&var-api_instance=%24__all)

## API별 선택 근거와 합격 응답

호출량 상위 GET 13개로 자주 발생하는 일을 반영했다. 여기에 작품 단건(배포 감시 기준), 인물·세계관 상세(확정 데이터 탐색), 관계 후보와 가계도(낮은 빈도와 긴 지연)를 추가했다. 짧은 계산부터 객체 저장소 읽기·후보 집계·그래프 탐색까지 같은 입력으로 비교한다. 표의 모든 요청은 GET이다. 경로 앞에는 `/api/v1`을 붙이며, `W`는 `/works/{workId}`다. 평균·p95의 단위는 ms다. 배정은 1,000요청 중 횟수이며 이를 10으로 나누면 %다.

| GET 경로 | 운영 호출(약) | 평균 | p95 | 1,000회 배정 | 실행 입력·응답 검증과 선정 이유 |
| --- | ---: | ---: | ---: | ---: | --- |
| `W/analysis-jobs/progress` | 413.01 | 12.01 | 21.75 | 127 | 완료된 공개 Job 2개의 `analysisJobIds`를 전달하고 응답 ID 순서·상태를 대조한다. 분석 화면의 빈번한 폴링을 재현한다. |
| `W/world-setting-candidates/progress` | 413.01 | 12.27 | 22.57 | 127 | 고정 `batchId`로 비교 대기·처리 중·토큰 중단 건수를 대조한다. 분석 Job 폴링과 비슷한 빈도로 다른 집계를 읽는다. |
| `/ai-token-usages/me` | 292.01 | 9.48 | 19.01 | 90 | 사용량 화면의 지급·사용·예약·잔여 값을 전용 계정의 기대값과 대조한다. 계정 원장이 초기화된 상태로 잰다. |
| `/payment-reviews/access` | 273.01 | 7.10 | 14.08 | 84 | 일반 계정의 `allowed=false`를 확인한다. 최근 자주 호출된 가벼운 회원별 기능 접근 조회다. |
| `W/setting-books/{settingBookId}` | 266.01 | 47.77 | 81.46 | 82 | 설정집 ID·작품 ID와 고정 본문의 길이·해시를 확인한다. DB 조회 후 객체 저장소에서 실제 본문을 읽는 경로다. |
| `W/setting-candidates` | 257.01 | 69.05 | 147.08 | 79 | `batchId`, 첫 페이지 20개로 고정하고 묶음 ID·기대 후보를 확인한다. 캐릭터 후보 검토의 집계와 목록을 함께 읽는다. |
| `/works` | 211.01 | 9.95 | 20.79 | 65 | 전용 계정의 작품 수와 기대 ID를 확인한다. 작품 선택 진입 시 목록 크기에 따른 비용을 본다. |
| `W/world-setting-candidates` | 196.00 | 65.27 | 217.73 | 60 | 같은 `batchId`, 첫 페이지 20개에서 묶음 ID·세계관 후보를 대조한다. 가벼운 진행 조회와 같은 화면에서 쓰는 무거운 목록을 비교한다. |
| `/auth/me` | 167.00 | 5.71 | 11.49 | 51 | 유효한 JWT로 전용 회원 ID를 확인한다. 인증된 화면 진입과 세션 확인의 짧은 요청을 대표한다. |
| `W/analysis-jobs/batches` | 144.00 | 64.78 | 219.22 | 44 | `page=0&size=10&kind=ALL`에서 기대 배치를 확인한다. 대시보드가 읽는 배치별 작업·검토 현황 집계다. |
| `W/episodes` | 140.00 | 22.19 | 55.92 | 43 | 고정한 회차 수와 기대 회차 ID를 확인한다. 회차가 늘면 응답 크기가 달라지는 작품 대시보드 경로다. |
| `W/characters` | 134.00 | 16.92 | 39.71 | 41 | 첫 페이지 24개에서 기대 인물 ID와 페이지 정보를 확인한다. 등록 인물 탐색의 목록 비용을 분리한다. |
| `W/analysis-jobs/{analysisJobId}` | 119.00 | 19.18 | 41.10 | 36 | 완료된 Job의 ID·상태를 대조한다. 진행 폴링 뒤 한 작업의 결과 요약을 여는 경로다. |
| `W/characters/{characterId}` | 84.00 | 57.92 | 165.54 | 26 | 고정 인물 ID와 등록된 설정을 확인한다. 목록에서 인물 상세로 들어갈 때 늘어나는 일을 측정한다. |
| `W` | 72.00 | 9.48 | 19.46 | 22 | 소유 작품 ID를 확인한다. 단건 소유권 조회이며 배포 중 쓰기 결과를 재조회할 때도 사용한다. |
| `W/world-settings/{worldSettingId}` | 43.00 | 92.71 | 177.28 | 13 | 세계관 설정 ID·작품 ID·기대 속성을 확인한다. 후보 검토 후 확정된 설정을 읽는 별도 경로다. |
| `W/relationship-candidates` | 17.00 | 201.40 | 639.77 | 5 | 첫 페이지 20개에서 기대 관계 후보를 확인한다. 빈도는 낮지만 가족 관계 후보를 여는 지연이 크다. |
| `W/family-tree/explore` | 15.00 | 251.60 | 738.20 | 5 | `includeHistorical=false`·중심 인물 미지정으로 고정한다. 구성한 작품의 예상 그래프 분기와 노드·관계 수를 확인한다. 가장 느린 선정 경로다. |
| **합계** | **3,256.07** | | | **1,000** | 모든 경로에서 HTTP 200, `success=true`, 해당 행의 업무 조건을 함께 검사한다. |

분석 진행 조회는 이미 있는 작업을 읽는다. 2개 ID는 묶음 응답의 순서를 검증하기 위한 실험 입력이며 운영의 평균 묶음 크기는 미측정이다. 가계도도 관측 지표에서 조회 조건·작품 크기를 구분할 수 없어 쿼리와 그래프 크기를 고정한다. 요청 본문·원고·실제 ID를 공개 집계에 남기지 않는다. [분석 폴링 호출](https://github.com/catchhole-soma/catchhole-front/blob/f661c090c64a7873b0568afdbcda492b9cc4398b/src/app/hooks/useAnalysisJobProgress.ts#L53) · [세계관 폴링 호출](https://github.com/catchhole-soma/catchhole-front/blob/f661c090c64a7873b0568afdbcda492b9cc4398b/src/app/components/catchhole/SEpisodeUpload.tsx#L1119) · [배치 조회](https://github.com/catchhole-soma/catchhole-front/blob/f661c090c64a7873b0568afdbcda492b9cc4398b/src/app/components/catchhole/S1Dashboard.tsx#L466) · [가계도 조회](https://github.com/catchhole-soma/catchhole-front/blob/f661c090c64a7873b0568afdbcda492b9cc4398b/src/app/components/catchhole/relationship/FamilyTreeView.tsx#L35)

## 실행과 비교

1. **데이터를 먼저 고정한다.** 전용 계정의 읽기 작품에 회차·배치·완료 Job·양쪽 후보·인물·관계·세계관 설정·작은 합성 설정집을 준비한다. 별도 작품을 쓰기 관측용으로 둔다. AI 사용량 GET에는 원장이 없으면 생성하는 분기가 있어 준비 시점에 한 번 초기화하고 잔액·예약액을 확인한다. 가계도에는 실제 관계가 있고 후보 첫 페이지에 기대 항목이 있어야 한다. 최초 1 VU가 18개를 한 번씩 검사한다. 실패 시 데이터를 바로잡은 뒤 시작한다. 작품·회차·후보·관계 수, 본문 바이트, 입력 버전과 체크용 해시를 A·B·C에서 고정한다. [원장 초기화](../../src/main/java/org/monitoring/catchholebackend/domain/aitoken/service/AiTokenServiceImpl.java) · [설정집 본문 읽기](../../src/main/java/org/monitoring/catchholebackend/domain/upload/service/SettingBookServiceImpl.java) · [가계도 계약](../family-tree-v1.md)
2. **관측된 분포대로 보낸다.** 선정 18개 안에서 각 호출 수를 정규화한다. 1,000슬롯의 몫을 내림하고 남는 슬롯을 소수점이 큰 순서로 배정했다. 한 경로에 배정된 횟수를 w라 할 때 j번째 슬롯(0부터)의 위치를 (j+0.5)/w로 정한다. 18개 경로의 슬롯을 위치 오름차순으로 정렬하고 동률이면 위 표의 경로 순서를 쓴다. 이 고정 순환표를 단일 발생기에서 시나리오 전체 반복 순번으로 선택한다. 한 반복은 GET 한 건이다. 20 VU 때의 18개 GET 직접 비교는 50·100 VU에서도 같은 슬롯표와 응답 후 1초 대기를 적용한다. 각 회차의 18개 경로별 실제 시도 수와 성공 건수, p95/p99 및 표본 수를 전부 기록한다. 성장 목표 50·100명에서는 작가별 화면 행동과 폴링을 재생하고, 그 결과의 경로별 호출 비율을 위 표와 대조한다. 화면 요청 순서와 체류 시간을 같은 버전으로 A·B·C 및 로직 변경 전후에 재사용한다. 종료 시에는 실제 경로별 시도 건수·비율을 기록한다.
3. **같은 입력량으로 비교한다.** B와 C에서 20 RPS × 300초 × 3회. 한 회당 6,000슬롯이므로 목표는 행별 배정 × 6이다. 예를 들어 진행 조회 각각 762건, 관계 후보와 가계도 각각 30건이다. 발사 누락은 k6의 dropped iterations와 전체 예정·실제 시작 건수로 확인하고 누락 회차는 같은 입력량 비교에서 제외한다. 20 RPS는 용량 검증용 실험값이다.
4. **느린 소수 경로를 따로 읽는다.** 회차·경로마다 건수, 실패 유형, 성공 RPS, 클라이언트 p50/p95/p99와 최대값을 기록한다. 테스트 판독 기준으로 p95는 성공 100건 미만, p99는 1,000건 미만이면 참고치로 표시한다. 각 꼬리에 약 5개·10개 관측값을 확보하려는 기준이다. 예컨대 30건에서 나온 p99로 두 서버 간 회귀를 판정할 수 없다. 같은 부하·데이터·구성의 3회 분포를 함께 보고, 결론을 내릴 표본이 부족하면 그대로 기재한다. 클라이언트와 서버의 차이는 ALB/연결 시간, Spring·Hikari·RDS, 설정집은 객체 저장소 시간을 대조해 해석한다.
5. **비교할 수 있는 범위를 표시한다.** 운영 GET에는 오류도 포함된다. 예를 들어 `/auth/me`는 4xx 28.14%였다. 원인은 이 패널로 판별할 수 없다. 이번 유효 JWT 시나리오에서는 예상 밖 4xx도 실패다. 18개 경로 모두 패널에 표시된 5xx는 0%였다. 나머지 GET 약 17.19%에는 피드백 프롬프트·최초 분석 완료 리포트 등이 있다. OPTIONS, 업로드, 분석 생성, 로그인 시도, 운영의 실제 계정·데이터 크기 분포는 이 읽기 부하의 범위 밖이다. A 직전의 최신 7일도 같은 필터로 기록하되, 실험 도중 비중을 바꾸면 새 버전으로 A부터 다시 비교한다.

## 배포 중 쓰기와 검토 화면 쓰기

**3단계 배포 연속성.** 기본 배포는 18종 혼합 20 VU에서 시작한다. 50·100 VU의 순차 배포는 한 대가 해당 부하와 감시 요청을 먼저 감당한 경우에 측정한다. 각 실행의 배경 부하 위에 작품 목록·상세를 각각 초당 2회 독립 호출한다. 두 경로는 응답 기대값이 안정적이고 500ms마다 비교할 수 있다. 같은 시간에 전용 작품에 5초마다 소개를 순번으로 PATCH한 뒤 GET해 커밋을 검증한다. 첫 시도와 응답 본문을 기준으로 배경 18종과 독립 감시의 실패를 모두 집계한다. 저빈도 경로는 표본 사이에 생긴 장애까지 감지할 수 없으므로 경로별 최대 관측 공백을 함께 남긴다. Worker의 새 분석을 시작할 필요가 없다.

**4단계 검토 쓰기 확인.** 운영에서 캐릭터 후보 수정은 약 35회, 세계관 후보 수정안 저장은 약 32회였다. 작품 수정은 약 1회여서 배포용 단일 쓰기 결과를 검토 화면 전체에 일반화할 수 없다. B·C의 기본 읽기 회차가 끝난 뒤 각각 2분씩, 전용 검증 작품에서 한 writer가 5초마다 아래 두 종류를 교대로 호출한다. 1구성당 각 12건을 예정하며 매번 후속 상세 GET을 완료한 뒤 다음 순번으로 넘어간다. 직전 작업이 5초 안에 끝나지 않으면 해당 슬롯은 누락으로 기록하고 겹쳐 보내지 않는다. 이 4분과 준비·복원은 읽기 측정 시간과 따로 기록한다.

- `PATCH W/setting-candidates/{candidateId}`는 비교가 끝난 수동 단일 회차 검토 그룹의 편집 가능한 문자열 후보를 사용한다. 이 그룹은 값 변경 시 새 비교 Job을 예약하지 않는다. 원래 속성명을 유지하고 직전 updatedAt과 순번 값을 보낸다. 그룹 조건이 다르면 측정 대상에서 제외한다. 상세 GET에 같은 `batchId`를 전달해 값·현재 버전을 확인한다. [요청 계약](../../src/main/java/org/monitoring/catchholebackend/domain/character/dto/request/SettingCandidateUpdateRequest.java) · [비교 작업 예약 분기](../../src/main/java/org/monitoring/catchholebackend/domain/character/service/SettingCandidateServiceImpl.java)
- `PATCH W/world-setting-candidates/decisions`는 같은 회차 묶음의 수정 가능한 후보 한 개를 사용한다. 검토 메모만 순번으로 바꾸고 다른 수정안 필드는 초기값을 유지한다. 상세 GET에 후보 ID·`batchId`를 전달해 저장한 메모를 대조한다. [요청 계약](../../src/main/java/org/monitoring/catchholebackend/domain/worldsetting/dto/request/WorldSettingCandidateDecisionUpdateRequest.java)

두 쓰기는 확정·재분석을 호출하지 않는다. 비공개 전용 데이터에서 시작·종료 값을 대조하고 복원 가능한 값과 바뀐 수정 시각을 구분해 기록한다. 충돌·응답 유실·순번 미확인 시 재전송을 멈추고 최종 상태를 확인한다. 각 12건은 기능·커밋 검증 표본이며 쓰기 최대 처리량 결론에는 사용하지 않는다.

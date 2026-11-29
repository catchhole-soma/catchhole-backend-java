# 인프라 이전 전 AWS 비교 기준

[이슈 #446](https://github.com/catchhole-soma/catchhole-backend-java/issues/446) · [재측정 절차](../../scripts/load-tests/spring-baseline/README.md#인프라-이전-전후-재측정)

**비교 순서**는 (가) 현재 AWS·현재 코드, (나) 새 인프라·같은 코드, (다) 새 인프라·수정 코드다. (가)는 2026-11-29에 측정과 원자료 보존을 완료했다. 같은 테스트 계정, 9화와 198화 작품, 요청 유형·비중·시간 제한, k6 버전을 되풀이한다. 50개 운영 계정·작품 복제는 보류했다. [보류 계획](../superpowers/plans/2026-11-28-spring-50-authors-aws.md)

## 2026-11-28 (가) 운영 구성

| 자원 | 실제 조회값 |
| --- | --- |
| 서울 검증 ALB | `api-rolling.catchhole.com`, 공개 Application Load Balancer, 2a·2d의 대상 2대, health `/actuator/health` |
| Spring | `t3.medium` 2대, 각각 ap-northeast-2a·2d. 운영 일반 주소에는 기존 Caddy도 연결됨 |
| JVM | 두 노드 `-Xms256m -Xmx1536m` |
| Hikari | 두 노드 각각 최대 10개, 최소 유휴 2개 |
| 앱 커밋 | 두 노드 `682233b43c9c0a0a601e850ec1ff86d9716391ea`, `sha-682233b` 이미지 |
| 공유 Redis | 별도 EC2 `t3.micro` 1대, `redis:7.4.10-alpine3.21`. 두 Spring은 Redis의 사설 주소 사용 |
| RDS | `db.t4g.small`, PostgreSQL 16.14, gp3 30 GiB, 단일 AZ |
| 부하 발생기 | 서울 `t3.small`에서 k6 `v2.1.0` 실행. 앱 노드와 별개 |

[사양 원본 JSON](results/2026-11-28-aws-migration-baseline/infrastructure.json)

## 단계별 실행 기준

1. **같은 요청량 비교**에 198화·단일 계정·18종을 사용한다. 고정 5·10·15·20·30 RPS를 300초로 설정한다. 예정 1,500·3,000·4,500·6,000·9,000건이며, 시작·발생기 누락·종료 미관측 수는 각각 집계한다. 첫 5초 시간 초과·5xx가 나온 단계에서 증가를 멈춘다. 해당 단계는 회복을 확인한 뒤 두 번 더 관측하고, 무오류로 통과한 가장 높은 단계는 세 회차를 채운다.
2. **기존 VU 방식 비교**에는 198화·단일 계정, 동시성 20·50, 2분 증가·10분 유지, 응답 후 1초 대기를 사용한다. 18종과 16종의 20 VU는 각각 세 회차를 확보한다. 16종의 50 VU는 이전 한 회차에 두 회차를 더해 첫 실패 시점의 재현 여부를 확인한다. 목표 VU와 실제 시작 VU, 관측 성공 RPS를 함께 쓴다.
3. **단건 기준**에는 9화와 198화 각각에 1 VU, 18종 × 30건을 사용한다. 매 요청 뒤 1초 쉬고 사전 확인은 표본에서 뺀다. 경로별 중앙값과 최댓값을 보존한다.
4. **증거 보존**은 회차별 요청 집계와 Prometheus 시계열, CloudWatch 숫자 파일, Grafana 캡처를 함께 남긴다. API의 p50/p95/p99는 요청 수와 실패율을 같이 표시한다. 운영 트래픽이 섞인 서버 지표와 k6 요청만의 수치를 분리한다.
5. **순차 배포 검증**은 지금 AWS에서 하지 않기로 결정했다(2026-11-29). 배포 스크립트가 AWS 전용이므로 새 인프라에서 다시 만든다.

운영 측정은 사전에 승인받은 강도와 시간 범위에서 진행한다. 보호 기준은 노드별 CPU 85% 이상, Hikari 대기 발생, 풀 획득 실패, Spring 재시작, 공개 API 5xx 또는 필수 지표 누락이다. 고정 RPS는 첫 5초 시간 초과·5xx에도 중단한다. 5 RPS에서 보호 신호를 관측기에 각각 모의 주입해 k6의 신규 발사가 끝나는지 먼저 확인한다.

## 보호 시험

| 주입 신호 | 18종 사전 확인 | 측정 요청 시작 | 신규 발사 종료 확인 |
| --- | ---: | ---: | --- |
| Spring CPU 85% | 18/18 | 11 | 마지막 시작이 종료 신호보다 41ms 앞섬 |
| Hikari 대기 1개 | 18/18 | 25 | 마지막 시작이 종료 신호보다 200ms 앞섬 |

신호는 실제 운영 지표를 덮어쓰지 않고 발생기의 판정 입력에만 주입했다. 두 회차 모두 k6가 종료 코드 105로 끝났다. 보호 시험은 정식 300초 결과에서 제외한다.

## 198화·18종 고정률 회차

5 RPS 기준을 세 회차로 채우고 기존 10·20 RPS 사이를 확인하기 위해 15 RPS를 보충했다.

| 회차 | 예정 / 시작 / 미발사 / k6 누락 | 성공 / 실패 / 종료 미관측 | 성공 RPS / p95 | 판정과 증거 |
| --- | ---: | ---: | ---: | --- |
| 5 RPS 1차 | 1,500 / 1,501 / 0 / 0 | 1,501 / 0 / 0 | 5.003 / 387ms | 300.001초에 추가로 한 건이 시작돼 정확한 300초 기준에서 제외. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed5-1/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed5-1/grafana-17.jpg) |
| 5 RPS 2차 | 1,500 / 1,500 / 0 / 0 | 1,500 / 0 / 0 | 5 / 379.1ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed5-2/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed5-2/grafana-17.jpg) |
| 5 RPS 3차 | 1,500 / 1,500 / 0 / 0 | 1,500 / 0 / 0 | 5 / 389.15ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed5-3/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed5-3/grafana-17.jpg) |
| 5 RPS 4차 | 1,500 / 1,500 / 0 / 0 | 1,500 / 0 / 0 | 5 / 375.25ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed5-4/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed5-4/grafana-17.jpg) |
| 10 RPS 1차 | 3,000 / 3,000 / 0 / 0 | 3,000 / 0 / 0 | 10 / 428.3ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed10-1/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed10-1/grafana-17.jpg) |
| 10 RPS 2차 | 3,000 / 3,000 / 0 / 0 | 3,000 / 0 / 0 | 10 / 461.1ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed10-2/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed10-2/grafana-17.jpg) |
| 10 RPS 3차 | 3,000 / 3,000 / 0 / 0 | 3,000 / 0 / 0 | 10 / 505.1ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed10-3/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed10-3/grafana-17.jpg) |
| 15 RPS 1차 | 4,500 / 3,776 / 724 / 0 | 3,770 / 5 / 1 | 14.98 / 567.2ms | `family_tree` 5초 시간 초과 (251.667초). [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed15-1/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed15-1/grafana-17.jpg) |
| 15 RPS 2차 | 4,500 / 4,500 / 0 / 0 | 4,500 / 0 / 0 | 15 / 531.1ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed15-2/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed15-2/grafana-17.jpg) |
| 15 RPS 3차 | 4,500 / 4,500 / 0 / 0 | 4,500 / 0 / 0 | 15 / 518.2ms | 300초·예정량 완주, 무오류. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed15-3/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed15-3/grafana-17.jpg) |
| 20 RPS 1차 | 6,000 / 605 / 5,395 / 0 | 595 / 6 / 4 | 19.699 / 738.4ms | 중단 또는 관측 불완전. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed20-1/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed20-1/grafana-17.jpg) |
| 20 RPS 2차 | 6,000 / 3,801 / 2,199 / 0 | 3,789 / 7 / 5 | 19.941 / 633ms | 중단 또는 관측 불완전. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed20-2/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed20-2/grafana-17.jpg) |
| 20 RPS 3차 | 6,000 / 2,605 / 3,395 / 0 | 2,595 / 4 / 6 | 19.928 / 576.5ms | 중단 또는 관측 불완전. [숫자 기록](results/2026-11-28-aws-migration-baseline/ga198-fixed20-3/aggregate.json) · [Grafana 캡처](results/2026-11-28-aws-migration-baseline/ga198-fixed20-3/grafana-17.jpg) |

- 20 RPS 1차는 가계도에서 요청 시작 25.201초, 5초 제한 관측 30.202초였다. 중지 이후 도착한 전송 실패와 응답 미관측은 숫자 파일에 구분했다.
- 20 RPS 2차는 관계 후보에서 요청 시작 184.951초, 5초 제한 관측 189.964초였다. 중지 이후 도착한 전송 실패와 응답 미관측은 숫자 파일에 구분했다.
- 20 RPS 3차는 관계 후보에서 요청 시작 125.151초, 5초 제한 관측 130.166초였다. 중지 이후 도착한 전송 실패와 응답 미관측은 숫자 파일에 구분했다.

미발사는 예정량 중 시작되지 않은 수다. k6 누락은 k6가 발사 시각에 유휴 VU를 확보하지 못한 횟수다. 중단 전에 시작한 요청 중 응답을 받지 못한 수는 종료 미관측으로 분리했다.

### 보충 회차의 실행기 해시

각 회차의 SHA-256은 `aggregate.json`의 `experiment.sha256`과 `experiment.guardSha256`에 있다. 비교 대상인 이전 유효 고정률 7회차는 5 RPS 2차, 10 RPS 1~3차, 20 RPS 1~3차다. 198화 fixture와 경로 정의, k6 바이너리 버전은 모두 같다. 5 RPS에는 기존 실행기 전체를 사용했다. 감독기는 보충 5회차 모두 이전 고정률과 같은 `c8c29d31`의 파일을 썼고 이번부터 해시를 별도로 기록했다.

| 회차 | 이전 7회차와의 해시 비교 |
| --- | --- |
| 5 RPS 3차 | 기록된 `baseline.py`, `aws-spring.js`, `routes.mjs`, fixture가 모두 일치한다. |
| 5 RPS 4차 | 기록된 `baseline.py`, `aws-spring.js`, `routes.mjs`, fixture가 모두 일치한다. |
| 15 RPS 1차 | k6의 허용값에 15를 추가했다. Python은 같은 허용값 추가와 `18025883`의 기존 단건 모드 변경으로 해시가 다르다. |
| 15 RPS 2차 | 15 RPS 1차와 같은 파일을 사용했다. 고정률 스케줄과 요청당 제한, 감독기 중단 조건을 유지했다. |
| 15 RPS 3차 | 15 RPS 1차와 같은 파일을 사용했다. 고정률 스케줄과 요청당 제한, 감독기 중단 조건을 유지했다. |

## 이미 종료한 회차의 모니터링 보존

기존 15회차의 시작·종료 시각을 실행 기록과 대조해 Prometheus·CloudWatch의 수치를 각 회차 폴더의 `observability.json`으로 저장했다. 같은 폴더의 Grafana 화면은 해당 구간의 API 패널을 담는다. 이전 구간에 존재하지 않았던 두 번째 대상의 시계열이나 관측되지 않은 지표는 빈 배열·객체로 남겼다. 통계 주기는 Prometheus 15초, RDS·ALB 1분, EC2 5분이다. CloudWatch의 경계 분은 회차 바깥 일부를 함께 포함할 수 있다. 실행 직후 발행되지 않은 CloudWatch 표본은 같은 시간 범위로 재조회해 추가했다. [기존 회차별 자료](results/2026-11-28-spring-rolling)

기존 15회차와 이전 전 기준 및 보충 25회차에는 각각 `grafana-17-values.json`도 보존했다. 캡처와 같은 시작·종료 시각에 API 패널 17의 Prometheus 쿼리를 조회했다. 전체 Spring의 경로별 요청 수, 평균·p95, 4xx·5xx 비율이 들어 있으며 운영 요청과 사전 확인도 시간 범위에 들어오면 포함된다. 두 짧은 보호 시험은 이 조회에서 경로 표본이 없어 빈 객체로 보존했다. 보호 시험의 실제 발사와 종료 신호는 각 `aggregate.json`에 있다. [이전 전 기준 및 보충 25회차의 파일](results/2026-11-28-aws-migration-baseline)

### 저장소 밖 원자료 보존

저장소에는 공유용 집계와 Grafana 증거를 보관한다. 요청 원본 40회차, 서버 시계열과 입력 파일은 접근이 제한된 저장소 밖 보존 폴더에 있다.

| 자료 | 보존 폴더 | 파일별 대조표 |
| --- | --- | --- |
| 요청 원본과 입력 | `raw/`, `raw/earlier-15/` | `raw-checksums.json`, `additional-raw-checksums.json`, `earlier-15-checksums.json` |
| Prometheus 원자료 | `prometheus/`, `prometheus-followup/` | `prometheus-checksums.json`, 후속 폴더의 `checksums.json` |
| CloudWatch RDS 크레딧·Redis 호스트 원자료 | `cloudwatch/`, `cloudwatch-followup/` | `cloudwatch-checksums.json`, 후속 폴더의 `checksums.json` |
| 임시 폴더·도구·인증 파일 | `mac-tmp/`, `mac-tmp-late/` | `mac-tmp/`의 `checksums.json`, `followup-checksums.json`, `server-tools-checksums.json`과 `mac-tmp-late/checksums.json` |

별도 입력 파일을 찾지 못한 회차는 해당 요청 원본 대조표에 표시했다. 후속 지표 폴더의 README에 2026-11-29 02:18:14.785부터 12:11:41.365까지의 KST 경계와 신규 5회차 시각이 있다. 보존 도구 목록은 `mac-tmp/followup-index/TOOLS.md`에 있다.

## 고정률 비교에 사용할 값

198화·18종에서 **5분간 무오류로 3회 확인한 최고 단계는 10 RPS**다. 10 RPS 3회 모두 각각 3,000건이 성공했다. 회차별 p95는 428.3ms, 461.1ms, 505.1ms, 중앙값은 461.1ms다. Spring CPU 최대는 S1 39.0%, S2 41.0%였으며 Hikari 대기 최대는 0개였다.

5 RPS도 정확한 300초 기준으로 3회 모두 각각 1,500건이 성공했다. 회차별 p95는 379.1ms, 389.15ms, 375.25ms, 중앙값은 379.1ms다. Spring CPU 최대는 S1 31.2%, S2 30.9%였으며 Hikari 대기 최대는 0개였다.

15 RPS는 세 회차 중 2회가 정확한 300초·예정량 기준을 통과했다. 첫 회차는 가계도 요청이 측정 시작 246.667초에 시작해 251.667초에 5초 제한으로 종료됐다. 종료까지 실패 5건(시간 초과 1건, 중단 뒤 전송 실패 4건)과 미관측 1건을 기록했다. 이전 후 5·10 RPS는 반복 지연 비교에 쓰고, 15 RPS는 첫 실패와 300초 완주 여부를 함께 비교한다.

20 RPS는 세 회차 모두 5초 시간 초과로 중단했다. 계획의 상승 중지 조건에 따라 30 RPS는 실행 대상에서 빠졌다.

## 기존 VU 측정에서 이어 쓰는 회차

| 회차 | 실제 유지 | 성공 RPS | 성공 / 실패 / 종료 미관측 | 첫 5초 시간 초과 |
| --- | ---: | ---: | ---: | --- |
| 20 VU · 18종 1차 | 600초 | 17.407 | 10,444 / 1 / 0 | 관계 후보 · 20 VU. [숫자 기록](results/2026-11-28-spring-rolling/c198-18-20-1-retry1/aggregate.json) |
| 50 VU · 16종 1차 | 83.512초 | 28.99 | 2,421 / 47 / 18 | 인물 상세 · 42 VU. [숫자 기록](results/2026-11-28-spring-rolling/c198-16-50-1/aggregate.json) |

기존 회차의 성공 RPS와 건수는 유지 구간 기준이다. 50 VU의 첫 시간 초과는 증가 구간에서 요청을 시작했을 때의 동시성이다.

18종 20 VU는 기존 1차와 새 두 회차에서 각각 600초를 채웠다. 총 31,378건 중 31,376건이 성공했다. 성공 처리량은 회차별 17.407·17.392·17.495 RPS, 성공 응답 p95는 602.7·606.6·569.0ms였다. 첫 회차는 관계 후보, 두 번째는 가계도에서 5초 시간 초과 1건씩을 기록했다. 세 번째는 10,497건 모두 성공했다.

16종 20 VU는 유효한 세 회차에서 총 32,510건 모두 성공했다. 성공 처리량은 18.007~18.090 RPS, 회차별 성공 p95의 중앙값은 431.35ms였다. 세 번째 시도는 10,849건 모두 성공했지만 증가가 끝나는 정확히 120,000ms에 시작한 요청 1건이 19 VU로 기록됐다. 이 결과는 경계 구간 표본으로 별도 보존했고, 정식 세 번째 기준에는 600초 유지 조건을 통과한 보충 회차를 사용했다. [경계 구간 수치](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-3/window-audit.json)

16종 50 VU의 세 회차에서 각각 42·44·43 VU로 시작한 인물 상세 요청이 처음 5초를 초과했다. 후속 2차는 50 VU 유지 구간 3.480초에서 S2의 Hikari 대기 7개, 3차는 증가 구간 최대 47 VU에서 S2 대기 9개를 관측해 자동 중단했다. 종료 신호의 CPU 표본은 각각 S2 96.7%·96.0%였다. 두 회차 모두 k6 종료 코드 105를 확인했다. 표의 성공 RPS는 실제 부분 구간 기준이다.

## VU와 단건 재현 기준

| 회차 | 실제 최대 VU / 성공 RPS | 정식 구간 | 성공 / 실패 / 종료 미관측 | 성공 p95 | CPU 최대 / Hikari 대기 최대 | 첫 5초 시간 초과·5xx와 중단 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 20 VU · 18종 [ga198-vu20-all-2](results/2026-11-28-aws-migration-baseline/ga198-vu20-all-2/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-all-2/grafana-17.jpg) | 20 / 17.392 | 600초 | 10,435 / 1 / 0 | 606.6ms | 74.5% / 0 | `family_tree` 5초 제한 · 20 VU |
| 20 VU · 18종 [ga198-vu20-all-3](results/2026-11-28-aws-migration-baseline/ga198-vu20-all-3/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-all-3/grafana-17.jpg) | 20 / 17.495 | 600초 | 10,497 / 0 / 0 | 569ms | 62.8% / 0 | 완료 |
| 20 VU · 16종 [ga198-vu20-16-1](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-1/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-1/grafana-17.jpg) | 20 / 18.007 | 600초 | 10,804 / 0 / 0 | 445ms | 82.8% / 0 | 완료 |
| 20 VU · 16종 [ga198-vu20-16-2](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-2/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-2/grafana-17.jpg) | 20 / 18.087 | 600초 | 10,852 / 0 / 0 | 426ms | 61.1% / 0 | 완료 |
| 20 VU · 16종 [ga198-vu20-16-3](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-3/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-3/grafana-17.jpg) | 20 / 18.077 | 600.156초 | 10,849 / 0 / 0 | 438ms | 62.4% / 0 | `incomplete_20vu_window` |
| 20 VU · 16종 [ga198-vu20-16-4](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-4/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu20-16-4/grafana-17.jpg) | 20 / 18.09 | 600초 | 10,854 / 0 / 0 | 431.4ms | 56.7% / 0 | 완료 |
| 50 VU · 16종 [ga198-vu50-16-2](results/2026-11-28-aws-migration-baseline/ga198-vu50-16-2/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu50-16-2/grafana-17.jpg) | 50 / 27.586 | 3.48초 | 96 / 0 / 12 | 1,584ms | 96.7% / 7 | `character` 5초 제한 · 44 VU · `S2: Hikari pending connections` |
| 50 VU · 16종 [ga198-vu50-16-3](results/2026-11-28-aws-migration-baseline/ga198-vu50-16-3/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-vu50-16-3/grafana-17.jpg) | 47 / 20.174 | 0초 | 0 / 0 / 0 | — | 96% / 9 | `character` 5초 제한 · 43 VU · `S2: Hikari pending connections` |
| 1 VU · 9화 [ga9-idle-1](results/2026-11-28-aws-migration-baseline/ga9-idle-1/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga9-idle-1/grafana-17.jpg) | 1 / 0.957 | 564.403초 | 540 / 0 / 0 | 137ms | 8.8% / 0 | 완료 |
| 1 VU · 198화 [ga198-idle-1](results/2026-11-28-aws-migration-baseline/ga198-idle-1/aggregate.json) · [Grafana](results/2026-11-28-aws-migration-baseline/ga198-idle-1/grafana-17.jpg) | 1 / 0.81 | 666.93초 | 540 / 0 / 0 | 1,267.7ms | 12.7% / 0 | 완료 |

정식 유지 구간에 진입하지 못한 회차의 RPS는 증가 구간의 성공 RPS다. 성공·실패·미관측 건수와 p95는 정식 구간 기준이며, 증가 구간 값은 각 JSON에 있다. CPU와 Hikari 대기는 해당 회차의 양쪽 Spring에서 수집한 표본의 최대다.

### 단건 조회의 중앙값과 최댓값

| 경로 | 9화 성공 / 시도 · p50 / 최대(ms) | 198화 성공 / 시도 · p50 / 최대(ms) |
| --- | ---: | ---: |
| `batches` | 30 / 30 · 24.5 / 57 | 30 / 30 · 61 / 226 |
| `character` | 30 / 30 · 75 / 261 | 30 / 30 · 716.5 / 1,265 |
| `characters` | 30 / 30 · 11 / 26 | 30 / 30 · 10 / 24 |
| `episodes` | 30 / 30 · 19 / 60 | 30 / 30 · 41 / 124 |
| `family_tree` | 30 / 30 · 55 / 95 | 30 / 30 · 1,407 / 1,983 |
| `job` | 30 / 30 · 37 / 154 | 30 / 30 · 19 / 58 |
| `job_progress` | 30 / 30 · 12 / 27 | 30 / 30 · 13 / 33 |
| `member` | 30 / 30 · 7 / 65 | 30 / 30 · 7 / 8 |
| `payment_access` | 30 / 30 · 5 / 13 | 30 / 30 · 6 / 22 |
| `relationship_candidates` | 30 / 30 · 58 / 133 | 30 / 30 · 1,111 / 1,507 |
| `setting_book` | 30 / 30 · 71 / 99 | 30 / 30 · 250 / 442 |
| `setting_candidates` | 30 / 30 · 142 / 245 | 30 / 30 · 160 / 327 |
| `token_usage` | 30 / 30 · 10 / 13 | 30 / 30 · 10 / 12 |
| `work` | 30 / 30 · 9 / 24 | 30 / 30 · 9 / 63 |
| `works` | 30 / 30 · 10 / 12 | 30 / 30 · 10 / 46 |
| `world_candidates` | 30 / 30 · 78.5 / 106 | 30 / 30 · 118.5 / 195 |
| `world_progress` | 30 / 30 · 9 / 15 | 30 / 30 · 10 / 49 |
| `world_setting` | 30 / 30 · 59 / 140 | 30 / 30 · 57 / 102 |

## 순차 배포 시험 실행 조건 확인

2026-11-29에 지금 AWS에서는 순차 배포 시험을 하지 않기로 결정했다. 기존 배포 스크립트는 AWS 전용이므로 새 인프라에서 다시 만든다. (가)는 기준 측정과 자료 보존을 마친 상태로 종료했다.

11월 29일 02:22 KST에 서울 ALB가 활성 상태이고 등록된 Spring 두 대가 모두 healthy임을 확인했다. 이전 전 부하 발생기의 k6 프로세스는 0개였다. `api.catchhole.com`은 기존 Spring 1의 공인 주소를 계속 사용한다. 이 상태에서 Spring 1을 재시작하면 해당 주소를 이용하는 사용자 요청이 끊길 수 있다.

순차 배포 코드는 [PR #447](https://github.com/catchhole-soma/catchhole-backend-java/pull/447)에 있다. 당시 `main`에서 마지막으로 배포한 앱은 `682233b`였고, 저장소 Actions에 대상 그룹과 두 번째 Spring을 지정하는 두 변수가 등록되지 않은 상태였다. 기존 198화·16종 20 VU의 Spring 한 대 시험에서는 시간 초과 6건이 있었다. [한 대의 기존 측정](2026-11-28-rolling-api.md)

`deploy/test_rolling_api.py`의 5개 검사는 통과했다.

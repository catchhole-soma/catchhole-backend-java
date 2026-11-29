# ADR-0006. EC2의 Spring 두 대와 공유 Redis로 순차 배포를 검증한다

| 항목 | 내용 |
| --- | --- |
| 상태 | 운영용 ALB·공유 Redis·두 Spring 적용. 검증 도메인에서 두 노드의 업무 요청 처리 확인. 운영 API 도메인 전환과 실제 버전 업데이트·롤백 검증은 대기 중 |
| 작성일 | 2026-11-28 |
| 추적 | [#446 실험·구현](https://github.com/catchhole-soma/catchhole-backend-java/issues/446) · [#280 배포 중 요청 유지](https://github.com/catchhole-soma/catchhole-backend-java/issues/280) · [#336 다중화 검토](https://github.com/catchhole-soma/catchhole-backend-java/issues/336) |
| 실행 계획 | [AWS 부하 인원 산정·50·100 VU와 Spring 순차 배포 계획](../superpowers/plans/2026-11-28-spring-rolling-aws.md) |
| 실측 | AWS A 9화·단일 계정 20 VU 보조 측정 3/3회 완료. 현재 구성의 작가 50명·100명은 각각 0/3회다. 9화·20 VU 읽기 34,423건 성공, 회차별 p95 중앙값 141ms. 198화·18종은 증가 중 관계 조회 2건이 타임아웃됐다. 198화·16종 20 VU 3회 중 2회 완주, 50 VU는 증가 중 5초 타임아웃 19건과 기타 전송 오류 5건으로 중단했다. B·C의 부하 판정은 아래 두 노드 측정 결과를 따르고, C의 배포 중 연속성은 후속 판정한다. [회차별 근거](../load-tests/2026-11-28-rolling-api.md) |

검증할 때 생성한 서울 ALB를 운영 전환에도 그대로 사용한다. 이렇게 해야 인증서, 리스너 규칙, 보안 그룹, 대상 그룹이 검증 당시와 동일하다. 검증 호스트와 운영 호스트는 같은 인증서에 포함하고, 기존 사용자 요청은 두 Spring 노드 검증 후 전환한다. 11월 28일 HTTPS까지 확인했고 당시 등록된 Spring 대상은 0대였다. [ALB 확인 결과](../load-tests/2026-11-28-rolling-api.md#운영-alb-생성과-검증)

## Redis 관리 경로

Redis EC2도 Spring과 같이 SSM Agent가 AWS에 HTTPS 연결을 열어 관리한다. 기존 인스턴스에 일반 공인 IPv4 한 개를 연결해 관리 경로를 확보했다. 애플리케이션은 사설 주소로 Redis에 접속하고, Redis 보안 그룹의 6379는 두 Spring 보안 그룹에만 열었다. Redis에는 전용 SSM 역할을 적용하고 앱 Parameter Store 조회 권한을 제한했다. 별도 인터페이스 엔드포인트의 고정 비용을 피하면서 기존 관리 절차를 쓸 수 있다. IPv4의 공개 단가는 시간당 US$0.005로 730시간에 US$3.65다. [AWS SSM 연결 조건](https://docs.aws.amazon.com/systems-manager/latest/userguide/setup-create-vpc.html) · [AWS IPv4 요금](https://aws.amazon.com/vpc/pricing/)

11월 28일 새 Redis에서 SSM 명령 실행과 값·만료·삭제 복제를 확인했다. 기존 Spring 한 대만 검증 ALB에서 요청을 받고 두 번째 Spring은 같은 이미지로 기동해 내부 상태와 지표를 제공한다. 최초 Redis 전환, 두 노드의 실제 요청 분배, 순차 배포 중 요청 연속성을 각각 관측한다. [실행 기록](../load-tests/2026-11-28-rolling-api.md#2109-kst--redis-관리-연결과-두-번째-spring-기동)

기존 운영 진입점과 테스트 트래픽의 비교 조건을 유지하기 위해 같은 이미지로 임시 Spring을 예열했다. 승인된 두 EC2 사이의 배포를 시험하기 전에 먼저 Redis 쓰기 서버를 한 곳으로 전환했다. 전환·재기동 구간에서 공개 작품 읽기 1,220건과 쓰기 61건 및 즉시 재조회 61건이 성공했고 테스트 작품의 소개를 복구했다. [최초 이전 관측](../load-tests/2026-11-28-rolling-api.md#운영-redis-전환과-spring-요청-연속성)

## 결정 배경

한 EC2에서 Caddy·Spring·Redis를 실행하고 Worker는 Spring 사설 포트를 직접 호출한다. 배포가 한 개의 컨테이너를 교체하던 중 Worker의 LLM 정산 호출이 실패했다. 당시 애플리케이션 종료 시작과 새 포트 기동 로그 사이가 45.6초였고 사용자가 겪은 중단 시간과 정산의 최종 DB 상태는 미측정이다. 첫 실험은 배포 전부터 인증된 공개 Spring API의 읽기·쓰기를 관찰한다. Worker는 한 대를 유지하며 내부 연동은 별도 호환 점검으로 둔다. [배포 기록](https://github.com/catchhole-soma/catchhole-backend-java/issues/280) · [현재 워크플로](../../.github/workflows/deploy-api-ec2.yml)

단일 EC2 안에서 두 컨테이너를 교체하는 방법은 저렴하지만 호스트 한 대의 종료를 검증하기 어렵다. Fargate는 교체와 복구를 서비스가 관리하지만 컴퓨팅 환경과 배포 방식을 함께 바꾸게 된다. 이번 실험은 **같은 사양의 EC2 두 대**에 기존 Spring 이미지를 한 개씩 배치한다. 기존 방식과 비교하기 쉽고 이후 Oracle에서도 같은 소스를 사용할 수 있다. CPU 아키텍처가 바뀌면 해당 아키텍처로 빌드한 이미지 digest를 기록한다. Fargate와 관리형 캐시는 장기 운영 대안으로 남긴다. [ADR-0001](0001-api-multi-instance-ecs-fargate.md) · [ADR-0002](0002-shared-redis.md)

운영에서 기존 작품 목록·상세는 공개 GET의 7.20%였다. 분석·검토·설정집·관계 탐색까지 포함한 18개 경로가 82.81%를 차지하므로, 먼저 이 조합으로 한 대가 배포 중 부하를 감당할 수 있는지 측정한다. 배포 판정에는 응답과 커밋을 추적할 수 있는 고정 주기 읽기·쓰기를 추가한다. [운영 근거와 경로별 검증 조건](../load-tests/2026-11-28-grafana-api-mix.md)

앞으로 동시 작가 **50명과 100명**을 수용하는 것을 목표로 삼는다. 현재 앱·인프라에서 전용 계정과 작품을 작가별로 나눠 두 규모의 화면 응답시간·성공 처리량·오류, Spring·DB·Redis 지표를 먼저 기록한다. 이 기준값은 인프라와 내부 로직 개선에 공통으로 쓴다. 인프라 효과는 같은 앱으로, 내부 로직 효과는 같은 인프라로 전후를 대조한다. 배포 성공은 한 대가 빠진 구간의 사용자 요청과 쓰기 결과로 판정한다. [측정 조건과 비교 방법](../superpowers/plans/2026-11-28-spring-rolling-aws.md#미래-동시-작가-50명100명의-변경-전-기준값)

장편 기준선에는 삼국지연의 완결 198화를 쓴다. 9화 작품에서 통과한 50 VU는 그 작품의 단일 계정 반복 조회 결과다. 198화와 검토 데이터 9,445개를 준비한 뒤 18종을 실행했을 때, 20 VU로 증가하는 도중 관계 후보 목록과 가계도 탐색이 실제 16 VU에서 각각 5.001초에 타임아웃됐다. 두 경로의 실패를 따로 보존하고 16종은 같은 입력과 상대 호출 비율로 20·50·100 VU에서 계속 측정한다. [원고 규모·중단 결과·Grafana 근거](../load-tests/2026-11-28-rolling-api.md#성장-기준선에-사용할-삼국지연의-198화)

### 두 노드 측정 이후의 판단

198화 단일 계정의 18종 혼합에서 두 Spring은 20 VU를 10분 유지했고 관계 후보 1건이 5초를 초과했다. 같은 구성에서 관계 후보·가계도를 뺀 16종은 50 VU에 도달했다. 50 VU 유지 구간에 47건의 실패가 발생하고 회원 조회와 작품 목록까지 시간 초과가 관측돼 합성 요청을 중지했다. 이 조합의 100 VU는 다음 단계로 올리지 않았다. ALB의 대상 상태와 Spring 재시작 횟수는 정상이었으며 부하 종료 뒤 두 DB 풀의 대기가 0으로 돌아왔다. [회차별 RPS·오류·분산 근거](../load-tests/2026-11-28-rolling-api.md)

두 대 구성에서 50 VU에 최초로 도달했다는 사실만으로 한 대를 배포할 때의 수용량을 정할 수 없다. 부하 회차는 같은 버전의 평시 성능으로 보존하고, 실제 업데이트·롤백 동안의 성공 여부는 전용 작품에 보내는 읽기·쓰기의 연속 관측으로 판단한다.

## 요청 경로와 상태

- 공개 HTTPS ALB 하나에 서로 다른 가용 영역의 API A·B를 연결한다. Worker가 쓰는 안정된 주소도 이 ALB로 향한다. 내부 경로와 허용된 Worker 고정 출구 IP가 모두 맞으면 전달하고, 같은 내부 경로의 나머지 요청에는 ALB가 403을 반환한다. 일반 공개 라우팅은 그 뒤에 평가한다. `/api/internal`과 하위 경로 모두 적용한다. Worker의 실제 출구를 ALB 로그로 확인하고 Spring 내부 키와 기존 작업·lease 검사를 유지한다. [ALB 리스너 조건](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/rule-condition-types.html)
- ALB 전용 대상 포트, 모니터링 전용 8081을 분리한다. 공개 경로에서는 기존 Caddy가 처리한 관리 경로 차단과 외부 trace 헤더 제거를 유지하고 허용된 Worker 경로의 trace context는 전달한다. 프록시를 추가하는 경우 두 경로가 공유할 수 있는 발신 IP 제한·인증 IP 집계를 각각 확인한다. [Caddy 설정](../../deploy/Caddyfile) · [기존 관측 설계](0003-central-logs-and-metrics.md)
- 제안하는 실험용 Redis는 별도 사설 EC2 한 대에 기존 Redis 버전·메모리 정책을 유지한다. 양쪽 Spring이 같은 Redis·인증 시크릿·기존 RDS를 사용하고 세션 고정을 사용하지 않는다. 인증 코드, 일회용 가입 토큰, **일·월 발송 한도**, 검색 색인 지연 알림 기록과 각 TTL을 이전한다. 전환 전에 복제 지연과 표본 TTL을 확인하고 마지막 쓰기와 승격을 조율한다. 새 저장소에서 쓰기가 시작되면 과거 복사본으로 단순 복귀하지 않는다. 공유 Redis와 Single-AZ DB의 장애는 별도 장애 범위다. [Redis Compose](../../deploy/compose.api.prod.yml) · [검색 알림 저장소](../../src/main/java/org/monitoring/catchholebackend/domain/retrieval/repository/RetrievalIndexLagAlertStateStore.java)
- 트래픽용 readiness는 API 포트에서 Spring이 요청을 받을 준비가 됐는지 확인한다. 기존 종합 health는 DB·Redis를 포함해 별도로 모니터링한다. 두 서버의 지표를 각각 수집하고 같은 DB 상태를 보여주는 지표의 중복 합산을 막는다. Hikari 최대값 10을 유지하면 API 두 대의 합은 20이다. 한 대가 부하를 모두 받는 구간의 풀 대기와 RDS 연결 수도 기록한다. [운영 설정](../../src/main/resources/application-prod.yml) · [RDS 연결 예산](../../deploy/RDS_BACKUP_MONITORING.md)
- DB 잠금으로 동시 실행을 처리하는 작업은 동일 레코드의 부수효과를 대조한다. 검색 색인 지연 알림처럼 조회·전송·기록 사이 경쟁이 있는 작업은 첫 실험에서 한 노드만 담당하게 하고, 그 노드가 빠진 동안의 지연과 재개도 측정한다. [알림 스케줄러](../../src/main/java/org/monitoring/catchholebackend/domain/retrieval/processor/RetrievalIndexLagAlertScheduler.java)

## 배포와 복구

1. 최초 전환은 임시 HTTPS 주소에서 공개·Worker 경로를 먼저 검증한다. DNS 전환 중 기존 진입점도 같은 Redis·RDS를 사용하게 하고 Worker 기준 주소와 DNS 캐시 시간을 기록한다.
2. 평시 두 대상이 정상이고 한 대로도 배포 중 부하를 처리할 수 있는지 확인한다. 배포는 직렬화하고 두 노드의 직전 이미지 digest·설정을 보존한다. Flyway 변경은 구·신 버전이 겹치는 동안 양쪽에서 읽고 쓸 수 있어야 한다.
3. B가 서비스하는 동안 A의 신규 요청을 끊고 진행 중 요청이 끝나도록 기다린다. A에 새 이미지를 띄워 **A 자체**의 readiness·대표 요청을 확인한 뒤 재등록하고 ALB에서 healthy가 될 때까지 기다린다. B를 교체하기 직전 A 상태를 재확인한다. 같은 순서로 B를 교체한 뒤 각 노드의 버전을 확인한다. [대상 등록 해제](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/edit-target-group-attributes.html) · [대상 상태](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/target-group-health-checks.html)
4. 어느 단계든 실패하면 다음 대상 교체를 중단한다. 마지막 정상 노드로 계속 서비스하고 격리된 노드를 이전 digest·호환 설정으로 복구한다. 이미 한 대가 새 버전이면 남은 정상 대상을 먼저 확보한 뒤 역순으로 되돌린다. 요청을 받는 두 대를 동시에 중지하지 않는다.
5. Worker 내부 경로를 전환할 때는 후속 호환 점검으로 오래 걸리는 완료 호출을 확인한다. ALB idle timeout, Worker read timeout, 대상 등록 해제 대기, Spring graceful shutdown, 컨테이너 종료 유예를 함께 기록한다. 타임아웃이 발생하면 최종 Job·원장 상태를 대조하고 재시도 첫 실패도 집계한다.

## 채택 조건과 비용

**공개 Spring 읽기·쓰기의 배포 기인 첫 시도 실패 0건**, 성공 응답한 쓰기 누락 0건, 진행 중 요청 완료와 실패 버전 복구를 실측한다. Worker 작업·정산은 이번 무중단 합격 조건에서 제외한다. 결과를 판정할 표본과 관측 구간은 [실험 기록](../load-tests/2026-11-28-rolling-api.md)에 둔다. 계획된 교체와 예고 없는 단일 API 장애의 손실·복구 시간은 별도 결과로 남긴다.

AWS는 검증 시간만큼의 추가 비용과 한 달 상시 비용을 구분한다. API·Redis EC2, EBS, ALB 시간·LCU, 공인 IPv4, 실제 사용하는 NAT·전송, RDS·S3·모니터링까지 포함한다. #446은 AWS에서 1~4단계를 비교하고 실측 결과를 남기는 범위다. 향후 공급자 이전은 별도 결정으로 둔다.

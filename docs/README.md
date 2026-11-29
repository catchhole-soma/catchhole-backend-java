# CatchHole Backend Docs

백엔드 도메인 설계, ERD, API 흐름, 작업 워크플로우를 정리하는 문서 디렉터리입니다.

전역 개발 규칙과 컨벤션은 `AGENTS.md`를 기준으로 관리하고, 특정 도메인의 설계 의도와 구현 흐름은 이 디렉터리에 둡니다.

## 문서 목록

| 문서 | 내용 |
| --- | --- |
| [Setting Tools v1](setting-tools-v1.md) | GH236 현재 설정·확정 이력·직접 원문 근거의 제한된 조회 도구, 인증·상한·Java/Python 계약 |
| [ERD](erd.md) | 현재 Flyway schema와 JPA Entity 기준 테이블, 관계, 주요 제약 |
| [Database Migration](database-migration.md) | Flyway schema 관리 규칙, V1·V2 검증 및 최초 운영 전환 절차 |
| [AI Token Usage](ai-token-usage.md) | AI 요청별 토큰 예약·정산, 사용자 한도와 운영 지급 정책 |
| [Infrastructure Flow](infrastructure-flow.md) | 현재 운영 구조, 스케일링 전략, 미결정 인프라 선택지와 단계별 전환 계획 |
| [ADR-0001 API 다중화](adr/0001-api-multi-instance-ecs-fargate.md) | #336 제안: 서버 장애 대응을 위한 ECS Fargate 다중 task·ALB 비교, #280과의 관계, 전환·검증 기준 |
| [ADR-0002 공용 Redis](adr/0002-shared-redis.md) | #336 제안: 다중화 시 인증 데이터를 공유할 Redis 위치와 장애 영향 범위 |
| [ADR-0003 중앙 로그·지표 수집](adr/0003-central-logs-and-metrics.md) | #336 제안: Loki·Alloy와 CloudWatch Logs 병행, 고정 수집 대상 해소 |
| [ADR-0004 검수 현재 설정 읽기와 설정 잠금](adr/0004-validation-live-settings-lock.md) | #381 승인: 접수 때 확정 설정 복사 폐지, 접수부터 검토 종료까지의 확정 설정 잠금, 지문·출처 manifest, 계약 변경과 배포 순서 |
| [ADR-0006 Spring 두 대의 순차 배포](adr/0006-ec2-rolling-api.md) | #446 EC2 두 대와 공유 Redis, 무중단 배포·복구 검증과 [실측 기록](load-tests/2026-11-28-rolling-api.md) |
| [2026-09-10 운영 현황](operations-status-2026-09-10.md) | #171 AWS·컨테이너 확인 결과, DB 연결 한도·백업·비용, 재확인 방법과 미확인 항목 |
| [RDS 백업·삭제 보호](rds-backup-policy.md) | #172 RPO 15분·RTO 2시간 목표·보존 7일의 근거, 설정 재확인, 삭제 절차, T4·T5 확인 경로·권한 |
| [RDS 자원·백업 알림](../deploy/RDS_BACKUP_MONITORING.md) | #174 연결 예산 29개와 DB 한도, 자원·백업 원천/임계값·수집 신뢰성, Discord 대응·운영 검증 상태 |
| [Load Tests](load-tests/README.md) | 운영 조회·실제 TXT 분석 10·50·100건 계획과 결과, 실행기 사용법, 측정·중단 기준 |
| [Global](global.md) | 공통 응답, 예외 처리, 보안, 설정, 스토리지 기반 구조 |
| [Auth](auth.md) | 회원가입, 로그인, JWT/refresh token, 세션 API 흐름 |
| [Signup Workflow](signup-workflow.md) | 휴대폰 인증부터 회원 저장·가입 토큰 소비·자동 로그인까지의 코드 실행 순서 |
| [Work](work.md) | 작품 모델, 소유권 정책, 작품 CRUD API 흐름 |
| [Manuscript Processing & Work Purge](manuscript-processing-and-work-purge.md) | 외부 AI 처리 안내, 작품 영구 삭제·재시도·보존 정책 |
| [Episode](episode.md) | 회차 모델, 원문 S3 저장, 회차 CRUD와 업로드 진입점 |
| [Upload](upload.md) | 업로드 배치/파일 추적 모델, 업로드 유형과 파싱 상태 |
| [Upload Episode Workflow](upload-episode-workflow.md) | 회차 업로드 시 batch/file/episode 생성 Mermaid workflow |
| [Analysis](analysis.md) | 회차별 분석 작업 상태 모델, 생성 API, 단일 회차 Worker 처리 흐름 |
| [Analysis Workflow](analysis-workflow.md) | 분석 API별 Mermaid workflow와 상태 전이 |
| [Ordered Provisional Analysis](ordered-provisional-analysis.md) | 다회차 순차 실행, 고정 S0·변경 기록·임시 대상·사용자 변경 경계와 검증 현황 |
| [Automatic Review Reliability](automatic-review-reliability.md) | 이전 묶음 참고, 부분 비교 복구, 자동 반영 보류와 전체 검토 집계, 사용자 자연어 안내 |
| [Family Relationships v1](family-relationships-v1.md) | GH259 현재 프로필 근거의 가족 관계 모델·검토·API와 후속 가계도 계약 |
| [Family Relationship Processing v1](family-relationship-processing-v1.md) | GH260 기존 확정 설정의 규칙 처리·자동 연결·예외 검토·재시도 |
| [Character](character.md) | 캐릭터 설정 저장 모델, CharacterFact 검색·근거 상세 API, Schema Registry, JSONB 기준, AI 설정 후보 저장 구조 |
| [World Comparison Recovery](world-comparison-recovery.md) | 기존 속성 선택, 순차 자동 분석의 제한된 묶음 복구, 실패 진단 및 다음 회차 전달 |
| [World Setting](world-setting.md) | 세계관 확정본·후보 저장 모델, 2차 비교 경계, 속성 단위 확정·직접 수정과 충돌 정책 |
| [World Image Catalog](world-image-catalog.md) | 공용 대표 이미지 도감·별칭·독립적인 이미지 선택과 S3 배포 |

## 추가 예정 설계 문서

DFD와 유스케이스 다이어그램은 Front나 AI 저장소 한쪽에 종속되지 않는 프로젝트 전체 설계 산출물이므로 Backend `docs/`를 단일 출처로 관리합니다. 실제 문서를 작성하면 아래 상태를 갱신하고 문서 목록에 링크를 추가합니다.

| 산출물 | 예정 위치 | 상태 | 포함 범위 |
| --- | --- | --- | --- |
| 데이터 흐름도(DFD) | `docs/data-flow.md` | 작성 필요 | Level 0 시스템 Context, Level 1 주요 프로세스, AI 분석·후보 확정·재비교 핵심 Level 2, 데이터 저장소와 흐름 목록 |
| 유스케이스 다이어그램 | `docs/use-cases.md` | 작성 필요 | 비회원·회원·AI Worker 액터, CatchHole 시스템 경계, 주요 사용자 목표, `include`·`extend` 관계 |

## 작성 기준

- 도메인별 문서는 현재 코드와 함께 갱신합니다.
- API 요청/응답, DB 필드, 상태 전이, 접근 제어처럼 구현에 영향을 주는 결정은 이유를 함께 남깁니다.
- Notion에 정리한 ERD나 워크플로우를 코드 기준으로 옮길 때는 현재 백엔드 구현과 다른 부분을 명시합니다.
- 전역 개발 규칙과 컨벤션은 `AGENTS.md`에 두고, 도메인별 설계 의도와 흐름은 `docs/`에 둡니다.

- [이메일 발송 프로토콜·설정·비용](email-delivery.md)
- [가입 인증 전환과 검증 결과](email-signup-implementation.md)

- [GH180 최신 main 통합 검증과 배포 순서](gh180-integration-validation.md)

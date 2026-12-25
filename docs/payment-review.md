# 심사 결제 화면과 유료 충전 API

상품 안내와 PG 결제창을 지정된 회원에게 공개하고 서버에서 검증한 카드 승인을 토큰으로 지급한다. [이슈 #441](https://github.com/catchhole-soma/catchhole-backend-java/issues/441), [이슈 #449](https://github.com/catchhole-soma/catchhole-backend-java/issues/449).

## 서버 접근 계약

- `GET /api/v1/payment-reviews/access`: 로그인한 회원에게 화면과 내역 접근 여부를 allowed 및 historyAllowed로, LIVE 신규 구매 여부를 purchaseAllowed로 반환한다. 판매가 중단돼도 기존 주문이 있는 회원은 내역에 접근한다.
- `GET /api/v1/payment-reviews/page`: 매 요청마다 허용 여부를 확인하고 결제창 설정과 구매조건·이용약관·개인정보처리방침 Markdown을 반환한다. 미허용은 403, 비로그인/비활성 회원은 기존 JWT 인증의 401이다.
- 현재 회원 번호는 기존 JWT 서명 검증→DB 활성 상태 확인으로 얻는다. 쿼리·헤더의 임의 memberId, 이메일, ADMIN 역할은 권한을 부여하지 않는다.
- 두 성공 응답은 `Cache-Control: no-store`. 일반 회원에게 TEST 채널과 초안을 내리지 않는다. 프론트의 메뉴·페이지 가드 외에 서버 자료 API도 검증한다.
- `GET /api/v1/payment-reviews/history`는 현재 가용 토큰과 확정 차감 내역을 반환한다. 현재 회원의 양수 확정 차감을 이용 요청 시각과 요청 ID 내림차순으로 20건씩 조회한다.
- `GET /api/v1/payment-reviews/history/top-ups`는 본인 카드 충전의 승인 일시·상품·결제 금액·충전량·사용기한·미사용 소멸량을 반환한다. 두 내역 모두 `nextCursor`로 이어서 조회하고 잘못된 커서에는 400을 반환한다. 잔액, 차감량, 소멸량은 정확한 십진 문자열이다.
- `POST /api/v1/payment-reviews/top-ups`는 서버 상품표를 사용해 현재 회원의 주문을 만든다. `POST /api/v1/payment-reviews/top-ups/{paymentId}/confirm`은 회원 소유권과 PortOne의 LIVE 카드 승인을 확인한 뒤 한 번만 지급한다. 주문 요청에 productId, requestId(UUID), consentVersion, acceptedTerms(true)를 포함한다. 미확정 주문과 기결제 주문을 별도 배치로 대조해 복귀 또는 취소 웹훅 유실을 복구한다.
- 프론트는 로그인 세대별 Query, 화면 접근 제어, 결제창 직전 재조회와 세대 확인을 적용한다. 이미 내려받은 공개 SDK 식별값을 비밀값/승인 권한으로 간주하지 않으며 이미 열린 외부 PG 창을 회수하는 API는 아니다.

## 설정과 배포

| 변수 | 기본값 | 적용 위치 |
| --- | --- | --- |
| `PAYMENT_REVIEW_ENABLED` | false | base YAML → API Compose |
| `PAYMENT_REVIEW_MEMBER_IDS` | 빈 목록 | 같은 위치, 쉼표 구분 실제 회원 번호 |
| `PAYMENT_REVIEW_STORE_ID` | 빈 문자열 | PortOne 공개 상점 식별값 |
| `PAYMENT_REVIEW_CHANNEL_KEY` | 빈 문자열 | 콘솔에서 TEST/이니시스 V2/INIpayTest임을 확인한 공개 채널 키 |
| `PAYMENT_REVIEW_CHECKOUT_ENABLED` | false | 검증 결제창 활성화 |
| `PAYMENT_REVIEW_CHECKOUT_CHANNEL_KEY` | 빈 문자열 | 승인된 LIVE 이니시스 V2 채널 공개 키 |
| `PAYMENT_REVIEW_PORT_ONE_API_SECRET` | 빈 문자열 | 서버 결제 조회용 PortOne API secret |

설정 변경 뒤 API를 재시작한다. 일반 판매와 약관 게시 절차는 [출시 명세](paid-launch.md)를 따른다. `ready`는 기존 TEST 창의 준비 여부, `verifiedCheckout`는 서버 검증 결제창의 구성 여부다. 실제 채널은 PortOne 콘솔에서 확인하고 API secret은 서버 비밀값으로만 주입한다. 웹훅 서명 키는 PAYMENT_REVIEW_WEBHOOK_SECRET으로 주입한다.

백엔드 PR을 먼저 반영하고, 심사용 일반 계정을 정상 가입 절차로 준비한 뒤 해당 회원 번호를 등록한다. 프론트 `VITE_PAYMENT_REVIEW_ENABLED=true`도 필요하다. 프론트만 먼저 배포되거나 서버가 실패하면 접근을 열지 않는다. 운영 계정 생성·허용 목록 적용·배포는 별도이며 이번 구현에서 수행하지 않았다.

## 원문과 공개 약관

`src/main/resources/payment-review/`의 세 원문은 심사용 초안이다. Front `docs/legal/`의 동명 파일은 리뷰/DEV 미리보기 사본이며 변경할 때 해시를 대조한다. 원문은 서버 시작 시 읽고, 누락되면 조용히 빈 문서를 반환하지 않고 시작을 실패시킨다.

공개 GET /api/v1/payment-reviews/terms와 LIVE 구매는 시행 중인 paid_terms 게시본을 사용한다. 게시본이 없으면 공개 API는 404를 반환하고 LIVE 주문을 거부한다. 기존 공개 /terms, /privacy 및 회원가입 동의는 별도로 유지한다.

확정 상품은 기본 2,900원/400만, 더블 4,900원/800만 캐치홀 토큰(VAT 포함)이다. KST 결제일부터 1년 뒤 미사용분은 가용 잔액에서 제외한다. 무료분을 먼저 사용하고 유료분은 만료 임박 순으로 차감한다. 남은 유료분의 원결제 카드 취소 기준은 출시 명세를 따른다.

## 검증

`PaymentReviewIntegrationTest`는 실제 Spring Security/JWT→회원 DB와 MockMvc로 접근·주문·승인·취소 복구를 검사한다. 비로그인·위조 토큰, 일반 회원의 ID 위장, 허용 회원·문서·no-store, 허용 회수/OFF, ADMIN 자동 허용 금지, 비활성 계정, 기본값/채널 누락, OpenAPI 인증·403 계약이다. 별도 로컬 인메모리 H2와 실제 HTTP 로그인은 Front 브라우저 연결 검증에 사용하고 운영 DB/AI/실제 PG 호출은 하지 않는다.

2026-11-19 검증 결과:

- 전체 `./gradlew test`: 5,152개 통과, 356개 skip, 실패 0. 환경 opt-in 등의 skip을 통과로 세지 않았다.
- 최종 `./gradlew test --tests '*PaymentReview*' bootJar`: 통합 8개와 기본 OFF·빈 목록/쉼표 목록 바인딩 2개, 합계 10개 통과 및 실행 JAR 빌드 성공.
- 실제 로컬 HTTP와 브라우저에서 일반 회원은 access=false/page=403, 심사 회원은 access=true/page=200과 메뉴·상품·약관을 확인했다. 두 계정은 AUTHOR이며 운영 계정을 만들거나 수정하지 않았다.
- 서버가 반환한 원문 3개의 SHA-256을 Front 사본과 대조했다. GFM의 물결표 취소선 해석을 막아 예상 회차 `15~30`, `30~60`이 정상 표시되는 것도 확인했다.

## 2026-11-19 고객센터 연락처 확정

사용자가 아톡 뉴 베이직 월 3,300원으로 070-8027-2690을 개통했고 전화 상담을 평일 10:00~18:00으로 정했다. 같은 날 전화가 잘 되는 것도 확인했다. 심사 원문 3개는 Front 사본과 일치한다. 이니시스 신청 정보 변경·운영 배포·통신판매업의 카드 심사 처리·실제 심사 계정 생성은 남아 있다. 기존 공개 법률 문서와 동의 이력은 변경하지 않는다.

공정위 사업자번호 조회는 등록 정보 없음이었다. 등록증상 2026-08-11 신규 일반과세자이며, 첫 유료 판매라는 전제로 법정 신고 면제의 직전년도 거래 50회 미만 기준에 해당한다. 다만 [포트원 공식 안내](https://help.portone.io/content/requirements)는 KB국민카드 등에 신고번호를 요구한다. 신고 시 기본 등록면허세 40,500원과 이듬해 1월 1일 유지 시 추가 정기분은 PG 보험료와 별도다. 상세 근거와 비용 결정은 Front `docs/payment-release-readiness.md`에 기록했으며 신고·과금·외부 문의 발송은 하지 않았다.

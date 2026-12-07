package org.monitoring.catchholebackend.domain.paymentreview.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.paymentreview.dto.request.PaymentTopUpRequest;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewAccessResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpConfirmResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpOrderResponse;
import org.monitoring.catchholebackend.domain.paymentreview.mapper.PaymentReviewMapper;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentReviewService;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentTopUpService;
import org.monitoring.catchholebackend.global.common.response.CommonErrorResponse;
import org.monitoring.catchholebackend.global.common.response.CommonResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/payment-reviews", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "PaymentReview", description = "지정된 회원의 결제 심사 화면, 카드 충전 및 거래내역")
@SecurityRequirement(name = "bearerAuth")
public class PaymentReviewController {
    private final PaymentReviewService service;
    private final PaymentTopUpService topUps;
    private final PaymentReviewMapper mapper;

    @GetMapping("/access")
    @Operation(operationId = "getPaymentReviewAccess", summary = "결제 심사 접근 여부 조회",
            description = "인증된 현재 회원 번호와 서버 설정으로 판정합니다. 일반 회원과 비활성 기능은 allowed=false이며 관리자도 자동 허용하지 않습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "접근 여부 조회 성공"),
            @ApiResponse(responseCode = "401", description = "인증 실패", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class)))
    })
    public ResponseEntity<CommonResponse<PaymentReviewAccessResponse>> access(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(mapper.toAccessResponse(service.isAllowed(member))));
    }

    @GetMapping("/page")
    @Operation(operationId = "getPaymentReviewPage", summary = "결제 심사 화면 자료 조회",
            description = "매 요청마다 현재 회원의 접근 권한을 확인한 뒤 결제창 설정과 법률 문서를 반환합니다. 결제창을 열기 직전에도 재조회합니다. 회원 번호를 요청으로 받지 않습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "화면 자료 조회 성공"),
            @ApiResponse(responseCode = "401", description = "인증 실패", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "허용되지 않은 회원 또는 비활성 기능", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class)))
    })
    public ResponseEntity<CommonResponse<PaymentReviewPageResponse>> page(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(service.getPage(member)));
    }

    @GetMapping("/history")
    @Operation(operationId = "getPaymentReviewHistory", summary = "결제 심사 거래내역 조회",
            description = "현재 심사 회원의 가용 토큰과 확정 차감을 최신순으로 조회합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "거래내역 조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 커서", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "인증 실패", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "허용되지 않은 회원 또는 비활성 기능", content = @Content(schema = @Schema(implementation = CommonErrorResponse.class)))
    })
    public ResponseEntity<CommonResponse<PaymentReviewHistoryResponse>> history(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @Parameter(description = "이전 응답의 nextCursor") @RequestParam(required = false) String cursor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(service.getHistory(member, cursor)));
    }

    @GetMapping("/history/top-ups")
    @Operation(operationId = "getPaymentReviewTopUps", summary = "현재 회원의 확정 유료 충전 내역")
    public ResponseEntity<CommonResponse<PaymentTopUpHistoryResponse>> topUpHistory(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @RequestParam(required = false) String cursor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(topUps.history(member, cursor)));
    }

    @PostMapping("/top-ups")
    @Operation(operationId = "createPaymentReviewTopUp", summary = "서버 가격으로 카드 충전 주문 생성")
    public ResponseEntity<CommonResponse<PaymentTopUpOrderResponse>> createTopUp(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member,
            @Valid @RequestBody PaymentTopUpRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(topUps.createOrder(member, request.productId())));
    }

    @PostMapping("/top-ups/{paymentId}/confirm")
    @Operation(operationId = "confirmPaymentReviewTopUp", summary = "카드 승인 확인과 토큰 지급")
    public ResponseEntity<CommonResponse<PaymentTopUpConfirmResponse>> confirmTopUp(
            @Parameter(hidden = true) @AuthenticationPrincipal MemberPrincipal member, @PathVariable String paymentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(new PaymentTopUpConfirmResponse(topUps.confirm(member, paymentId))));
    }
}

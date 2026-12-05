package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "심사 회원의 가용 잔액과 확정 차감 내역")
public record PaymentReviewHistoryResponse(
        @Schema(description = "지금 사용할 수 있는 토큰을 나타내는 십진 문자열", example = "1620075.5",
                requiredMode = Schema.RequiredMode.REQUIRED)
        String remainingTokens,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        List<Debit> debits,
        @Schema(description = "이전 차감 내역 조회에 사용할 커서. 마지막 페이지에서는 제공하지 않습니다.")
        String nextCursor
) {
    @Schema(name = "PaymentReviewDebit", description = "캐치홀 토큰 차감 1건")
    public record Debit(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
            @Schema(description = "이용 요청 시각. 운영에서는 한국 시간입니다.", example = "2026-12-04T14:30:00",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            String usedAt,
            @Schema(description = "이용 항목 이름", example = "설정 추출", requiredMode = Schema.RequiredMode.REQUIRED)
            String description,
            @Schema(description = "확정 차감 토큰을 나타내는 양수인 십진 문자열", example = "1250.5",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            String chargedTokens
    ) {}
}

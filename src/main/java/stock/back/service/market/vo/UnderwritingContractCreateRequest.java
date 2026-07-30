package stock.back.service.market.vo;

import java.math.BigDecimal;

public record UnderwritingContractCreateRequest(
        String underwritingType,
        String changeReason,
        BigDecimal autoParticipantAllocationRate
) {

    public UnderwritingContractCreateRequest(
            String underwritingType,
            String changeReason
    ) {
        this(underwritingType, changeReason, null);
    }
}

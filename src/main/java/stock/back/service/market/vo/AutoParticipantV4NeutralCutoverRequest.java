package stock.back.service.market.vo;

import java.time.LocalDate;

public record AutoParticipantV4NeutralCutoverRequest(
        LocalDate effectiveTradeDate,
        String changeReason
) {
}

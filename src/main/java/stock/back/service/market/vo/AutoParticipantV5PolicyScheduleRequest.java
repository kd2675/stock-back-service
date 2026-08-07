package stock.back.service.market.vo;

import java.time.LocalDate;

public record AutoParticipantV5PolicyScheduleRequest(
        LocalDate effectiveTradeDate,
        String changeReason,
        Long basisCloseRunId,
        LocalDate basisBusinessDate,
        Long basisContractVersion,
        Long basisPolicyVersion,
        Double attentionRateScale,
        Double decisionThresholdOffset,
        Double quantityScale,
        Double surpriseRateScale,
        Double cancellationThresholdOffset,
        Integer maxOrdersPerParticipantPerDay,
        Integer maxOpenOrdersPerParticipant,
        Double maxChildNotionalRate
) {
}

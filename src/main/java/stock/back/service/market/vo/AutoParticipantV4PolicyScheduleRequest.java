package stock.back.service.market.vo;

import java.time.LocalDate;

public record AutoParticipantV4PolicyScheduleRequest(
        LocalDate effectiveTradeDate,
        String changeReason,
        Long basisCloseRunId,
        LocalDate basisBusinessDate,
        Long basisContractVersion,
        Long basisPolicyVersion,
        Double executionIntercept,
        Double signalSensitivity,
        Double fatigueSensitivity,
        Double fatigueHalfLifeSeconds,
        Double reentryTauSeconds,
        Double ordinaryQuantityGamma,
        Double rareOrderProbability,
        Double attentionScale,
        Double executionInterceptOffset,
        Double followThroughScale,
        Double ordinaryChildNotionalRate,
        Double rareChildNotionalRate,
        Double directionalUrgencyScale,
        Double maxAttentionEventsPerSession
) {
}

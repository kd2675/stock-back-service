package stock.back.service.market.vo;

import java.time.LocalDate;

public record AutoParticipantV3PolicyScheduleRequest(
        LocalDate effectiveTradeDate,
        String changeReason,
        Double executionIntercept,
        Double signalSensitivity,
        Double fatigueSensitivity,
        Double fatigueHalfLifeSeconds,
        Double reentryTauSeconds,
        Double ordinaryQuantityGamma,
        Double rareLargeOrderProbability,
        Integer flowCalibrationStage,
        Double voluntaryAttentionScale,
        Double executionInterceptOffset,
        Double profileFollowThroughScale,
        Double ordinaryChildNotionalRate,
        Double rareChildNotionalRate,
        Double maxAttentionEventsPerSession
) {
}

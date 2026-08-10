package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record AutoParticipantV5OperationsResponse(
        LocalDate simulationTradeDate,
        CodeModel codeModel,
        DailySummary dailySummary,
        List<DailyAccountState> accountStates,
        long profileOrderContractViolationCount,
        CalibrationReadiness calibrationReadiness
) {

    public record CodeModel(
            String behaviorModelVersion,
            long modelVersion,
            String configurationSource
    ) {
    }

    public record DailySummary(
            long accountCount,
            long offlineAccountCount,
            long submittedOrderCount,
            BigDecimal submittedNotional,
            long observedExecutionCount,
            long observedExecutionBuyQuantity,
            long observedExecutionSellQuantity,
            BigDecimal observedExecutionNotional,
            long observedCancelCount,
            BigDecimal averageFatigueScore
    ) {
    }

    public record DailyAccountState(
            long accountId,
            String userKey,
            String profileType,
            long modelVersion,
            String activityState,
            String activitySession,
            long eventSequence,
            BigDecimal fatigueScore,
            long submittedOrderCount,
            BigDecimal submittedNotional,
            long observedExecutionCount,
            long observedExecutionBuyQuantity,
            long observedExecutionSellQuantity,
            BigDecimal observedExecutionNotional,
            long observedCancelCount,
            String lastResultReason,
            String lastHoldReason,
            LocalDateTime nextAttentionAt,
            LocalDateTime nextProfileEvaluationAt,
            LocalDateTime nextExecutionRetryAt,
            LocalDateTime nextRunAt,
            LocalDateTime updatedAt
    ) {
    }

    public record CalibrationReadiness(
            boolean scaledMarketContractActive,
            Long contractVersion,
            Long codeModelVersion,
            Long basisCloseRunId,
            LocalDate basisBusinessDate,
            int targetSymbolCount,
            int observedSymbolCount,
            int participantCount,
            int observedParticipantStateCount,
            int activeParticipantCount,
            int participantIdentityMismatchCount,
            Long observedModelVersion,
            long targetDailyVolume,
            long observedDailyVolume,
            long dailyVolumeGap,
            BigDecimal volumeAttainmentRate,
            BigDecimal targetDailyTurnoverLower,
            BigDecimal targetDailyTurnoverUpper,
            BigDecimal observedDailyTurnover,
            String turnoverBandStatus,
            long marketExecutionCount,
            long marketSubmittedOrderCount,
            long marketCancelledOrderCount,
            long sessionCloseCancelledOrderCount,
            long autoSubmittedOrderCount,
            long autoCancelledOrderCount,
            long autoQuantityTargetLower,
            long autoQuantityTargetUpper,
            long autoSubmittedQuantity,
            String autoSubmissionBandStatus,
            long autoExecutedBuyQuantity,
            long autoExecutedSellQuantity,
            long autoExecutedGrossQuantity,
            String autoExecutionBandStatus,
            long targetAutoSubmittedOrderCount,
            long autoSubmittedOrderCountLower,
            long autoSubmittedOrderCountUpper,
            String autoOrderCountBandStatus,
            int autoSubmittingParticipantCount,
            long autoCancelledRemainingQuantity,
            long basisOrderContractViolationCount,
            BigDecimal targetInstitutionGrossParticipationRate,
            BigDecimal minimumInstitutionBuyParticipationRate,
            BigDecimal minimumInstitutionSellParticipationRate,
            long institutionBuyQuantity,
            long institutionSellQuantity,
            BigDecimal institutionBuyParticipationRate,
            BigDecimal institutionSellParticipationRate,
            BigDecimal institutionGrossParticipationRate,
            BigDecimal institutionAccountSideShareRate,
            BigDecimal institutionGrossAttainmentRate,
            boolean institutionGrossTargetAttained,
            boolean institutionBuyMinimumAttained,
            boolean institutionSellMinimumAttained,
            boolean institutionParticipationObserved,
            boolean calibrationPassed,
            List<String> blockers,
            List<SymbolCalibrationOutcome> symbols
    ) {
    }

    public record SymbolCalibrationOutcome(
            int calibrationPriority,
            String symbol,
            long targetIssuedShares,
            long observedIssuedShares,
            long targetTradableShares,
            long observedTradableShares,
            long targetDailyVolume,
            long observedDailyVolume,
            long dailyVolumeGap,
            BigDecimal targetDailyVolumeRate,
            BigDecimal observedDailyVolumeRate,
            BigDecimal volumeAttainmentRate,
            BigDecimal targetReferencePrice,
            BigDecimal observedClosePrice,
            BigDecimal targetDailyTurnover,
            BigDecimal observedDailyTurnover,
            long executionCount,
            boolean referenceCapacityMatched,
            boolean shareStructureMatched
    ) {
    }
}

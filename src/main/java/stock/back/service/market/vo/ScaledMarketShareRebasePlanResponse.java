package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ScaledMarketShareRebasePlanResponse(
        long planId,
        long contractVersion,
        String rebaseStage,
        String status,
        long sourceCloseRunId,
        LocalDate sourceBusinessDate,
        long sourceStateVersion,
        BigDecimal targetNumericValue,
        String targetNumericUnit,
        String changeReason,
        String createdBy,
        LocalDateTime createdAt,
        LocalDate effectiveBusinessDate,
        LocalDateTime scheduledAt,
        String scheduledBy,
        LocalDateTime appliedAt,
        LocalDateTime failedAt,
        String failureMessage,
        int symbolPlanCount,
        long holdingPlanCount,
        long sourceHoldingQuantity,
        long targetHoldingQuantity,
        boolean targetHoldingQuantityReconciled,
        long capitalCapacityPlanCount,
        BigDecimal projectedTargetAum,
        BigDecimal projectedTargetHoldingMarketValue,
        BigDecimal projectedCashHeadroom,
        boolean projectedCapitalCapacityReconciled,
        List<CapitalCapacityPlan> capitalCapacity,
        List<SymbolPlan> symbols
) {

    public record SymbolPlan(
            String symbol,
            long sourceIssuedShares,
            long sourceTradableShares,
            BigDecimal sourceReferencePrice,
            long sourceHoldingQuantity,
            long sourceHolderCount,
            long sourceReservedQuantity,
            long sourceUnderwriterQuantity,
            long targetIssuedShares,
            long targetTradableShares,
            BigDecimal targetReferencePrice,
            BigDecimal targetMarketCapitalization,
            long issuedShareDelta,
            long tradableShareDelta,
            boolean currentHoldingReconciled,
            boolean currentStructureMatchesSource
    ) {
    }

    public record CapitalCapacityPlan(
            String participantCategory,
            String capitalBasis,
            long currentAccountCount,
            long baselineAccountCount,
            BigDecimal sourceCash,
            BigDecimal baselineAum,
            BigDecimal targetAumRate,
            BigDecimal targetAum,
            BigDecimal projectedTargetHoldingMarketValue,
            BigDecimal projectedCashHeadroom,
            BigDecimal cashDelta
    ) {
    }
}

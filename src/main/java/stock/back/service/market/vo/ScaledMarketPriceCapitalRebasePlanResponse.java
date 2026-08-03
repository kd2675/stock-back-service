package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ScaledMarketPriceCapitalRebasePlanResponse(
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
        long accountPlanCount,
        BigDecimal sourceMarketCapitalization,
        BigDecimal targetMarketCapitalization,
        BigDecimal sourceCash,
        BigDecimal targetCash,
        BigDecimal cashDelta,
        BigDecimal baselineAum,
        BigDecimal targetAum,
        boolean targetMarketCapitalizationReconciled,
        boolean targetCashReconciled,
        List<SymbolPlan> symbols,
        List<CohortPlan> cohorts
) {

    public record SymbolPlan(
            String symbol,
            long issuedShares,
            long tradableShares,
            BigDecimal sourceReferencePrice,
            BigDecimal targetReferencePrice,
            BigDecimal sourceMarketCapitalization,
            BigDecimal targetMarketCapitalization,
            long holderCount,
            long holdingQuantity,
            long reservedQuantity
    ) {
    }

    public record CohortPlan(
            String participantCategory,
            String capitalBasis,
            long currentAccountCount,
            long baselineAccountCount,
            BigDecimal sourceCash,
            BigDecimal baselineCash,
            BigDecimal baselineHoldingMarketValue,
            BigDecimal baselineAum,
            BigDecimal baselineMarketCapitalization,
            BigDecimal targetAumRate,
            BigDecimal targetAum,
            BigDecimal targetHoldingMarketValue,
            BigDecimal targetCash,
            BigDecimal cashDelta
    ) {
    }
}

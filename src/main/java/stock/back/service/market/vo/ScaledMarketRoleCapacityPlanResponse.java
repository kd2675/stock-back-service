package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ScaledMarketRoleCapacityPlanResponse(
        long planId,
        long contractVersion,
        long priceCapitalRebasePlanId,
        String status,
        long sourceCloseRunId,
        LocalDate sourceBusinessDate,
        long sourceStateVersion,
        LocalDate effectiveBusinessDate,
        long targetDailyVolume,
        int targetLiquidityMandateCount,
        int targetAutoMarketConfigCount,
        int targetInstitutionPortfolioCount,
        int targetInstitutionMandateCount,
        BigDecimal targetInstitutionGrossParticipationRate,
        BigDecimal minimumInstitutionBuyParticipationRate,
        BigDecimal minimumInstitutionSellParticipationRate,
        String changeReason,
        String createdBy,
        LocalDateTime createdAt,
        LocalDateTime scheduledAt,
        String scheduledBy,
        LocalDateTime appliedAt,
        LocalDateTime failedAt,
        String failureMessage,
        List<AutomaticMarketCapacity> automaticMarketConfigs,
        List<LiquidityCapacity> liquidityProviders,
        List<InstitutionCapacity> institutions
) {

    public record AutomaticMarketCapacity(
            String symbol,
            boolean sourceEnabled,
            int sourceMaxOrderQuantity,
            int targetMaxOrderQuantity,
            int sourceOrderTtlSeconds,
            long sourceTradableShares,
            long targetTradableShares,
            BigDecimal maxOrderFloatRate,
            long targetDailyVolume
    ) {
    }

    public record LiquidityCapacity(
            long mandateId,
            long accountId,
            String symbol,
            long sourcePolicyVersion,
            long targetPolicyVersion,
            long sourceReferenceDailyVolume,
            long targetReferenceDailyVolume,
            long sourceMaxOrderQuantity,
            long targetMaxOrderQuantity,
            long sourceTargetInventoryQuantity,
            long targetTargetInventoryQuantity,
            long sourceInventoryBandQuantity,
            long targetInventoryBandQuantity,
            BigDecimal sourceDailyLossLimitAmount,
            BigDecimal targetDailyLossLimitAmount,
            long sourceTradableShares,
            long targetTradableShares,
            long sourceHoldingQuantity,
            long sourceReservedQuantity,
            BigDecimal sourceAccountNav,
            BigDecimal targetAccountNav,
            BigDecimal inventoryBandFloatRate,
            BigDecimal dailyLossNavRate
    ) {
    }

    public record InstitutionCapacity(
            long portfolioId,
            long accountId,
            String portfolioCode,
            String investmentStyle,
            long sourcePolicyVersion,
            long targetPolicyVersion,
            String symbol,
            Long sourceMandateId,
            BigDecimal sourceBaseSymbolWeight,
            BigDecimal targetBaseSymbolWeight,
            BigDecimal sourceMaxPortfolioAllocationRate,
            BigDecimal targetMaxPortfolioAllocationRate,
            Long sourceReferenceDailyVolume,
            long targetReferenceDailyVolume,
            BigDecimal sourceDailyParticipationRate,
            BigDecimal targetDailyParticipationRate,
            BigDecimal targetMinPortfolioAllocationRate,
            BigDecimal targetPricePressureSensitivity,
            BigDecimal targetMomentumSensitivity,
            BigDecimal targetValueSensitivity,
            BigDecimal targetReportSensitivity
    ) {
    }
}

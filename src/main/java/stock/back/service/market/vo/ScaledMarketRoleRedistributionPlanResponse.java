package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ScaledMarketRoleRedistributionPlanResponse(
        long planId,
        long contractVersion,
        long roleCapacityPlanId,
        String status,
        LocalDate sourceBusinessDate,
        long sourceStateVersion,
        BigDecimal targetCashBuffer,
        long targetTransferQuantity,
        BigDecimal targetTransferAmount,
        int sourceLiquidityProviderAccountCount,
        BigDecimal sourceLiquidityProviderOpeningCash,
        BigDecimal sourceLiquidityProviderCapitalWithdrawal,
        int recipientAccountCount,
        BigDecimal recipientOpeningCash,
        BigDecimal recipientOpeningAum,
        BigDecimal theoreticalMinimumCapitalTransfer,
        BigDecimal plannedCapitalTransfer,
        BigDecimal capitalRoundingExcess,
        LocalDate effectiveBusinessDate,
        String stateReason,
        String changeReason,
        String createdBy,
        LocalDateTime createdAt,
        String scheduledBy,
        LocalDateTime scheduledAt,
        LocalDateTime activatedAt,
        LocalDateTime completedAt,
        LocalDateTime failedAt,
        String failureMessage,
        List<SymbolPlan> symbols,
        List<RecipientCohort> recipientCohorts
) {

    public record SymbolPlan(
            String symbol,
            long sourceLiquidityProviderAccountId,
            long sourceLiquidityProviderParticipantId,
            long sourceLiquidityMandateId,
            long sourceLiquidityPolicyVersion,
            long sourceHoldingQuantity,
            long sourceReservedQuantity,
            long targetInventoryQuantity,
            long targetInventoryBandQuantity,
            long targetFinalQuantity,
            long targetTransferQuantity,
            BigDecimal referencePrice,
            BigDecimal targetTransferAmount,
            BigDecimal sourceOpeningCash,
            BigDecimal sourceCapitalWithdrawal,
            BigDecimal sourceTargetCash
    ) {
    }

    public record RecipientCohort(
            String participantCategory,
            int accountCount,
            BigDecimal sourceCash,
            BigDecimal sourceHoldingMarketValue,
            BigDecimal sourceAum,
            BigDecimal targetCashBuffer,
            BigDecimal targetPurchaseAmount,
            BigDecimal targetCapitalTransfer,
            BigDecimal targetFinalCash,
            int allocationCount
    ) {
    }
}

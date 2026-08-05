package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.util.List;

public record InstitutionPortfolioPolicyUpdateRequest(
        String displayName,
        String investmentStyle,
        BigDecimal baseStockAllocationRate,
        BigDecimal minStockAllocationRate,
        BigDecimal maxStockAllocationRate,
        BigDecimal primaryRegimeWeight,
        BigDecimal assetPreferenceSensitivity,
        BigDecimal volatilitySensitivity,
        BigDecimal entryThresholdRate,
        BigDecimal exitThresholdRate,
        BigDecimal dailyTurnoverLimitRate,
        BigDecimal maxDecisionTurnoverRate,
        Integer decisionIntervalMinutes,
        Integer buildHorizonDays,
        BigDecimal buildParticipationRate,
        Integer rebalanceHorizonDays,
        Integer passiveExpiryEscalationCount,
        List<InstitutionSymbolPolicyUpdateRequest> mandates,
        String changeReason
) {

    public InstitutionPortfolioPolicyUpdateRequest(
            String displayName,
            String investmentStyle,
            BigDecimal baseStockAllocationRate,
            BigDecimal minStockAllocationRate,
            BigDecimal maxStockAllocationRate,
            BigDecimal primaryRegimeWeight,
            BigDecimal assetPreferenceSensitivity,
            BigDecimal volatilitySensitivity,
            BigDecimal entryThresholdRate,
            BigDecimal exitThresholdRate,
            BigDecimal dailyTurnoverLimitRate,
            BigDecimal maxDecisionTurnoverRate,
            Integer decisionIntervalMinutes,
            List<InstitutionSymbolPolicyUpdateRequest> mandates,
            String changeReason
    ) {
        this(
                displayName,
                investmentStyle,
                baseStockAllocationRate,
                minStockAllocationRate,
                maxStockAllocationRate,
                primaryRegimeWeight,
                assetPreferenceSensitivity,
                volatilitySensitivity,
                entryThresholdRate,
                exitThresholdRate,
                dailyTurnoverLimitRate,
                maxDecisionTurnoverRate,
                decisionIntervalMinutes,
                20,
                new BigDecimal("0.080000"),
                10,
                3,
                mandates,
                changeReason
        );
    }

    public InstitutionPortfolioPolicyUpdateRequest {
        buildHorizonDays = buildHorizonDays == null ? 20 : buildHorizonDays;
        buildParticipationRate = buildParticipationRate == null
                ? new BigDecimal("0.080000")
                : buildParticipationRate;
        rebalanceHorizonDays = rebalanceHorizonDays == null ? 10 : rebalanceHorizonDays;
        passiveExpiryEscalationCount = passiveExpiryEscalationCount == null
                ? 3
                : passiveExpiryEscalationCount;
        mandates = mandates == null ? List.of() : List.copyOf(mandates);
    }
}

package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ScaledMarketOverviewResponse(
        LocalDate activeBusinessDate,
        ObservedMarket observedMarket,
        MarketIndex marketIndex,
        Contract activeContract,
        List<Contract> draftContracts,
        List<Contract> scheduledContracts
) {

    public record ObservedMarket(
            Long closeRunId,
            LocalDate businessDate,
            LocalDateTime completedAt,
            int symbolCount,
            long issuedShares,
            long tradableShares,
            BigDecimal marketCapitalization,
            long dailyVolume,
            BigDecimal dailyTurnover,
            List<ObservedSymbol> symbols
    ) {
    }

    public record ObservedSymbol(
            String symbol,
            long issuedShares,
            long tradableShares,
            BigDecimal closePrice,
            BigDecimal previousClose,
            BigDecimal marketCapitalization,
            BigDecimal previousMarketCapitalization,
            long dailyVolume,
            BigDecimal dailyTurnover
    ) {
    }

    public record MarketIndex(
            String name,
            String calculationMethod,
            long contractVersion,
            String referenceMarket,
            LocalDate referenceDate,
            LocalDate businessDate,
            int constituentCount,
            int expectedConstituentCount,
            boolean complete,
            BigDecimal baseValue,
            BigDecimal previousCloseValue,
            BigDecimal currentValue,
            BigDecimal changeValue,
            BigDecimal changeRate,
            BigDecimal referenceMarketCapitalization,
            BigDecimal previousCloseMarketCapitalization,
            BigDecimal currentMarketCapitalization
    ) {
    }

    public record Contract(
            long contractVersion,
            String referenceMarket,
            LocalDate referenceDate,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            BigDecimal marketScaleRate,
            int targetMatureSymbolCount,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume,
            BigDecimal targetDailyTurnoverLower,
            BigDecimal targetDailyTurnoverUpper,
            LocalDate effectiveBusinessDate,
            Long shareRebasePlanId,
            Long priceCapitalRebasePlanId,
            Long roleCapacityPlanId,
            String status,
            String changeReason,
            String createdBy,
            LocalDateTime createdAt,
            String scheduleReason,
            String scheduledBy,
            LocalDateTime scheduledAt,
            LocalDateTime activatedAt,
            Population population,
            List<SymbolTarget> symbolTargets,
            Reconciliation reconciliation
    ) {
    }

    public record Population(
            int engineParticipantCount,
            long representedParticipantCount,
            BigDecimal populationWeight,
            BigDecimal targetAutoParticipantAum,
            BigDecimal targetAutoParticipantAumRate,
            String capitalBasis
    ) {
    }

    public record SymbolTarget(
            String symbol,
            BigDecimal targetIssuedShareWeight,
            BigDecimal targetMarketCapWeight,
            long targetIssuedShares,
            long targetTradableShares,
            BigDecimal targetReferencePrice,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            BigDecimal preRebaseReferencePrice,
            BigDecimal distributedTradableShareRate,
            String lifecycleStatus,
            LocalDate activationBusinessDate
    ) {
    }

    public record Reconciliation(
            int targetRowCount,
            int matureSymbolCount,
            BigDecimal issuedShareWeightSum,
            BigDecimal marketCapWeightSum,
            long symbolTargetIssuedShares,
            BigDecimal symbolTargetMarketCapitalization,
            long symbolTargetDailyVolume,
            boolean matureSymbolCountMatched,
            boolean issuedShareWeightMatched,
            boolean marketCapWeightMatched,
            boolean issuedSharesMatched,
            boolean marketCapitalizationMatched,
            boolean dailyVolumeMatched,
            boolean preRebaseSourceContractComplete,
            boolean populationContractPresent,
            boolean populationCountsMatched,
            boolean reconciled
    ) {
    }
}

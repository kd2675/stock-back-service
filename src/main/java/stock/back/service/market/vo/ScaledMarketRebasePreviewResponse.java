package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ScaledMarketRebasePreviewResponse(
        long contractVersion,
        String contractStatus,
        Long baselineCloseRunId,
        LocalDate baselineBusinessDate,
        LocalDate activeBusinessDate,
        AggregateGap aggregateGap,
        Preconditions preconditions,
        List<SymbolGap> symbols
) {

    public record AggregateGap(
            int baselineSymbolCount,
            int currentInstrumentCount,
            int targetSymbolCount,
            long baselineIssuedShares,
            long currentIssuedShares,
            long targetIssuedShares,
            long issuedShareGapFromBaseline,
            long issuedShareGapFromCurrent,
            long baselineTradableShares,
            long currentTradableShares,
            long targetTradableShares,
            long tradableShareGapFromBaseline,
            long tradableShareGapFromCurrent,
            BigDecimal baselineMarketCapitalization,
            BigDecimal currentMarketCapitalization,
            BigDecimal targetMarketCapitalization,
            BigDecimal marketCapitalizationGapFromBaseline,
            BigDecimal marketCapitalizationGapFromCurrent,
            long baselineDailyVolume,
            long targetDailyVolume,
            long dailyVolumeGapFromBaseline,
            BigDecimal issuedShareMultiplier,
            BigDecimal currentIssuedShareMultiplier,
            BigDecimal weightedPriceMultiplier,
            BigDecimal currentWeightedPriceMultiplier,
            BigDecimal marketCapitalizationMultiplier,
            BigDecimal currentMarketCapitalizationMultiplier,
            BigDecimal dailyVolumeMultiplier
    ) {
    }

    public record Preconditions(
            boolean draftContract,
            boolean baselinePinned,
            boolean baselineRunCompleted,
            boolean baselineDateMatched,
            boolean targetAggregateReconciled,
            boolean allTargetInstrumentsPresent,
            boolean preRebaseSourceContractComplete,
            boolean currentStructureMatchesExpectedSource,
            boolean currentHoldingsReconciled,
            boolean underwriterFloatCleared,
            boolean allTargetMarketsClosed,
            long openOrderCount,
            long activeIntentCount,
            long pendingCorporateActionCount,
            long reservedHoldingCount,
            long underwriterResidualQuantity,
            boolean shareRebaseReady
    ) {
    }

    public record SymbolGap(
            String symbol,
            boolean baselinePresent,
            boolean currentInstrumentPresent,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            BigDecimal preRebaseReferencePrice,
            long baselineIssuedShares,
            long currentIssuedShares,
            long targetIssuedShares,
            long issuedShareGapFromBaseline,
            long issuedShareGapFromCurrent,
            long baselineTradableShares,
            long currentTradableShares,
            long targetTradableShares,
            long tradableShareGapFromBaseline,
            long tradableShareGapFromCurrent,
            BigDecimal baselineClosePrice,
            BigDecimal currentInitialPrice,
            BigDecimal currentPrice,
            BigDecimal targetReferencePrice,
            BigDecimal baselineMarketCapitalization,
            BigDecimal currentMarketCapitalization,
            BigDecimal targetMarketCapitalization,
            long baselineDailyVolume,
            long targetDailyVolume,
            long baselineHolderCount,
            long currentHolderCount,
            long currentHoldingQuantity,
            long currentReservedQuantity,
            long underwriterResidualQuantity,
            BigDecimal issuedShareMultiplier,
            BigDecimal currentIssuedShareMultiplier,
            BigDecimal priceMultiplier,
            BigDecimal currentPriceMultiplier,
            BigDecimal marketCapitalizationMultiplier,
            BigDecimal currentMarketCapitalizationMultiplier,
            BigDecimal dailyVolumeMultiplier,
            boolean currentMatchesExpectedSourceStructure,
            boolean currentMatchesTargetStructure,
            boolean currentHoldingReconciled,
            boolean underwriterFloatCleared,
            boolean requiresNewListing
    ) {
    }
}

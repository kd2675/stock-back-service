package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record AdminMarketIndexResponse(
        String name,
        String calculationMethod,
        long contractVersion,
        String referenceMarket,
        LocalDate referenceDate,
        LocalDate simulationTradeDate,
        LocalDateTime generatedAt,
        AdminMarketFlowSourceStatus sourceStatus,
        LocalDateTime sourceUpdatedAt,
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
        BigDecimal currentMarketCapitalization,
        List<Contribution> contributions,
        List<HistoryPoint> history
) {

    public record Contribution(
            String symbol,
            String name,
            BigDecimal referenceWeight,
            BigDecimal previousClose,
            BigDecimal currentPrice,
            BigDecimal changeRate,
            BigDecimal indexPointContribution,
            BigDecimal changeRateContribution
    ) {
    }

    public record HistoryPoint(
            LocalDate simulationTradeDate,
            BigDecimal previousCloseValue,
            BigDecimal currentValue,
            BigDecimal changeValue,
            BigDecimal changeRate,
            int constituentCount,
            boolean complete
    ) {
    }
}

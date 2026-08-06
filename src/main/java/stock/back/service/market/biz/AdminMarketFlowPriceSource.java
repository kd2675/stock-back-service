package stock.back.service.market.biz;

import java.time.LocalDate;
import java.time.LocalDateTime;

import stock.back.service.market.vo.AdminMarketFlowSourceStatus;

record AdminMarketFlowPriceSource(
        AdminMarketFlowSourceStatus status,
        LocalDate simulationTradeDate,
        Long closeCycleId,
        Long closeRunId,
        LocalDateTime sourceUpdatedAt
) {

    static AdminMarketFlowPriceSource live(AdminMarketFlowWindow window) {
        return new AdminMarketFlowPriceSource(
                AdminMarketFlowSourceStatus.LIVE_CURRENT_PRICE,
                window.simulationTradeDate(),
                null,
                null,
                window.rangeEnd()
        );
    }

    static AdminMarketFlowPriceSource historical(LocalDate simulationTradeDate) {
        return new AdminMarketFlowPriceSource(
                AdminMarketFlowSourceStatus.HISTORICAL_LEDGER_FALLBACK,
                simulationTradeDate,
                null,
                null,
                null
        );
    }
}

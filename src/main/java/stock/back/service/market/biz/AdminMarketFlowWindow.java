package stock.back.service.market.biz;

import java.time.LocalDate;
import java.time.LocalDateTime;

import web.common.core.simulation.SimulationClockSnapshot;

record AdminMarketFlowWindow(
        LocalDate simulationTradeDate,
        LocalDateTime rangeStart,
        LocalDateTime rangeEnd
) {

    static AdminMarketFlowWindow current(SimulationClockSnapshot clock) {
        return new AdminMarketFlowWindow(
                clock.simulationDate(),
                clock.simulationDayStart(),
                clock.simulationDateTime()
        );
    }

    static AdminMarketFlowWindow historical(LocalDate simulationTradeDate) {
        return new AdminMarketFlowWindow(
                simulationTradeDate,
                simulationTradeDate.atStartOfDay(),
                simulationTradeDate.plusDays(1).atStartOfDay()
        );
    }
}

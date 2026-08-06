package stock.back.service.market.biz;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import stock.back.service.market.vo.AdminMarketFlowSourceStatus;

@Service
class AdminMarketFlowPriceSourceResolver {

    private static final String REPORT_READY_PHASES = """
            'REPORTS_AGGREGATED', 'PREOPEN_SECURITY_TRANSFORMS_APPLIED',
            'MARKET_DATA_PREPARED', 'AUTO_MARKET_PREPARED',
            'READY_TO_OPEN', 'COMPLETED'
            """;

    private final JdbcClient jdbcClient;

    AdminMarketFlowPriceSourceResolver(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    AdminMarketFlowPriceSource resolveCurrent(AdminMarketFlowWindow window) {
        return findCompletedDailySnapshot(window.simulationTradeDate())
                .or(() -> findPostCloseSnapshot(window.simulationTradeDate()))
                .orElseGet(() -> AdminMarketFlowPriceSource.live(window));
    }

    private Optional<AdminMarketFlowPriceSource> findCompletedDailySnapshot(
            LocalDate simulationTradeDate
    ) {
        return jdbcClient.sql(
                        """
                        select snapshot.close_run_id,
                               max(snapshot.snapshot_at) as source_updated_at
                          from stock_order_book_daily_snapshot snapshot
                          join stock_market_close_run close_run
                            on close_run.id = snapshot.close_run_id
                           and close_run.symbol is null
                           and close_run.status = 'COMPLETED'
                          join stock_post_close_cycle cycle
                            on cycle.close_run_id = close_run.id
                           and cycle.business_date = snapshot.simulation_trade_date
                           and cycle.scope_type = 'FULL_MARKET'
                           and cycle.scope_key = 'ALL'
                           and cycle.cycle_kind = 'TRADING'
                           and cycle.phase in (%s)
                         where snapshot.simulation_trade_date = ?
                         group by snapshot.close_run_id
                         order by snapshot.close_run_id desc
                         limit 1
                        """.formatted(REPORT_READY_PHASES)
                )
                .param(simulationTradeDate)
                .query((rs, rowNum) -> new AdminMarketFlowPriceSource(
                        AdminMarketFlowSourceStatus.CLOSED_SNAPSHOT,
                        simulationTradeDate,
                        null,
                        rs.getLong("close_run_id"),
                        rs.getObject("source_updated_at", LocalDateTime.class)
                ))
                .optional();
    }

    private Optional<AdminMarketFlowPriceSource> findPostCloseSnapshot(
            LocalDate simulationTradeDate
    ) {
        return jdbcClient.sql(
                        """
                        select snapshot.close_cycle_id,
                               snapshot.close_run_id,
                               max(snapshot.snapshot_at) as source_updated_at
                          from stock_close_price_snapshot snapshot
                          join stock_post_close_cycle cycle
                            on cycle.id = snapshot.close_cycle_id
                           and cycle.business_date = ?
                           and cycle.scope_type = 'FULL_MARKET'
                           and cycle.scope_key = 'ALL'
                           and cycle.cycle_kind = 'TRADING'
                         group by snapshot.close_cycle_id, snapshot.close_run_id
                         order by snapshot.close_cycle_id desc
                         limit 1
                        """
                )
                .param(simulationTradeDate)
                .query((rs, rowNum) -> new AdminMarketFlowPriceSource(
                        AdminMarketFlowSourceStatus.POST_CLOSE_FROZEN,
                        simulationTradeDate,
                        rs.getLong("close_cycle_id"),
                        rs.getLong("close_run_id"),
                        rs.getObject("source_updated_at", LocalDateTime.class)
                ))
                .optional();
    }
}

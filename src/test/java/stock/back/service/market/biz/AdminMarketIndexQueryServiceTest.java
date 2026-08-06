package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import stock.back.service.market.vo.AdminMarketFlowSourceStatus;
import web.common.core.simulation.SimulationClockSnapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminMarketIndexQueryServiceTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2027, 12, 23);
    private static final LocalDateTime INTRADAY_NOW = TRADE_DATE.atTime(15, 0);

    private JdbcTemplate jdbcTemplate;
    private SimulationClockService simulationClockService;

    @BeforeEach
    void setUp() {
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:admin_market_index_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        ));
        createSchema();
        seedContractAndLivePrices();
        simulationClockService = mock(SimulationClockService.class);
        when(simulationClockService.currentSnapshot()).thenReturn(clockAt(INTRADAY_NOW));
    }

    @Test
    void getMarketIndex_regularSession_usesCurrentPricesAndFixedContractShares() {
        var result = createService().getMarketIndex(7);

        assertThat(result.sourceStatus())
                .isEqualTo(AdminMarketFlowSourceStatus.LIVE_CURRENT_PRICE);
        assertThat(result.simulationTradeDate()).isEqualTo(TRADE_DATE);
        assertThat(result.constituentCount()).isEqualTo(2);
        assertThat(result.complete()).isTrue();
        assertThat(result.previousCloseValue()).isEqualByComparingTo("1000.0000");
        assertThat(result.currentValue()).isEqualByComparingTo("966.6667");
        assertThat(result.changeValue()).isEqualByComparingTo("-33.3333");
        assertThat(result.changeRate()).isEqualByComparingTo("-0.03333333");
        assertThat(result.contributions()).extracting("symbol")
                .containsExactly("TEST002", "TEST001");
    }

    @Test
    void getMarketIndex_postCloseBeforeDailySnapshot_usesFrozenCloseInsteadOfRolledPrice() {
        LocalDateTime postCloseNow = TRADE_DATE.atTime(22, 0);
        when(simulationClockService.currentSnapshot()).thenReturn(clockAt(postCloseNow));
        jdbcTemplate.update(
                "update stock_price set current_price = 120.00, previous_close = 120.00"
        );
        insertCloseRunAndCycle(10L, 10L, TRADE_DATE, "LEDGER_FROZEN");
        insertClosePrice(10L, 10L, "TEST001", "120.00", "100.00");
        insertClosePrice(10L, 10L, "TEST002", "80.00", "100.00");

        var result = createService().getMarketIndex(7);

        assertThat(result.sourceStatus())
                .isEqualTo(AdminMarketFlowSourceStatus.POST_CLOSE_FROZEN);
        assertThat(result.generatedAt()).isEqualTo(postCloseNow);
        assertThat(result.previousCloseValue()).isEqualByComparingTo("1000.0000");
        assertThat(result.currentValue()).isEqualByComparingTo("933.3333");
        assertThat(result.changeRate()).isEqualByComparingTo("-0.06666667");
    }

    @Test
    void getMarketIndex_completedDailySnapshot_takesPrecedenceAndProvidesHistory() {
        insertCloseRunAndCycle(10L, 10L, TRADE_DATE, "LEDGER_FROZEN");
        insertClosePrice(10L, 10L, "TEST001", "120.00", "100.00");
        insertClosePrice(10L, 10L, "TEST002", "80.00", "100.00");
        jdbcTemplate.update(
                "update stock_post_close_cycle set phase = 'REPORTS_AGGREGATED' where id = 10"
        );
        insertDailyPrice(10L, TRADE_DATE, "TEST001", "130.00", "100.00");
        insertDailyPrice(10L, TRADE_DATE, "TEST002", "70.00", "100.00");

        LocalDate historyDate = TRADE_DATE.minusDays(1);
        insertCloseRunAndCycle(9L, 9L, historyDate, "REPORTS_AGGREGATED");
        insertDailyPrice(9L, historyDate, "TEST001", "105.00", "100.00");
        insertDailyPrice(9L, historyDate, "TEST002", "95.00", "100.00");

        var result = createService().getMarketIndex(7);

        assertThat(result.sourceStatus())
                .isEqualTo(AdminMarketFlowSourceStatus.CLOSED_SNAPSHOT);
        assertThat(result.currentValue()).isEqualByComparingTo("900.0000");
        assertThat(result.history()).singleElement().satisfies(history -> {
            assertThat(history.simulationTradeDate()).isEqualTo(historyDate);
            assertThat(history.currentValue()).isEqualByComparingTo("983.3333");
            assertThat(history.complete()).isTrue();
        });
    }

    private AdminMarketIndexQueryService createService() {
        JdbcClient jdbcClient = JdbcClient.create(jdbcTemplate);
        return new AdminMarketIndexQueryService(
                jdbcClient,
                simulationClockService,
                new AdminMarketFlowPriceSourceResolver(jdbcClient)
        );
    }

    private void createSchema() {
        jdbcTemplate.execute("""
                create table stock_scaled_market_contract (
                    contract_version bigint primary key,
                    reference_market varchar(40) not null,
                    reference_date date not null,
                    effective_business_date date,
                    status varchar(20) not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_scaled_market_symbol_target (
                    contract_version bigint not null,
                    symbol varchar(20) not null,
                    target_issued_shares bigint not null,
                    target_market_capitalization decimal(24, 2) not null,
                    lifecycle_status varchar(20) not null,
                    primary key (contract_version, symbol)
                )
                """);
        jdbcTemplate.execute("""
                create table stock_order_book_instrument (
                    symbol varchar(20) primary key,
                    name varchar(100) not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_price (
                    symbol varchar(20) primary key,
                    current_price decimal(19, 2) not null,
                    previous_close decimal(19, 2) not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_market_close_run (
                    id bigint primary key,
                    symbol varchar(20),
                    business_date date not null,
                    status varchar(20) not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_post_close_cycle (
                    id bigint primary key,
                    business_date date not null,
                    close_run_id bigint,
                    scope_type varchar(20) not null,
                    scope_key varchar(120) not null,
                    cycle_kind varchar(20) not null,
                    phase varchar(60) not null,
                    status varchar(20) not null,
                    updated_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_close_price_snapshot (
                    id bigint generated by default as identity primary key,
                    close_cycle_id bigint not null,
                    close_run_id bigint not null,
                    symbol varchar(20) not null,
                    close_price decimal(19, 2) not null,
                    previous_close decimal(19, 2) not null,
                    snapshot_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table stock_order_book_daily_snapshot (
                    id bigint generated by default as identity primary key,
                    close_run_id bigint not null,
                    symbol varchar(20) not null,
                    simulation_trade_date date not null,
                    close_price decimal(19, 2) not null,
                    previous_close decimal(19, 2) not null,
                    snapshot_at timestamp not null
                )
                """);
    }

    private void seedContractAndLivePrices() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    effective_business_date, status
                ) values (1, 'KOSPI_COMMON', DATE '2026-07-30', ?, 'ACTIVE')
                """,
                TRADE_DATE.minusDays(30)
        );
        insertTarget("TEST001", 100L, "10000.00");
        insertTarget("TEST002", 200L, "20000.00");
        jdbcTemplate.update(
                "insert into stock_order_book_instrument(symbol, name) values ('TEST001', '테스트1')"
        );
        jdbcTemplate.update(
                "insert into stock_order_book_instrument(symbol, name) values ('TEST002', '테스트2')"
        );
        jdbcTemplate.update(
                "insert into stock_price(symbol, current_price, previous_close) values ('TEST001', 110.00, 100.00)"
        );
        jdbcTemplate.update(
                "insert into stock_price(symbol, current_price, previous_close) values ('TEST002', 90.00, 100.00)"
        );
    }

    private void insertTarget(String symbol, long shares, String referenceCapitalization) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol, target_issued_shares,
                    target_market_capitalization, lifecycle_status
                ) values (1, ?, ?, ?, 'MATURE')
                """,
                symbol,
                shares,
                new BigDecimal(referenceCapitalization)
        );
    }

    private void insertCloseRunAndCycle(
            long runId,
            long cycleId,
            LocalDate businessDate,
            String phase
    ) {
        jdbcTemplate.update(
                "insert into stock_market_close_run(id, symbol, business_date, status) values (?, null, ?, 'COMPLETED')",
                runId,
                businessDate
        );
        jdbcTemplate.update(
                """
                insert into stock_post_close_cycle(
                    id, business_date, close_run_id, scope_type, scope_key,
                    cycle_kind, phase, status, updated_at
                ) values (?, ?, ?, 'FULL_MARKET', 'ALL', 'TRADING', ?, 'PENDING', ?)
                """,
                cycleId,
                businessDate,
                runId,
                phase,
                businessDate.atTime(18, 0)
        );
    }

    private void insertClosePrice(
            long cycleId,
            long runId,
            String symbol,
            String closePrice,
            String previousClose
    ) {
        jdbcTemplate.update(
                """
                insert into stock_close_price_snapshot(
                    close_cycle_id, close_run_id, symbol,
                    close_price, previous_close, snapshot_at
                ) values (?, ?, ?, ?, ?, ?)
                """,
                cycleId,
                runId,
                symbol,
                new BigDecimal(closePrice),
                new BigDecimal(previousClose),
                TRADE_DATE.atTime(18, 0)
        );
    }

    private void insertDailyPrice(
            long runId,
            LocalDate businessDate,
            String symbol,
            String closePrice,
            String previousClose
    ) {
        jdbcTemplate.update(
                """
                insert into stock_order_book_daily_snapshot(
                    close_run_id, symbol, simulation_trade_date,
                    close_price, previous_close, snapshot_at
                ) values (?, ?, ?, ?, ?, ?)
                """,
                runId,
                symbol,
                businessDate,
                new BigDecimal(closePrice),
                new BigDecimal(previousClose),
                businessDate.atTime(18, 5)
        );
    }

    private SimulationClockSnapshot clockAt(LocalDateTime simulationNow) {
        return new SimulationClockSnapshot(
                simulationNow.toLocalDate(),
                simulationNow,
                simulationNow.toLocalDate().atStartOfDay(),
                simulationNow,
                simulationNow.toLocalDate().atStartOfDay(),
                7200,
                true,
                false,
                0L,
                simulationNow.minusMinutes(1),
                simulationNow
        );
    }
}

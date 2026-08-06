package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketOverviewResponse;

import static org.assertj.core.api.Assertions.assertThat;

class ScaledMarketContractQueryServiceTest {

    private static final LocalDate ACTIVE_DATE = LocalDate.of(2027, 2, 10);
    private static final LocalDate COMPLETED_DATE = ACTIVE_DATE.minusDays(1);
    private static final LocalDateTime COMPLETED_AT = COMPLETED_DATE.atTime(18, 5);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketContractQueryService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_overview_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl()))
                .execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        service = new ScaledMarketContractQueryService(JdbcClient.create(dataSource));
        seedBusinessState();
        seedCompletedMarket();
        seedActiveContract();
    }

    @Test
    void getOverview_activeContractAndLatestCompletedMarket_reconcilesSeparately() {
        ScaledMarketOverviewResponse result = service.getOverview();

        assertThat(result.activeBusinessDate()).isEqualTo(ACTIVE_DATE);
        assertThat(result.observedMarket().businessDate()).isEqualTo(COMPLETED_DATE);
        assertThat(result.observedMarket().symbolCount()).isEqualTo(2);
        assertThat(result.observedMarket().issuedShares()).isEqualTo(300L);
        assertThat(result.observedMarket().tradableShares()).isEqualTo(240L);
        assertThat(result.observedMarket().marketCapitalization())
                .isEqualByComparingTo("33000.00");
        assertThat(result.observedMarket().dailyVolume()).isEqualTo(30L);
        assertThat(result.observedMarket().dailyTurnover())
                .isEqualByComparingTo("3200.00");
        assertThat(result.marketIndex()).satisfies(index -> {
            assertThat(index.name()).isEqualTo("ZEROQ 전체 장 지수");
            assertThat(index.constituentCount()).isEqualTo(2);
            assertThat(index.expectedConstituentCount()).isEqualTo(2);
            assertThat(index.complete()).isTrue();
            assertThat(index.baseValue()).isEqualByComparingTo("1000.0000");
            assertThat(index.previousCloseValue()).isEqualByComparingTo("1000.0000");
            assertThat(index.currentValue()).isEqualByComparingTo("1090.0000");
            assertThat(index.changeValue()).isEqualByComparingTo("90.0000");
            assertThat(index.changeRate()).isEqualByComparingTo("0.09000000");
        });
        assertThat(result.activeContract().targetIssuedShares()).isEqualTo(1_000L);
        assertThat(result.activeContract().targetDailyVolume()).isEqualTo(100L);
        assertThat(result.activeContract().population().engineParticipantCount())
                .isEqualTo(2);
        assertThat(result.activeContract().population().representedParticipantCount())
                .isEqualTo(200L);
        assertThat(result.activeContract().symbolTargets())
                .extracting(ScaledMarketOverviewResponse.SymbolTarget::symbol)
                .containsExactly("TEST001", "TEST002");
        assertThat(result.activeContract().reconciliation().reconciled()).isTrue();
        assertThat(result.draftContracts()).isEmpty();
        assertThat(result.scheduledContracts()).isEmpty();
    }

    @Test
    void getOverview_draftContract_exposesIncompletePlanWithoutActivatingIt() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    reference_market, reference_date, market_scale_rate,
                    target_mature_symbol_count, target_issued_shares,
                    target_market_capitalization, target_daily_volume,
                    target_daily_turnover_lower, target_daily_turnover_upper,
                    effective_business_date, status, change_reason,
                    created_by, created_at
                ) values (
                    'KOSPI_COMMON', DATE '2026-07-30', 0.01000000,
                    8, 1000, 100000.00, 100, 5000.00, 7000.00,
                    null, 'DRAFT', 'draft test', 'TEST', ?
                )
                """,
                COMPLETED_AT
        );

        ScaledMarketOverviewResponse result = service.getOverview();

        assertThat(result.draftContracts()).singleElement().satisfies(contract -> {
            assertThat(contract.status()).isEqualTo("DRAFT");
            assertThat(contract.effectiveBusinessDate()).isNull();
            assertThat(contract.reconciliation().reconciled()).isFalse();
        });
    }

    @Test
    void getOverview_incompleteScheduledContract_exposesFailedReconciliation() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    reference_market, reference_date, market_scale_rate,
                    target_mature_symbol_count, target_issued_shares,
                    target_market_capitalization, target_daily_volume,
                    target_daily_turnover_lower, target_daily_turnover_upper,
                    effective_business_date,
                    share_rebase_plan_id, price_capital_rebase_plan_id,
                    status, change_reason, created_by, created_at,
                    schedule_reason, scheduled_by, scheduled_at
                ) values (
                    'KOSPI_COMMON', DATE '2026-07-30', 0.01000000,
                    2, 1000, 100000.00, 100, 5000.00, 7000.00,
                    ?, 81, 82,
                    'SCHEDULED', 'scheduled test', 'TEST', ?,
                    'scheduled overview test', 'TEST', ?
                )
                """,
                ACTIVE_DATE.plusDays(1),
                COMPLETED_AT,
                COMPLETED_AT
        );

        ScaledMarketOverviewResponse result = service.getOverview();

        assertThat(result.scheduledContracts()).singleElement().satisfies(contract -> {
            assertThat(contract.status()).isEqualTo("SCHEDULED");
            assertThat(contract.reconciliation().targetRowCount()).isZero();
            assertThat(contract.reconciliation().populationContractPresent()).isFalse();
            assertThat(contract.reconciliation().reconciled()).isFalse();
        });
    }

    private void seedBusinessState() {
        jdbcTemplate.update(
                """
                insert into stock_market_business_state(
                    state_id, active_business_date, preparing_business_date,
                    raw_simulation_date, version, created_at, updated_at
                ) values (
                    'DEFAULT', ?, ?, ?, 1, ?, ?
                )
                """,
                ACTIVE_DATE,
                ACTIVE_DATE.plusDays(1),
                ACTIVE_DATE,
                COMPLETED_AT,
                COMPLETED_AT
        );
    }

    private void seedCompletedMarket() {
        jdbcTemplate.update(
                """
                insert into stock_market_close_run(
                    symbol, business_date, closed_at, status,
                    created_at, completed_at
                ) values (
                    null, ?, ?, 'COMPLETED', ?, ?
                )
                """,
                COMPLETED_DATE,
                COMPLETED_AT.minusMinutes(5),
                COMPLETED_AT.minusMinutes(5),
                COMPLETED_AT
        );
        long closeRunId = jdbcTemplate.queryForObject(
                "select max(id) from stock_market_close_run",
                Long.class
        );
        seedObservedSymbol(closeRunId, "TEST001", 100L, 80L, "100.00", 10L, "1000.00");
        seedObservedSymbol(closeRunId, "TEST002", 200L, 160L, "115.00", 20L, "2200.00");
    }

    private void seedObservedSymbol(
            long closeRunId,
            String symbol,
            long issuedShares,
            long tradableShares,
            String closePrice,
            long dailyVolume,
            String turnover
    ) {
        jdbcTemplate.update(
                """
                insert into stock_order_book_daily_snapshot(
                    close_run_id, symbol, simulation_trade_date,
                    snapshot_at, name, market, enabled,
                    market_enabled, market_status,
                    issued_shares, tradable_shares,
                    initial_price, tick_size, price_limit_rate,
                    close_price, previous_close, turnover_amount,
                    execution_quantity, buy_quantity, created_at
                ) values (
                    ?, ?, ?, ?, ?, 'KOSPI', true,
                    true, 'CLOSED', ?, ?,
                    100.00, 1.00, 30.00,
                    ?, 100.00, ?, ?, ?, ?
                )
                """,
                closeRunId,
                symbol,
                COMPLETED_DATE,
                COMPLETED_AT,
                symbol,
                issuedShares,
                tradableShares,
                new BigDecimal(closePrice),
                new BigDecimal(turnover),
                dailyVolume,
                dailyVolume,
                COMPLETED_AT
        );
    }

    private void seedActiveContract() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares, target_market_capitalization,
                    target_daily_volume, target_daily_turnover_lower,
                    target_daily_turnover_upper, effective_business_date,
                    share_rebase_plan_id, price_capital_rebase_plan_id,
                    status, change_reason, created_by, created_at,
                    schedule_reason, scheduled_by, scheduled_at,
                    activated_at
                ) values (
                    1, 'KOSPI_COMMON', DATE '2026-07-30',
                    0.01000000, 2, 1000, 100000.00,
                    100, 5000.00, 7000.00, ?,
                    71, 72,
                    'ACTIVE', 'active test', 'TEST', ?,
                    'active overview test', 'TEST', ?, ?
                )
                """,
                ACTIVE_DATE,
                COMPLETED_AT,
                COMPLETED_AT,
                COMPLETED_AT
        );
        seedTarget("TEST001", "0.40000000", 400L, "0.40000000", "40000.00", 40L);
        seedTarget("TEST002", "0.60000000", 600L, "0.60000000", "60000.00", 60L);
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_population_contract(
                    contract_version, engine_participant_count,
                    represented_participant_count, population_weight,
                    target_auto_participant_aum,
                    target_auto_participant_aum_rate, capital_basis,
                    created_at, updated_at
                ) values (
                    1, 2, 200, 100.0000, 36000.00, 0.36000000,
                    'PRESERVE_BASELINE_AUM_RATE', ?, ?
                )
                """,
                COMPLETED_AT,
                COMPLETED_AT
        );
    }

    private void seedTarget(
            String symbol,
            String issuedWeight,
            long issuedShares,
            String capWeight,
            String marketCap,
            long dailyVolume
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol, target_issued_share_weight,
                    target_market_cap_weight, target_issued_shares,
                    target_tradable_shares, target_reference_price,
                    target_market_capitalization, target_daily_volume,
                    distributed_tradable_share_rate, lifecycle_status,
                    activation_business_date, created_at, updated_at
                ) values (
                    1, ?, ?, ?, ?, ?, 100.00, ?, ?,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                symbol,
                new BigDecimal(issuedWeight),
                new BigDecimal(capWeight),
                issuedShares,
                issuedShares,
                new BigDecimal(marketCap),
                dailyVolume,
                ACTIVE_DATE,
                COMPLETED_AT,
                COMPLETED_AT
        );
    }

    private Path batchH2Ddl() {
        Path workingDirectory = Path.of(System.getProperty("user.dir"));
        Path moduleRelative = workingDirectory
                .resolve("../stock-batch-service/src/main/resources/db/ddl/stock_h2.sql")
                .normalize();
        if (Files.isRegularFile(moduleRelative)) {
            return moduleRelative;
        }
        Path rootRelative = workingDirectory
                .resolve("stock-batch-service/src/main/resources/db/ddl/stock_h2.sql")
                .normalize();
        assertThat(rootRelative).isRegularFile();
        return rootRelative;
    }
}

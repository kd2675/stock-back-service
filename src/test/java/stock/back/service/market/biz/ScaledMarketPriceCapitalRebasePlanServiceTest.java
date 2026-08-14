package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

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
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketPriceCapitalRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebaseScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketPriceCapitalRebasePlanServiceTest {

    private static final long CONTRACT_VERSION = 51L;
    private static final long CLOSE_RUN_ID = 259L;
    private static final LocalDate BASELINE_DATE =
            LocalDate.of(2027, 2, 9);
    private static final LocalDate ACTIVE_DATE =
            BASELINE_DATE.plusDays(1);
    private static final LocalDate PREPARING_DATE =
            ACTIVE_DATE.plusDays(1);
    private static final LocalDateTime NOW =
            ACTIVE_DATE.atTime(8, 30);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketPriceCapitalRebasePlanService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_price_capital_"
                        + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;"
                        + "DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(
                new FileSystemResource(batchH2Ddl())
        ).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        SimulationClockService simulationClockService =
                org.mockito.Mockito.mock(SimulationClockService.class);
        when(simulationClockService.currentSnapshot()).thenReturn(
                new SimulationClockSnapshot(
                        ACTIVE_DATE,
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        7_200,
                        true,
                        false,
                        0L,
                        null,
                        null
                )
        );
        service = new ScaledMarketPriceCapitalRebasePlanService(
                jdbcTemplate,
                simulationClockService,
                new MarketLedgerFreezeGuard(jdbcTemplate)
        );
        seedBusinessState();
        seedBaseline();
        seedContract();
        seedAccount(
                1001L,
                "AUTO_PARTICIPANT",
                "100.00"
        );
        seedAccount(
                1002L,
                "MANUAL_PARTICIPANT",
                "50.00"
        );
        seedAccount(
                1003L,
                "SYSTEM_CUSTODY",
                "50.00"
        );
        seedInstrument("OLD001", 5L, "100.00");
        seedInstrument("NEW002", 4L, "200.00");
        seedHolding(1001L, "OLD001", 3L, "90.00");
        seedHolding(1002L, "OLD001", 2L, "110.00");
        seedHolding(1003L, "NEW002", 4L, "200.00");
        seedBaselineAccount(
                1001L,
                "AUTO_PARTICIPANT",
                "100.00",
                "300.00"
        );
        seedBaselineAccount(
                1002L,
                "MANUAL_PARTICIPANT",
                "50.00",
                "200.00"
        );
        seedAppliedSharePlan();
    }

    @Test
    void createDraft_priceAndCohortCapital_persistsReconciledPlan() {
        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketPriceCapitalRebasePlanRequest(
                        "rebase prices and derived purchasing power"
                ),
                "admin-user"
        );

        assertThat(plan.rebaseStage()).isEqualTo("PRICE_CAPITAL");
        assertThat(plan.status()).isEqualTo("DRAFT");
        assertThat(plan.targetNumericValue())
                .isEqualByComparingTo("244.44444444");
        assertThat(plan.symbolPlanCount()).isEqualTo(2);
        assertThat(plan.holdingPlanCount()).isEqualTo(3L);
        assertThat(plan.accountPlanCount()).isEqualTo(4L);
        assertThat(plan.sourceMarketCapitalization())
                .isEqualByComparingTo("1300.00");
        assertThat(plan.targetMarketCapitalization())
                .isEqualByComparingTo("2200.00");
        assertThat(plan.sourceCash()).isEqualByComparingTo("200.00");
        assertThat(plan.targetCash()).isEqualByComparingTo("1910.00");
        assertThat(plan.cashDelta()).isEqualByComparingTo("1710.00");
        assertThat(plan.targetMarketCapitalizationReconciled()).isTrue();
        assertThat(plan.targetCashReconciled()).isTrue();
        assertThat(jdbcTemplate.queryForMap(
                """
                select
                    max(case when account_id = 1001
                        then target_cash_balance end) as auto_cash,
                    max(case when account_id = 1002
                        then target_cash_balance end) as manual_cash,
                    max(case when account_id = 1003
                        then target_cash_balance end) as custody_cash
                  from stock_scaled_market_rebase_account_plan
                 where plan_id = ?
                """,
                plan.planId()
        ))
                .containsEntry("auto_cash", new BigDecimal("1160.00"))
                .containsEntry("manual_cash", new BigDecimal("700.00"))
                .containsEntry("custody_cash", new BigDecimal("50.00"));
        assertThat(jdbcTemplate.queryForObject(
                """
                select target_average_price
                  from stock_scaled_market_rebase_holding_plan
                 where plan_id = ?
                   and account_id = 1001
                   and symbol = 'OLD001'
                """,
                BigDecimal.class,
                plan.planId()
        )).isEqualByComparingTo("180.00");
    }

    @Test
    void createDraft_nonSettlementLiquidityProvider_preservesBaselineAumRate() {
        seedAccount(
                1004L,
                "LIQUIDITY_PROVIDER",
                "100.00"
        );
        seedBaselineAccount(
                1004L,
                "LIQUIDITY_PROVIDER",
                "100.00",
                "0.00",
                false
        );

        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketPriceCapitalRebasePlanRequest(
                        "include LP baseline capital"
                ),
                "admin-user"
        );

        var liquidityProvider = plan.cohorts().stream()
                .filter(cohort -> "LIQUIDITY_PROVIDER".equals(
                        cohort.participantCategory()
                ))
                .findFirst()
                .orElseThrow();
        assertThat(liquidityProvider.baselineAum())
                .isEqualByComparingTo("100.00");
        assertThat(liquidityProvider.targetAum())
                .isEqualByComparingTo("440.00");
        assertThat(liquidityProvider.targetCash())
                .isEqualByComparingTo("440.00");
    }

    @Test
    void schedule_unchangedSources_schedulesPreparedBusinessDate() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketPriceCapitalRebasePlanRequest(
                        "price-capital draft"
                ),
                "admin-user"
        );

        var scheduled = service.schedule(
                draft.planId(),
                new ScaledMarketPriceCapitalRebaseScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "schedule-admin"
        );

        assertThat(scheduled.status()).isEqualTo("SCHEDULED");
        assertThat(scheduled.effectiveBusinessDate())
                .isEqualTo(PREPARING_DATE);
        assertThat(scheduled.scheduledBy())
                .isEqualTo("schedule-admin");
    }

    @Test
    void schedule_cashChangedAfterDraft_rejectsStaleSource() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketPriceCapitalRebasePlanRequest(
                        "price-capital draft"
                ),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_account
                   set cash_balance = 101.00
                 where id = 1001
                """
        );

        assertThatThrownBy(() -> service.schedule(
                draft.planId(),
                new ScaledMarketPriceCapitalRebaseScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "schedule-admin"
        )).hasMessageContaining(
                "account source changed before scheduling"
        );
    }

    @Test
    void createDraft_activeContract_usesLatestCompletedMarketClose() {
        long activeCloseRunId = CLOSE_RUN_ID + 1L;
        jdbcTemplate.update(
                "update stock_account set cash_balance = 500.00 where id = 1002"
        );
        seedActiveClose(activeCloseRunId);
        activateContract();

        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketPriceCapitalRebasePlanRequest(
                        "rebase active contract capital"
                ),
                "admin-user"
        );

        assertThat(plan.sourceCloseRunId()).isEqualTo(activeCloseRunId);
        assertThat(plan.sourceBusinessDate()).isEqualTo(ACTIVE_DATE);
        var manual = plan.cohorts().stream()
                .filter(cohort -> "MANUAL_PARTICIPANT".equals(
                        cohort.participantCategory()
                ))
                .findFirst()
                .orElseThrow();
        assertThat(manual.capitalBasis())
                .isEqualTo("PRESERVE_BASELINE_AUM");
        assertThat(manual.baselineAum()).isEqualByComparingTo("700.00");
        assertThat(manual.targetAum()).isEqualByComparingTo("700.00");
        assertThat(manual.targetCash()).isEqualByComparingTo("300.00");
    }

    private void seedBusinessState() {
        jdbcTemplate.update(
                """
                insert into stock_market_business_state(
                    state_id, active_business_date,
                    preparing_business_date, raw_simulation_date,
                    version, created_at, updated_at
                ) values (
                    'DEFAULT', ?, ?, ?, 7, ?, ?
                )
                """,
                ACTIVE_DATE,
                PREPARING_DATE,
                ACTIVE_DATE,
                NOW,
                NOW
        );
    }

    private void seedBaseline() {
        jdbcTemplate.update(
                """
                insert into stock_market_close_run(
                    id, symbol, business_date, closed_at, status,
                    created_at, completed_at
                ) values (
                    ?, null, ?, ?, 'COMPLETED', ?, ?
                )
                """,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                BASELINE_DATE.atTime(18, 0),
                BASELINE_DATE.atTime(18, 0),
                BASELINE_DATE.atTime(18, 5)
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_daily_snapshot(
                    close_run_id, symbol, simulation_trade_date,
                    snapshot_at, name, market, enabled,
                    market_enabled, market_status,
                    issued_shares, tradable_shares,
                    initial_price, tick_size, price_limit_rate,
                    close_price, previous_close, turnover_amount,
                    buy_quantity, holder_count, holding_quantity,
                    created_at
                ) values (
                    ?, 'OLD001', ?, ?, 'OLD001', 'KOSPI', true,
                    true, 'CLOSED',
                    5, 5, 100.00, 1.00, 30.00,
                    100.00, 100.00, 500.00,
                    5, 2, 5, ?
                )
                """,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                BASELINE_DATE.atTime(18, 5),
                BASELINE_DATE.atTime(18, 5)
        );
    }

    private void seedContract() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    baseline_close_run_id, baseline_business_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares, target_market_capitalization,
                    target_daily_volume, target_daily_turnover_lower,
                    target_daily_turnover_upper,
                    effective_business_date, status,
                    change_reason, created_by, created_at
                ) values (
                    ?, 'KOSPI_COMMON', DATE '2026-07-30',
                    ?, ?, 0.01000000, 2,
                    9, 2200.00, 9, 500.00, 700.00,
                    null, 'DRAFT',
                    'test price-capital rebase', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                NOW
        );
        seedTarget(
                "OLD001",
                "0.55555556",
                "0.45454545",
                5L,
                "200.00",
                "1000.00"
        );
        seedTarget(
                "NEW002",
                "0.44444444",
                "0.54545455",
                4L,
                "300.00",
                "1200.00"
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_population_contract(
                    contract_version, engine_participant_count,
                    target_auto_submitted_order_count,
                    target_auto_participant_aum,
                    target_auto_participant_aum_rate,
                    capital_basis, created_at, updated_at
                ) values (
                    ?, 1, 16,
                    1760.00, 0.80000000,
                    'PRESERVE_BASELINE_AUM_RATE', ?, ?
                )
                """,
                CONTRACT_VERSION,
                NOW,
                NOW
        );
    }

    private void seedTarget(
            String symbol,
            String issuedWeight,
            String capWeight,
            long shares,
            String price,
            String marketCap
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol,
                    target_issued_share_weight,
                    target_market_cap_weight,
                    target_issued_shares, target_tradable_shares,
                    target_reference_price,
                    target_market_capitalization,
                    target_daily_volume,
                    distributed_tradable_share_rate,
                    lifecycle_status, activation_business_date,
                    created_at, updated_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                symbol,
                new BigDecimal(issuedWeight),
                new BigDecimal(capWeight),
                shares,
                shares,
                new BigDecimal(price),
                new BigDecimal(marketCap),
                shares,
                BASELINE_DATE,
                NOW,
                NOW
        );
    }

    private void seedAccount(
            long accountId,
            String category,
            String cash
    ) {
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status,
                    participant_category, cash_balance,
                    created_at, updated_at
                ) values (
                    ?, ?, ?, 'ACTIVE', ?, ?, ?, ?
                )
                """,
                accountId,
                "test-user-" + accountId,
                "TEST-" + accountId,
                category,
                new BigDecimal(cash),
                NOW,
                NOW
        );
    }

    private void seedInstrument(
            String symbol,
            long shares,
            String price
    ) {
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares, tick_size,
                    price_limit_rate, enabled, created_at, updated_at
                ) values (
                    ?, ?, 'KOSPI', ?, ?, ?, 1.00,
                    30.00, true, ?, ?
                )
                """,
                symbol,
                symbol,
                new BigDecimal(price),
                shares,
                shares,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_price(
                    symbol, current_price, previous_close,
                    price_time, provider
                ) values (?, ?, ?, ?, 'TEST')
                """,
                symbol,
                new BigDecimal(price),
                new BigDecimal(price),
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_market_config(
                    symbol, enabled, market_status, updated_at
                ) values (?, false, 'CLOSED', ?)
                """,
                symbol,
                NOW
        );
    }

    private void seedHolding(
            long accountId,
            String symbol,
            long quantity,
            String averagePrice
    ) {
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (?, ?, ?, 0, ?, ?)
                """,
                accountId,
                symbol,
                quantity,
                new BigDecimal(averagePrice),
                NOW
        );
    }

    private void seedBaselineAccount(
            long accountId,
            String category,
            String cash,
            String holdingValue
    ) {
        seedBaselineAccount(
                accountId,
                category,
                cash,
                holdingValue,
                true
        );
    }

    private void seedBaselineAccount(
            long accountId,
            String category,
            String cash,
            String holdingValue,
            boolean settlementTarget
    ) {
        jdbcTemplate.update(
                """
                insert into stock_close_account_snapshot(
                    close_cycle_id, close_run_id, account_id,
                    account_status, participant_category,
                    settlement_target, pre_cancel_cash,
                    post_cancel_cash, holding_market_value,
                    reconciliation_status, snapshot_at, created_at
                ) values (
                    91, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?,
                    'MATCHED', ?, ?
                )
                """,
                CLOSE_RUN_ID,
                accountId,
                category,
                settlementTarget,
                new BigDecimal(cash),
                new BigDecimal(cash),
                new BigDecimal(holdingValue),
                BASELINE_DATE.atTime(18, 5),
                BASELINE_DATE.atTime(18, 5)
        );
    }

    private void seedAppliedSharePlan() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_plan(
                    plan_id, contract_version, rebase_stage,
                    source_close_run_id, source_business_date,
                    source_state_version, effective_business_date,
                    status, target_numeric_value, target_numeric_unit,
                    change_reason, created_by, created_at,
                    scheduled_at, scheduled_by, applied_at
                ) values (
                    71, ?, 'SHARE_STRUCTURE',
                    ?, ?, 7, ?,
                    'APPLIED', 9, 'SHARES',
                    'test applied share plan', 'TEST', ?,
                    ?, 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                ACTIVE_DATE,
                BASELINE_DATE.atTime(19, 0),
                BASELINE_DATE.atTime(19, 0),
                ACTIVE_DATE.atTime(8, 0)
        );
    }

    private void seedActiveClose(long closeRunId) {
        jdbcTemplate.update(
                """
                insert into stock_market_close_run(
                    id, symbol, business_date, closed_at, status,
                    created_at, completed_at
                ) values (
                    ?, null, ?, ?, 'COMPLETED', ?, ?
                )
                """,
                closeRunId,
                ACTIVE_DATE,
                ACTIVE_DATE.atTime(18, 0),
                ACTIVE_DATE.atTime(18, 0),
                ACTIVE_DATE.atTime(18, 5)
        );
        seedActiveDailySnapshot(
                closeRunId,
                "OLD001",
                5L,
                "100.00"
        );
        seedActiveDailySnapshot(
                closeRunId,
                "NEW002",
                4L,
                "200.00"
        );
        seedBaselineAccount(
                closeRunId,
                ACTIVE_DATE,
                1001L,
                "AUTO_PARTICIPANT",
                "100.00",
                "300.00"
        );
        seedBaselineAccount(
                closeRunId,
                ACTIVE_DATE,
                1002L,
                "MANUAL_PARTICIPANT",
                "500.00",
                "200.00"
        );
    }

    private void seedActiveDailySnapshot(
            long closeRunId,
            String symbol,
            long shares,
            String closePrice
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
                    buy_quantity, holder_count, holding_quantity,
                    created_at
                ) values (
                    ?, ?, ?, ?, ?, 'KOSPI', true,
                    true, 'CLOSED',
                    ?, ?, ?, 1.00, 30.00,
                    ?, ?, 0.00,
                    0, 1, ?, ?
                )
                """,
                closeRunId,
                symbol,
                ACTIVE_DATE,
                ACTIVE_DATE.atTime(18, 5),
                symbol,
                shares,
                shares,
                new BigDecimal(closePrice),
                new BigDecimal(closePrice),
                new BigDecimal(closePrice),
                shares,
                ACTIVE_DATE.atTime(18, 5)
        );
    }

    private void seedBaselineAccount(
            long closeRunId,
            LocalDate businessDate,
            long accountId,
            String category,
            String cash,
            String holdingValue
    ) {
        jdbcTemplate.update(
                """
                insert into stock_close_account_snapshot(
                    close_cycle_id, close_run_id, account_id,
                    account_status, participant_category,
                    settlement_target, pre_cancel_cash,
                    post_cancel_cash, holding_market_value,
                    reconciliation_status, snapshot_at, created_at
                ) values (
                    92, ?, ?, 'ACTIVE', ?, true, ?, ?, ?,
                    'MATCHED', ?, ?
                )
                """,
                closeRunId,
                accountId,
                category,
                new BigDecimal(cash),
                new BigDecimal(cash),
                new BigDecimal(holdingValue),
                businessDate.atTime(18, 5),
                businessDate.atTime(18, 5)
        );
    }

    private void activateContract() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_contract
                   set effective_business_date = ?,
                       share_rebase_plan_id = 71,
                       price_capital_rebase_plan_id = 72,
                       role_capacity_plan_id = 73,
                       status = 'ACTIVE',
                       schedule_reason = 'test activation',
                       scheduled_by = 'TEST',
                       scheduled_at = ?,
                       activated_at = ?
                 where contract_version = ?
                """,
                ACTIVE_DATE,
                BASELINE_DATE.atTime(19, 0),
                ACTIVE_DATE.atStartOfDay(),
                CONTRACT_VERSION
        );
    }

    private Path batchH2Ddl() {
        Path workingDirectory = Path.of(System.getProperty("user.dir"));
        Path moduleRelative = workingDirectory
                .resolve(
                        "../stock-batch-service/src/main/resources/db/ddl/"
                                + "stock_h2.sql"
                )
                .normalize();
        if (Files.isRegularFile(moduleRelative)) {
            return moduleRelative;
        }
        return workingDirectory
                .resolve(
                        "stock-batch-service/src/main/resources/db/ddl/"
                                + "stock_h2.sql"
                )
                .normalize();
    }
}

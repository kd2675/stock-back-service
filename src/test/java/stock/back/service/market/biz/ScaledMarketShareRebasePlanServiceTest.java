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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketShareRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketShareRebaseScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketShareRebasePlanServiceTest {

    private static final long CONTRACT_VERSION = 51L;
    private static final long CLOSE_RUN_ID = 259L;
    private static final LocalDate BASELINE_DATE = LocalDate.of(2027, 2, 9);
    private static final LocalDate ACTIVE_DATE = BASELINE_DATE.plusDays(1);
    private static final LocalDateTime NOW = ACTIVE_DATE.atTime(8, 30);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketShareRebasePlanService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_share_rebase_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl()))
                .execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        ScaledMarketRebasePreviewService previewService =
                new ScaledMarketRebasePreviewService(JdbcClient.create(dataSource));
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
        service = new ScaledMarketShareRebasePlanService(
                jdbcTemplate,
                previewService,
                simulationClockService,
                new MarketLedgerFreezeGuard(jdbcTemplate)
        );
        seedBusinessState();
        seedBaseline();
        seedContract();
        seedInstrument("OLD001", 5L, 5L, "100.00");
        seedInstrument("NEW002", 2L, 2L, "200.00");
        seedHolding(1001L, "OLD001", 3L, "100.00");
        seedHolding(1002L, "OLD001", 2L, "100.00");
        seedHolding(1003L, "NEW002", 2L, "200.00");
        seedBaselineAccount(
                1001L,
                "MANUAL_PARTICIPANT",
                "1000.00",
                "300.00"
        );
        seedBaselineAccount(
                1002L,
                "MANUAL_PARTICIPANT",
                "1000.00",
                "200.00"
        );
    }

    @Test
    void createDraft_existingAndNewSymbols_persistsExactLargestRemainderPlan() {
        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest(
                        "expand existing symbols before price rebase"
                ),
                "admin-user"
        );

        assertThat(plan.rebaseStage()).isEqualTo("SHARE_STRUCTURE");
        assertThat(plan.status()).isEqualTo("DRAFT");
        assertThat(plan.sourceCloseRunId()).isEqualTo(CLOSE_RUN_ID);
        assertThat(plan.sourceStateVersion()).isEqualTo(7L);
        assertThat(plan.targetNumericValue()).isEqualByComparingTo("16");
        assertThat(plan.symbolPlanCount()).isEqualTo(2);
        assertThat(plan.holdingPlanCount()).isEqualTo(3L);
        assertThat(plan.sourceHoldingQuantity()).isEqualTo(7L);
        assertThat(plan.targetHoldingQuantity()).isEqualTo(16L);
        assertThat(plan.targetHoldingQuantityReconciled()).isTrue();
        assertThat(plan.capitalCapacityPlanCount()).isEqualTo(2L);
        assertThat(plan.projectedTargetAum())
                .isEqualByComparingTo("10000.00");
        assertThat(plan.projectedTargetHoldingMarketValue())
                .isEqualByComparingTo("2000.00");
        assertThat(plan.projectedCashHeadroom())
                .isEqualByComparingTo("8000.00");
        assertThat(plan.projectedCapitalCapacityReconciled()).isTrue();
        assertThat(jdbcTemplate.queryForMap(
                """
                select
                    max(case when account_id = 1001 then target_quantity end)
                        as first_target,
                    max(case when account_id = 1002 then target_quantity end)
                        as second_target,
                    max(case when account_id = 1003 then target_quantity end)
                        as new_listing_target
                  from stock_scaled_market_rebase_holding_plan
                 where plan_id = ?
                """,
                plan.planId()
        ))
                .containsEntry("first_target", 7L)
                .containsEntry("second_target", 5L)
                .containsEntry("new_listing_target", 4L);
    }

    @Test
    void createDraft_existingOpenPlan_rejectsDuplicateSourceSnapshot() {
        service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest("first draft"),
                "admin-user"
        );

        assertThatThrownBy(() -> service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest("duplicate draft"),
                "admin-user"
        )).hasMessageContaining("open share-rebase plan already exists");
    }

    @Test
    void schedule_unchangedSourceSnapshot_schedulesPreparedBusinessDate() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest("first draft"),
                "admin-user"
        );

        var scheduled = service.schedule(
                draft.planId(),
                new ScaledMarketShareRebaseScheduleRequest(
                        ACTIVE_DATE.plusDays(1),
                        7L
                ),
                "schedule-admin"
        );

        assertThat(scheduled.status()).isEqualTo("SCHEDULED");
        assertThat(scheduled.effectiveBusinessDate())
                .isEqualTo(ACTIVE_DATE.plusDays(1));
        assertThat(scheduled.scheduledAt()).isEqualTo(NOW);
        assertThat(scheduled.scheduledBy()).isEqualTo("schedule-admin");
    }

    @Test
    void schedule_holdingChangedAfterDraft_rejectsStaleSnapshot() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest("first draft"),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 4
                 where account_id = 1001
                   and symbol = 'OLD001'
                """
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 1
                 where account_id = 1002
                   and symbol = 'OLD001'
                """
        );

        assertThatThrownBy(() -> service.schedule(
                draft.planId(),
                new ScaledMarketShareRebaseScheduleRequest(
                        ACTIVE_DATE.plusDays(1),
                        7L
                ),
                "schedule-admin"
        )).hasMessageContaining(
                "holding snapshot changed before scheduling"
        );
    }

    @Test
    void createDraft_projectedAutoHoldingExceedsAum_rejectsBeforePersisting() {
        jdbcTemplate.update(
                """
                update stock_account
                   set participant_category = 'AUTO_PARTICIPANT'
                 where id = 1001
                """
        );
        jdbcTemplate.update(
                """
                update stock_close_account_snapshot
                   set participant_category = 'AUTO_PARTICIPANT'
                 where close_run_id = ?
                   and account_id = 1001
                """,
                CLOSE_RUN_ID
        );
        jdbcTemplate.update(
                """
                update stock_auto_participant_population_contract
                   set target_auto_participant_aum = 600.00,
                       target_auto_participant_aum_rate = 0.30000000
                 where contract_version = ?
                """,
                CONTRACT_VERSION
        );

        assertThatThrownBy(() -> service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketShareRebasePlanRequest(
                        "reject economically impossible allocation"
                ),
                "admin-user"
        ))
                .hasMessageContaining(
                        "Projected holdings exceed cohort target AUM"
                )
                .hasMessageContaining("shortfall=100.00");
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_scaled_market_rebase_plan
                 where rebase_stage = 'SHARE_STRUCTURE'
                """,
                Long.class
        )).isZero();
    }

    private void seedBusinessState() {
        jdbcTemplate.update(
                """
                insert into stock_market_business_state(
                    state_id, active_business_date, preparing_business_date,
                    raw_simulation_date, version, created_at, updated_at
                ) values (
                    'DEFAULT', ?, ?, ?, 7, ?, ?
                )
                """,
                ACTIVE_DATE,
                ACTIVE_DATE.plusDays(1),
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
                    buy_quantity, holder_count, holding_quantity, created_at
                ) values (
                    ?, 'OLD001', ?, ?, 'OLD001', 'KOSPI', true,
                    true, 'CLOSED',
                    5, 5,
                    100.00, 1.00, 30.00,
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
                    target_daily_turnover_upper, effective_business_date,
                    status, change_reason, created_by, created_at
                ) values (
                    ?, 'KOSPI_COMMON', DATE '2026-07-30',
                    ?, ?, 0.01000000, 2,
                    16, 2000.00, 16, 500.00, 700.00, null,
                    'DRAFT', 'test share rebase', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                NOW
        );
        seedTarget(
                "OLD001",
                "0.75000000",
                "0.60000000",
                12L,
                12L,
                "100.00",
                "1200.00",
                12L
        );
        seedTarget(
                "NEW002",
                "0.25000000",
                "0.40000000",
                4L,
                4L,
                "200.00",
                "800.00",
                4L
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_population_contract(
                    contract_version, engine_participant_count,
                    represented_participant_count, population_weight,
                    target_auto_participant_aum,
                    target_auto_participant_aum_rate,
                    capital_basis, created_at, updated_at
                ) values (
                    ?, 1, 100, 100.0000,
                    1000.00, 0.50000000,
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
            long issuedShares,
            long tradableShares,
            String price,
            String marketCap,
            long volume
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol, target_issued_share_weight,
                    target_market_cap_weight, target_issued_shares,
                    target_tradable_shares, target_reference_price,
                    target_market_capitalization, target_daily_volume,
                    pre_rebase_issued_shares,
                    pre_rebase_tradable_shares,
                    pre_rebase_reference_price,
                    distributed_tradable_share_rate, lifecycle_status,
                    activation_business_date, created_at, updated_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                symbol,
                new BigDecimal(issuedWeight),
                new BigDecimal(capWeight),
                issuedShares,
                tradableShares,
                new BigDecimal(price),
                new BigDecimal(marketCap),
                volume,
                "NEW002".equals(symbol) ? 2L : null,
                "NEW002".equals(symbol) ? 2L : null,
                "NEW002".equals(symbol)
                        ? new BigDecimal("200.00")
                        : null,
                BASELINE_DATE,
                NOW,
                NOW
        );
    }

    private void seedInstrument(
            String symbol,
            long issuedShares,
            long tradableShares,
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
                issuedShares,
                tradableShares,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_price(
                    symbol, current_price, previous_close, price_time, provider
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
        if (jdbcTemplate.queryForObject(
                "select count(*) from stock_account where id = ?",
                Integer.class,
                accountId
        ) == 0) {
            jdbcTemplate.update(
                    """
                    insert into stock_account(
                        id, user_key, account_code, status,
                        participant_category, cash_balance,
                        created_at, updated_at
                    ) values (
                        ?, ?, ?, 'ACTIVE', 'MANUAL_PARTICIPANT',
                        1000.00, ?, ?
                    )
                    """,
                    accountId,
                    "test-user-" + accountId,
                    "TEST-" + accountId,
                    NOW,
                    NOW
            );
        }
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
        jdbcTemplate.update(
                """
                insert into stock_close_account_snapshot(
                    close_cycle_id, close_run_id, account_id,
                    account_status, participant_category,
                    settlement_target, pre_cancel_cash,
                    post_cancel_cash, holding_market_value,
                    reconciliation_status, snapshot_at, created_at
                ) values (
                    91, ?, ?, 'ACTIVE', ?, true, ?, ?, ?,
                    'MATCHED', ?, ?
                )
                """,
                CLOSE_RUN_ID,
                accountId,
                category,
                new BigDecimal(cash),
                new BigDecimal(cash),
                new BigDecimal(holdingValue),
                BASELINE_DATE.atTime(18, 5),
                BASELINE_DATE.atTime(18, 5)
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
        return workingDirectory
                .resolve("stock-batch-service/src/main/resources/db/ddl/stock_h2.sql")
                .normalize();
    }
}

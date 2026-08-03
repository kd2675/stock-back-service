package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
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

import stock.back.service.market.vo.ScaledMarketRoleRedistributionPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketRoleRedistributionPlanServiceTest {

    private static final long CONTRACT_VERSION = 61L;
    private static final long ROLE_PLAN_ID = 73L;
    private static final LocalDate ACTIVE_DATE =
            LocalDate.of(2027, 2, 10);
    private static final LocalDate PREPARING_DATE =
            ACTIVE_DATE.plusDays(1);
    private static final LocalDateTime NOW =
            ACTIVE_DATE.atTime(8, 35);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketRoleRedistributionPlanService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_role_redistribution_"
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
        SimulationClockService clockService =
                mock(SimulationClockService.class);
        MarketLedgerFreezeGuard freezeGuard =
                mock(MarketLedgerFreezeGuard.class);
        when(clockService.currentSnapshot()).thenReturn(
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
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market role-redistribution draft"
        )).thenReturn(PREPARING_DATE);
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market role-redistribution schedule"
        )).thenReturn(PREPARING_DATE);
        service = new ScaledMarketRoleRedistributionPlanService(
                jdbcTemplate,
                clockService,
                freezeGuard
        );
        seedBusinessState();
        seedContract();
        seedAccountsAndRoles();
        seedRoleCapacityPlan();
        seedHoldings();
    }

    @Test
    void createDraft_movesLpBandExcessOnlyToInstitutionWithinPortfolioMax() {
        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleRedistributionPlanRequest(
                        "move LP excess through an audited reconstruction ledger"
                ),
                "admin-user"
        );

        assertThat(
                plan.status()
                        + "|"
                        + plan.targetTransferQuantity()
                        + "|"
                        + plan.targetTransferAmount()
                                .stripTrailingZeros()
                                .toPlainString()
                        + "|"
                        + plan.targetCashBuffer()
                                .stripTrailingZeros()
                                .toPlainString()
                        + "|"
                        + plan.recipientAccountCount()
        ).isEqualTo("DRAFT|1200|16000|1000|1");
        assertThat(plan.theoreticalMinimumCapitalTransfer())
                .isEqualByComparingTo("15000.00");
        assertThat(plan.plannedCapitalTransfer())
                .isEqualByComparingTo("19000.00");
        assertThat(plan.sourceLiquidityProviderCapitalWithdrawal())
                .isEqualByComparingTo(
                        plan.plannedCapitalTransfer()
                );
        assertThat(plan.symbols())
                .extracting(symbol ->
                        symbol.symbol()
                                + ":"
                                + symbol.sourceHoldingQuantity()
                                + ":"
                                + symbol.targetFinalQuantity()
                                + ":"
                                + symbol.targetTransferQuantity()
                )
                .containsExactly(
                        "TEST001:1000:200:800",
                        "TEST002:500:100:400"
                );
        assertThat(plan.recipientCohorts())
                .extracting(cohort ->
                        cohort.participantCategory()
                                + ":" + cohort.accountCount()
                )
                .containsExactly("INSTITUTIONAL_INVESTOR:1");
        assertThat(jdbcTemplate.queryForObject(
                """
                select sum(target_quantity)
                  from stock_scaled_market_role_redistribution_allocation_plan
                 where plan_id = ?
                """,
                Long.class,
                plan.planId()
        )).isEqualTo(1200L);
        assertThat(jdbcTemplate.queryForObject(
                """
                select sum(target_cash_buffer)
                  from stock_scaled_market_role_redistribution_recipient_plan
                 where plan_id = ?
                """,
                BigDecimal.class,
                plan.planId()
        )).isEqualByComparingTo("1000.00");
        assertThat(jdbcTemplate.queryForObject(
                """
                select sum(target_final_cash)
                  from stock_scaled_market_role_redistribution_recipient_plan
                 where plan_id = ?
                """,
                BigDecimal.class,
                plan.planId()
        )).isEqualByComparingTo("5000.00");
        assertThat(jdbcTemplate.queryForMap(
                """
                select source_institution_policy_version as policy_version,
                       target_final_aum as final_aum,
                       target_final_stock_market_value as final_stock,
                       target_final_stock_allocation_rate as final_rate
                  from stock_scaled_market_role_redistribution_recipient_plan
                 where plan_id = ?
                """,
                plan.planId()
        )).containsEntry("policy_version", 2L)
                .containsEntry("final_aum", new BigDecimal("21000.00"))
                .containsEntry("final_stock", new BigDecimal("16000.00"))
                .containsEntry(
                        "final_rate",
                        new BigDecimal("0.761904761905")
                );
        assertThat(jdbcTemplate.queryForMap(
                """
                select count(*) as holding_count,
                       sum(source_market_value)
                           as source_market_value
                  from stock_scaled_market_role_redistribution_recipient_holding_plan
                 where plan_id = ?
                """,
                plan.planId()
        )).containsEntry("holding_count", 2L)
                .containsEntry(
                        "source_market_value",
                        new BigDecimal("0.00")
                );
    }

    @Test
    void schedule_unchangedDraftPinsPreparedDateAndAuditState() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleRedistributionPlanRequest(
                        "schedule audited role redistribution"
                ),
                "admin-user"
        );

        var scheduled = service.schedule(
                draft.planId(),
                new ScaledMarketRoleRedistributionScheduleRequest(
                        PREPARING_DATE,
                        11L
                ),
                "scheduler-user"
        );

        assertThat(
                scheduled.status()
                        + "|"
                        + scheduled.effectiveBusinessDate()
                        + "|"
                        + scheduled.stateReason()
                        + "|"
                        + scheduled.scheduledBy()
        ).isEqualTo(
                "SCHEDULED|2027-02-11|"
                        + "CAPITAL_TRANSFER_SCHEDULED|scheduler-user"
        );
    }

    @Test
    void schedule_sameAggregateValueButDifferentHoldingComposition_rejectsDraft() {
        seedHolding(301L, "TEST001", 100L, "10.00");
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleRedistributionPlanRequest(
                        "pin every recipient holding"
                ),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 0
                 where account_id = 301
                   and symbol = 'TEST001'
                """
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity,
                    reserved_quantity, average_price, updated_at
                ) values (301, 'TEST002', 50, 0, 20.00, ?)
                """,
                NOW
        );

        assertThatThrownBy(() -> service.schedule(
                draft.planId(),
                new ScaledMarketRoleRedistributionScheduleRequest(
                        PREPARING_DATE,
                        11L
                ),
                "scheduler-user"
        )).hasMessageContaining(
                "recipient holding snapshot changed"
        );
    }

    @Test
    void createDraft_changedLpHolding_rejectsWithoutPersistingPlan() {
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 999
                 where account_id = 101
                   and symbol = 'TEST001'
                """
        );

        assertThatThrownBy(() -> service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleRedistributionPlanRequest(
                        "stale LP source"
                ),
                "admin-user"
        )).hasMessageContaining(
                "Liquidity-provider source snapshot is stale"
        );
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_scaled_market_role_redistribution_plan
                """,
                Long.class
        )).isZero();
    }

    private void seedBusinessState() {
        jdbcTemplate.update(
                """
                insert into stock_market_business_state(
                    state_id, active_business_date,
                    preparing_business_date, raw_simulation_date,
                    version, created_at, updated_at
                ) values (
                    'DEFAULT', ?, ?, ?, 11, ?, ?
                )
                """,
                ACTIVE_DATE,
                PREPARING_DATE,
                PREPARING_DATE,
                NOW,
                NOW
        );
    }

    private void seedContract() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    baseline_close_run_id, baseline_business_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares,
                    target_market_capitalization,
                    target_daily_volume,
                    target_daily_turnover_lower,
                    target_daily_turnover_upper,
                    status, change_reason, created_by, created_at
                ) values (
                    ?, 'KOSPI_COMMON', DATE '2026-07-30',
                    259, DATE '2027-02-09',
                    0.01000000, 2, 1500, 20000.00,
                    400, 500.00, 1000.00,
                    'DRAFT', 'test contract', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                NOW
        );
        seedTarget(
                "TEST001",
                1000L,
                "10.00",
                "10000.00",
                100L
        );
        seedTarget(
                "TEST002",
                500L,
                "20.00",
                "10000.00",
                300L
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
                    ?, 2, 200, 100.0000,
                    5000.00, 0.25000000,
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
            long shares,
            String price,
            String marketCapitalization,
            long dailyVolume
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
                    pre_rebase_issued_shares,
                    pre_rebase_tradable_shares,
                    pre_rebase_reference_price,
                    distributed_tradable_share_rate,
                    lifecycle_status, activation_business_date,
                    created_at, updated_at
                ) values (
                    ?, ?, 0.50000000, 0.50000000,
                    ?, ?, ?, ?, ?, ?, ?, ?,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                symbol,
                shares,
                shares,
                new BigDecimal(price),
                new BigDecimal(marketCapitalization),
                dailyVolume,
                shares,
                shares,
                new BigDecimal(price),
                ACTIVE_DATE,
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
    }

    private void seedAccountsAndRoles() {
        seedAccount(
                101L,
                null,
                "LIQUIDITY_PROVIDER",
                "LP-GROUP-1",
                "10000.00"
        );
        seedAccount(
                102L,
                null,
                "LIQUIDITY_PROVIDER",
                "LP-GROUP-2",
                "10000.00"
        );
        seedAccount(
                201L,
                "AUTO-1",
                "AUTO_PARTICIPANT",
                "AUTO-GROUP-1",
                "3000.00"
        );
        seedAccount(
                202L,
                "AUTO-2",
                "AUTO_PARTICIPANT",
                "AUTO-GROUP-2",
                "1000.00"
        );
        seedAccount(
                301L,
                null,
                "INSTITUTIONAL_INVESTOR",
                "INST-GROUP-1",
                "2000.00"
        );
        seedAutoParticipant("AUTO-1", "NOISE_TRADER");
        seedAutoParticipant("AUTO-2", "VALUE_ANCHOR");
        seedMarketParticipant(
                11L,
                "LP-1",
                "LIQUIDITY_PROVIDER",
                "LP-GROUP-1"
        );
        seedMarketParticipant(
                12L,
                "LP-2",
                "LIQUIDITY_PROVIDER",
                "LP-GROUP-2"
        );
        seedMarketParticipant(
                21L,
                "INST-1",
                "INSTITUTIONAL_INVESTOR",
                "INST-GROUP-1"
        );
        seedParticipantAccount(
                11L,
                101L,
                "LIQUIDITY_PROVIDER",
                "TEST001"
        );
        seedParticipantAccount(
                12L,
                102L,
                "LIQUIDITY_PROVIDER",
                "TEST002"
        );
        seedParticipantAccount(
                21L,
                301L,
                "INSTITUTIONAL_INVESTOR",
                "INST-1"
        );
        seedLiquidityMandate(
                1001L,
                11L,
                101L,
                "TEST001",
                100L,
                100L
        );
        seedLiquidityMandate(
                1002L,
                12L,
                102L,
                "TEST002",
                50L,
                50L
        );
        jdbcTemplate.update(
                """
                insert into stock_institution_portfolio(
                    id, participant_id, account_id,
                    portfolio_code, display_name, investment_style,
                    execution_mode, status,
                    base_stock_allocation_rate,
                    min_stock_allocation_rate,
                    max_stock_allocation_rate,
                    daily_turnover_limit_rate,
                    max_decision_turnover_rate,
                    decision_interval_minutes, build_horizon_days,
                    build_participation_rate,
                    policy_version, created_at, updated_at
                ) values (
                    2001, 21, 301,
                    'INST-1', 'Institution 1', 'BALANCED_LONG_TERM',
                    'LIVE', 'ACTIVE',
                    0.500000, 0.100000, 0.900000,
                    0.050000, 0.020000,
                    60, 20, 0.080000,
                    2, ?, ?
                )
                """,
                NOW,
                NOW
        );
    }

    private void seedAccount(
            long accountId,
            String userKey,
            String category,
            String selfTradeGroup,
            String cash
    ) {
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status,
                    participant_category, self_trade_group_id,
                    cash_balance, created_at, updated_at
                ) values (?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?)
                """,
                accountId,
                userKey,
                "ACC-" + accountId,
                category,
                selfTradeGroup,
                new BigDecimal(cash),
                NOW,
                NOW
        );
    }

    private void seedAutoParticipant(
            String userKey,
            String profileType
    ) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant(
                    user_key, display_name, enabled, profile_type,
                    behavior_seed, created_at, updated_at
                ) values (?, ?, true, ?, 1, ?, ?)
                """,
                userKey,
                userKey,
                profileType,
                NOW,
                NOW
        );
    }

    private void seedMarketParticipant(
            long participantId,
            String code,
            String type,
            String selfTradeGroup
    ) {
        jdbcTemplate.update(
                """
                insert into stock_market_participant(
                    id, participant_code, display_name,
                    participant_type, status,
                    self_trade_group_id, created_at, updated_at
                ) values (?, ?, ?, ?, 'ACTIVE', ?, ?, ?)
                """,
                participantId,
                code,
                code,
                type,
                selfTradeGroup,
                NOW,
                NOW
        );
    }

    private void seedParticipantAccount(
            long participantId,
            long accountId,
            String role,
            String deskCode
    ) {
        jdbcTemplate.update(
                """
                insert into stock_market_participant_account(
                    participant_id, account_id, account_role,
                    desk_code, effective_from, status,
                    created_at, updated_at
                ) values (?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
                """,
                participantId,
                accountId,
                role,
                deskCode,
                ACTIVE_DATE,
                NOW,
                NOW
        );
    }

    private void seedLiquidityMandate(
            long mandateId,
            long participantId,
            long accountId,
            String symbol,
            long targetInventory,
            long inventoryBand
    ) {
        jdbcTemplate.update(
                """
                insert into stock_liquidity_mandate(
                    id, participant_id, account_id, symbol,
                    mandate_code, execution_mode, status,
                    contract_start_date, max_order_quantity,
                    reference_daily_volume,
                    target_inventory_quantity,
                    inventory_band_quantity,
                    daily_loss_limit_amount, policy_version,
                    created_at, updated_at
                ) values (
                    ?, ?, ?, ?, ?, 'LIVE', 'ACTIVE',
                    ?, 10, 100,
                    ?, ?, 100.00, 2, ?, ?
                )
                """,
                mandateId,
                participantId,
                accountId,
                symbol,
                "MANDATE-" + symbol,
                ACTIVE_DATE,
                targetInventory,
                inventoryBand,
                NOW,
                NOW
        );
    }

    private void seedRoleCapacityPlan() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_plan(
                    plan_id, contract_version, rebase_stage,
                    source_close_run_id, source_business_date,
                    source_state_version, effective_business_date,
                    status, target_numeric_value,
                    target_numeric_unit, change_reason,
                    created_by, created_at, scheduled_at,
                    scheduled_by, applied_at
                ) values (
                    ?, ?, 'MARKET_ROLE_CAPACITY',
                    259, DATE '2027-02-09',
                    10, ?, 'APPLIED', 400,
                    'DAILY_VOLUME', 'role capacity',
                    'TEST', ?, ?, 'TEST', ?
                )
                """,
                ROLE_PLAN_ID,
                CONTRACT_VERSION,
                ACTIVE_DATE,
                NOW.minusMinutes(2),
                NOW.minusMinutes(1),
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_role_capacity_plan(
                    plan_id, price_capital_plan_id,
                    target_liquidity_mandate_count,
                    target_auto_market_config_count,
                    target_institution_portfolio_count,
                    target_institution_mandate_count, created_at
                ) values (?, 72, 2, 2, 1, 2, ?)
                """,
                ROLE_PLAN_ID,
                NOW
        );
        seedLpCapacity(
                1001L,
                101L,
                "TEST001",
                1000L,
                100L,
                100L
        );
        seedLpCapacity(
                1002L,
                102L,
                "TEST002",
                500L,
                50L,
                50L
        );
    }

    private void seedLpCapacity(
            long mandateId,
            long accountId,
            String symbol,
            long sourceHolding,
            long targetInventory,
            long targetBand
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_lp_capacity_plan(
                    plan_id, mandate_id, account_id, symbol,
                    source_policy_version, target_policy_version,
                    source_reference_daily_volume,
                    target_reference_daily_volume,
                    source_max_order_quantity,
                    target_max_order_quantity,
                    source_target_inventory_quantity,
                    target_target_inventory_quantity,
                    source_inventory_band_quantity,
                    target_inventory_band_quantity,
                    source_daily_loss_limit_amount,
                    target_daily_loss_limit_amount,
                    source_tradable_shares,
                    target_tradable_shares,
                    source_holding_quantity,
                    source_reserved_quantity,
                    source_account_nav, target_account_nav,
                    inventory_band_float_rate,
                    daily_loss_nav_rate, created_at
                ) values (
                    ?, ?, ?, ?,
                    1, 2, 100, 100, 10, 10,
                    ?, ?, ?, ?, 100.00, 100.00,
                    ?, ?, ?, 0,
                    20000.00, 20000.00,
                    0.1000000000, 0.0100000000, ?
                )
                """,
                ROLE_PLAN_ID,
                mandateId,
                accountId,
                symbol,
                targetInventory,
                targetInventory,
                targetBand,
                targetBand,
                sourceHolding,
                sourceHolding,
                sourceHolding,
                NOW
        );
    }

    private void seedHoldings() {
        seedHolding(101L, "TEST001", 1000L, "10.00");
        seedHolding(102L, "TEST002", 500L, "20.00");
        seedHolding(201L, "TEST001", 100L, "10.00");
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
                    account_id, symbol, quantity,
                    reserved_quantity, average_price, updated_at
                ) values (?, ?, ?, 0, ?, ?)
                """,
                accountId,
                symbol,
                quantity,
                new BigDecimal(averagePrice),
                NOW
        );
    }

    private String batchH2Ddl() {
        Path moduleRelative = Path.of(
                "../stock-batch-service/src/main/resources/db/ddl/"
                        + "stock_h2.sql"
        );
        if (Files.exists(moduleRelative)) {
            return moduleRelative.toString();
        }
        return Path.of(
                        "stock-batch-service/src/main/resources/db/ddl/"
                                + "stock_h2.sql"
                )
                .toString();
    }
}

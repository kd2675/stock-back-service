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
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketRoleCapacityPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleCapacityScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketRoleCapacityPlanServiceTest {

    private static final long CONTRACT_VERSION = 51L;
    private static final long CLOSE_RUN_ID = 259L;
    private static final long PRICE_PLAN_ID = 72L;
    private static final LocalDate BASELINE_DATE =
            LocalDate.of(2027, 2, 9);
    private static final LocalDate ACTIVE_DATE =
            BASELINE_DATE.plusDays(1);
    private static final LocalDate PREPARING_DATE =
            ACTIVE_DATE.plusDays(1);
    private static final LocalDateTime NOW =
            ACTIVE_DATE.atTime(8, 35);
    private static final List<String> STYLES = List.of(
            "BALANCED_LONG_TERM",
            "VALUE_CONTRARIAN",
            "MOMENTUM",
            "ACTIVE_SHORT_TERM"
    );

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketRoleCapacityPlanService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_role_capacity_"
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
                "scaled-market role-capacity draft"
        )).thenReturn(PREPARING_DATE);
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market role-capacity schedule"
        )).thenReturn(PREPARING_DATE);
        service = new ScaledMarketRoleCapacityPlanService(
                jdbcTemplate,
                clockService,
                freezeGuard
        );
        seedBusinessState();
        seedContractAndTargets();
        seedPricePlan();
        seedLiquidityProvider(
                81L,
                2001L,
                "TEST001",
                100L,
                1000L,
                10L,
                5L,
                40L,
                "1000.00",
                100L,
                "3000.00",
                "2000.00"
        );
        seedLiquidityProvider(
                82L,
                2002L,
                "TEST002",
                50L,
                500L,
                20L,
                5L,
                60L,
                "1000.00",
                50L,
                "5000.00",
                "3000.00"
        );
        for (int index = 0; index < STYLES.size(); index++) {
            seedInstitution(
                    91L + index,
                    3001L + index,
                    "INST-" + (index + 1),
                    STYLES.get(index)
            );
        }
    }

    @Test
    void createDraft_rebasesLpAndInstitutionCapacityToTargetScale() {
        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "align LP and institution capacity with market scale"
                ),
                "admin-user"
        );

        assertThat(plan.status()).isEqualTo("DRAFT");
        assertThat(plan.priceCapitalRebasePlanId())
                .isEqualTo(PRICE_PLAN_ID);
        assertThat(plan.targetDailyVolume()).isEqualTo(400L);
        assertThat(plan.targetLiquidityMandateCount()).isEqualTo(2);
        assertThat(plan.targetAutoMarketConfigCount()).isEqualTo(2);
        assertThat(plan.targetInstitutionPortfolioCount()).isEqualTo(4);
        assertThat(plan.targetInstitutionMandateCount()).isEqualTo(8);
        assertThat(List.of(
                plan.targetInstitutionGrossParticipationRate(),
                plan.minimumInstitutionBuyParticipationRate(),
                plan.minimumInstitutionSellParticipationRate()
        )).containsExactly(
                new BigDecimal("0.200000"),
                new BigDecimal("0.050000"),
                new BigDecimal("0.050000")
        );
        assertThat(plan.automaticMarketConfigs())
                .extracting(capacity ->
                        capacity.symbol()
                                + ":"
                                + capacity.sourceMaxOrderQuantity()
                                + ":"
                                + capacity.targetMaxOrderQuantity()
                )
                .containsExactly(
                        "TEST001:2:12",
                        "TEST002:1:36"
                );
        assertThat(plan.liquidityProviders())
                .extracting(
                        capacity -> capacity.symbol()
                                + ":"
                                + capacity.targetReferenceDailyVolume()
                                + ":"
                                + capacity.targetMaxOrderQuantity()
                                + ":"
                                + capacity.targetTargetInventoryQuantity()
                                + ":"
                                + capacity.targetInventoryBandQuantity()
                )
                .containsExactly(
                        "TEST001:100:1:100:50",
                        "TEST002:300:3:100:50"
                );
        assertThat(plan.liquidityProviders())
                .extracting(
                        capacity -> capacity.targetDailyLossLimitAmount()
                                .stripTrailingZeros()
                                .toPlainString()
                )
                .containsExactly("100", "240");
        assertThat(plan.institutions())
                .filteredOn(capacity ->
                        "TEST002".equals(capacity.symbol())
                )
                .allMatch(capacity ->
                        capacity.sourceMandateId() == null
                                && capacity.sourceBaseSymbolWeight() == null
                );
        assertThat(plan.institutions())
                .filteredOn(capacity ->
                        "TEST001".equals(capacity.symbol())
                )
                .allMatch(capacity ->
                        capacity.sourceMandateId() != null
                                && capacity.sourceBaseSymbolWeight() != null
                );
        assertThat(jdbcTemplate.queryForList(
                """
                select portfolio_id,
                       sum(target_base_symbol_weight) as total_weight
                  from stock_scaled_market_institution_capacity_plan
                 where plan_id = ?
                 group by portfolio_id
                 order by portfolio_id
                """,
                plan.planId()
        )).allSatisfy(row -> assertThat(
                (BigDecimal) row.get("total_weight")
        ).isEqualByComparingTo("1.000000"));
    }

    @Test
    void createDraft_twelveInstitutions_preservesExistingMandateRates() {
        for (int index = 0; index < 8; index++) {
            seedInstitution(
                    101L + index,
                    3101L + index,
                    "INST-X-" + (index + 1),
                    STYLES.get(index % STYLES.size())
            );
        }
        jdbcTemplate.update(
                """
                update stock_institution_symbol_mandate
                   set daily_participation_rate = 0.012345
                 where portfolio_id = 91
                   and symbol = 'TEST001'
                """
        );

        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "support expanded institution population"
                ),
                "admin-user"
        );

        assertThat(plan.targetInstitutionPortfolioCount()).isEqualTo(12);
        assertThat(plan.targetInstitutionMandateCount()).isEqualTo(24);
        assertThat(plan.institutions())
                .filteredOn(capacity -> capacity.portfolioId() == 91L
                        && "TEST001".equals(capacity.symbol()))
                .singleElement()
                .extracting(capacity -> capacity.targetDailyParticipationRate())
                .isEqualTo(new BigDecimal("0.012345"));
    }

    @Test
    void createAndSchedule_postBaselineLpUsesProvisioningOpeningNav() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_account_plan
                   set baseline_snapshot_present = false,
                       baseline_cash_balance = 0.00,
                       baseline_holding_market_value = 0.00,
                       baseline_aum = 0.00
                 where plan_id = ?
                   and account_id = 2002
                """,
                PRICE_PLAN_ID
        );
        jdbcTemplate.update(
                """
                insert into stock_liquidity_transition(
                    transition_key, symbol, mandate_id, participant_id,
                    liquidity_account_id, source_account_id, stage,
                    reference_daily_volume, seed_inventory_quantity,
                    seed_cash_amount, effective_business_date,
                    activated_at, requested_by, change_reason,
                    policy_version, created_at, updated_at
                ) values (
                    'LP-TRANSITION:TEST002', 'TEST002', 82, 82,
                    2002, 2001, 'LIVE_ACTIVE',
                    50, 5, 500.00, ?,
                    ?, 'test', 'post-baseline LP',
                    1, ?, ?
                )
                """,
                ACTIVE_DATE,
                NOW,
                NOW,
                NOW
        );

        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "use audited opening NAV for a post-baseline LP"
                ),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'SCHEDULED',
                       effective_business_date = ?,
                       scheduled_at = ?,
                       scheduled_by = 'TEST'
                 where plan_id = ?
                """,
                PREPARING_DATE,
                NOW,
                PRICE_PLAN_ID
        );
        var scheduled = service.schedule(
                plan.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "admin-user"
        );

        var capacity = scheduled.liquidityProviders().stream()
                .filter(item -> "TEST002".equals(item.symbol()))
                .findFirst()
                .orElseThrow();
        assertThat(
                scheduled.status()
                        + "|"
                        + capacity.sourceAccountNav().stripTrailingZeros()
                        .toPlainString()
                        + "|"
                        + capacity.dailyLossNavRate().stripTrailingZeros()
                        .toPlainString()
                        + "|"
                        + capacity.targetDailyLossLimitAmount()
                        .stripTrailingZeros()
                        .toPlainString()
        ).isEqualTo("SCHEDULED|1000|0.06|480");
    }

    @Test
    void createAndSchedule_lpOutsideTargetBand_preservesSourceForRedistribution() {
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 151
                 where account_id = 2001
                   and symbol = 'TEST001'
                """
        );

        var plan = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "schedule target policy before inventory redistribution"
                ),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'SCHEDULED',
                       effective_business_date = ?,
                       scheduled_at = ?,
                       scheduled_by = 'TEST'
                 where plan_id = ?
                """,
                PREPARING_DATE,
                NOW,
                PRICE_PLAN_ID
        );

        var scheduled = service.schedule(
                plan.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "admin-user"
        );
        var capacity = scheduled.liquidityProviders().stream()
                .filter(item -> "TEST001".equals(item.symbol()))
                .findFirst()
                .orElseThrow();

        assertThat(
                scheduled.status()
                        + "|"
                        + capacity.sourceHoldingQuantity()
                        + "|"
                        + capacity.targetTargetInventoryQuantity()
                        + "|"
                        + capacity.targetInventoryBandQuantity()
        ).isEqualTo("SCHEDULED|151|100|50");
    }

    @Test
    void createAndSchedule_appliedEarlierPricePlan_usesCurrentRoleState() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'APPLIED',
                       effective_business_date = ?,
                       scheduled_at = ?,
                       scheduled_by = 'TEST',
                       applied_at = ?
                 where plan_id = ?
                """,
                ACTIVE_DATE,
                NOW.minusMinutes(2),
                NOW.minusMinutes(1),
                PRICE_PLAN_ID
        );
        jdbcTemplate.update(
                """
                update stock_market_business_state
                   set version = 8
                 where state_id = 'DEFAULT'
                """
        );

        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "plan role capacity after capital and inventory"
                ),
                "admin-user"
        );
        var scheduled = service.schedule(
                draft.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        8L
                ),
                "admin-user"
        );

        assertThat(
                scheduled.status()
                        + "|"
                        + scheduled.sourceStateVersion()
                        + "|"
                        + scheduled.liquidityProviders().getFirst()
                        .sourceHoldingQuantity()
        ).isEqualTo("SCHEDULED|8|100");
    }

    @Test
    void schedule_pricePlanNotScheduled_rejectsWithoutMutatingDraft() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "role-capacity draft"
                ),
                "admin-user"
        );

        assertThatThrownBy(() -> service.schedule(
                draft.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "schedule-admin"
        )).hasMessageContaining(
                "price-capital plan to be SCHEDULED for the same date"
        );
        assertThat(jdbcTemplate.queryForObject(
                """
                select status
                  from stock_scaled_market_rebase_plan
                 where plan_id = ?
                """,
                String.class,
                draft.planId()
        )).isEqualTo("DRAFT");
    }

    @Test
    void schedule_failedPlan_revalidatesAndSchedulesSameAuditPlan() {
        var draft = service.createDraft(
                CONTRACT_VERSION,
                new ScaledMarketRoleCapacityPlanRequest(
                        PRICE_PLAN_ID,
                        "role-capacity retry source"
                ),
                "admin-user"
        );
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'SCHEDULED',
                       effective_business_date = ?,
                       scheduled_at = ?,
                       scheduled_by = 'TEST'
                 where plan_id = ?
                """,
                PREPARING_DATE,
                NOW,
                PRICE_PLAN_ID
        );
        service.schedule(
                draft.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "first-admin"
        );
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'FAILED',
                       failed_at = ?,
                       failure_message = 'test failure'
                 where plan_id = ?
                """,
                NOW,
                draft.planId()
        );

        var scheduled = service.schedule(
                draft.planId(),
                new ScaledMarketRoleCapacityScheduleRequest(
                        PREPARING_DATE,
                        7L
                ),
                "retry-admin"
        );

        assertThat(
                scheduled.status()
                        + "|"
                        + scheduled.scheduledBy()
                        + "|"
                        + scheduled.failedAt()
                        + "|"
                        + scheduled.failureMessage()
        ).isEqualTo("SCHEDULED|retry-admin|null|null");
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
                PREPARING_DATE,
                NOW,
                NOW
        );
    }

    private void seedContractAndTargets() {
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
                    ?, ?, 0.01000000, 2,
                    1500, 200000.00, 400, 10000.00, 20000.00,
                    'DRAFT', 'test contract', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                NOW
        );
        seedTarget(
                "TEST001",
                100L,
                1000L,
                "100.00",
                "100000.00",
                100L
        );
        seedTarget(
                "TEST002",
                50L,
                500L,
                "200.00",
                "100000.00",
                300L
        );
    }

    private void seedTarget(
            String symbol,
            long sourceTradableShares,
            long targetTradableShares,
            String targetPrice,
            String targetMarketCap,
            long targetDailyVolume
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
                    ?, ?, ?, ?, ?,
                    ?, ?, 100.00,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                symbol,
                targetTradableShares,
                targetTradableShares,
                new BigDecimal(targetPrice),
                new BigDecimal(targetMarketCap),
                targetDailyVolume,
                sourceTradableShares,
                sourceTradableShares,
                ACTIVE_DATE,
                NOW,
                NOW
        );
    }

    private void seedPricePlan() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_plan(
                    plan_id, contract_version, rebase_stage,
                    source_close_run_id, source_business_date,
                    source_state_version, status,
                    target_numeric_value, target_numeric_unit,
                    change_reason, created_by, created_at
                ) values (
                    ?, ?, 'PRICE_CAPITAL',
                    ?, ?, 7, 'DRAFT',
                    133.33333333, 'WEIGHTED_PRICE_KRW',
                    'test price plan', 'TEST', ?
                )
                """,
                PRICE_PLAN_ID,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                NOW
        );
        seedPriceSymbolPlan(
                "TEST001",
                100L,
                1000L,
                "100.00"
        );
        seedPriceSymbolPlan(
                "TEST002",
                50L,
                500L,
                "200.00"
        );
    }

    private void seedPriceSymbolPlan(
            String symbol,
            long sourceShares,
            long targetShares,
            String targetPrice
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_symbol_plan(
                    plan_id, symbol,
                    source_issued_shares, source_tradable_shares,
                    source_reference_price, source_holding_quantity,
                    source_holder_count, source_reserved_quantity,
                    source_underwriter_quantity,
                    target_issued_shares, target_tradable_shares,
                    target_reference_price,
                    target_market_capitalization,
                    issued_share_delta, tradable_share_delta,
                    current_holding_reconciled,
                    current_structure_matches_source,
                    created_at
                ) values (
                    ?, ?, ?, ?, 100.00, ?, 1, 0, 0,
                    ?, ?, ?, ?,
                    ?, ?, true, true, ?
                )
                """,
                PRICE_PLAN_ID,
                symbol,
                sourceShares,
                sourceShares,
                sourceShares,
                targetShares,
                targetShares,
                new BigDecimal(targetPrice),
                BigDecimal.valueOf(targetShares)
                        .multiply(new BigDecimal(targetPrice)),
                targetShares - sourceShares,
                targetShares - sourceShares,
                NOW
        );
    }

    private void seedLiquidityProvider(
            long mandateId,
            long accountId,
            String symbol,
            long sourceTradableShares,
            long targetTradableShares,
            long sourceReferenceVolume,
            long sourceInventoryBand,
            long sourceLossLimit,
            String cash,
            long targetInventory,
            String targetCash,
            String targetHoldingValue
    ) {
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares, tick_size,
                    price_limit_rate, enabled, created_at, updated_at
                ) values (
                    ?, ?, 'KOSPI', 100.00,
                    ?, ?, 1.00, 30.00, true, ?, ?
                )
                """,
                symbol,
                symbol,
                targetTradableShares,
                targetTradableShares,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_price(
                    symbol, current_price, previous_close,
                    price_time, provider
                ) values (?, 100.00, 100.00, ?, 'TEST')
                """,
                symbol,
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
        jdbcTemplate.update(
                """
                insert into stock_auto_market_config(
                    symbol, enabled, max_order_quantity,
                    order_ttl_seconds, updated_at
                ) values (?, true, ?, 3000, ?)
                """,
                symbol,
                sourceTradableShares == 100L ? 2 : 1,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status,
                    participant_category, cash_balance,
                    created_at, updated_at
                ) values (
                    ?, ?, ?, 'ACTIVE',
                    'LIQUIDITY_PROVIDER', ?, ?, ?
                )
                """,
                accountId,
                "lp-" + symbol,
                "LP-" + symbol,
                new BigDecimal(cash),
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (?, ?, ?, 0, 100.00, ?)
                """,
                accountId,
                symbol,
                targetInventory,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_liquidity_mandate(
                    id, participant_id, account_id, symbol,
                    mandate_code, execution_mode, status,
                    contract_start_date, max_order_quantity,
                    reference_daily_volume,
                    max_single_order_participation_rate,
                    target_inventory_quantity,
                    inventory_band_quantity,
                    daily_loss_limit_amount, policy_version,
                    created_at, updated_at
                ) values (
                    ?, ?, ?, ?, ?, 'LIVE', 'ACTIVE',
                    ?, 1, ?, 0.010000,
                    10, ?, ?, 1, ?, ?
                )
                """,
                mandateId,
                mandateId,
                accountId,
                symbol,
                "MANDATE-" + symbol,
                BASELINE_DATE,
                sourceReferenceVolume,
                sourceInventoryBand,
                BigDecimal.valueOf(sourceLossLimit),
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_account_plan(
                    plan_id, account_id, account_status,
                    participant_category, baseline_snapshot_present,
                    source_cash_balance, baseline_cash_balance,
                    baseline_holding_market_value, baseline_aum,
                    target_holding_market_value,
                    target_cash_balance, cash_delta,
                    allocation_basis, allocation_weight,
                    remainder_rank, created_at
                ) values (
                    ?, ?, 'ACTIVE', 'LIQUIDITY_PROVIDER', true,
                    ?, ?, 1000.00, 2000.00,
                    ?, ?, ?,
                    'BASELINE_CASH', 1.00, 0, ?
                )
                """,
                PRICE_PLAN_ID,
                accountId,
                new BigDecimal(cash),
                new BigDecimal(cash),
                new BigDecimal(targetHoldingValue),
                new BigDecimal(targetCash),
                new BigDecimal(targetCash).subtract(
                        new BigDecimal(cash)
                ),
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_holding_plan(
                    plan_id, account_id, symbol, allocation_bucket,
                    source_quantity, target_quantity, quantity_delta,
                    source_reserved_quantity, source_average_price,
                    target_average_price, remainder_rank, created_at
                ) values (
                    ?, ?, ?, 'TRADABLE',
                    10, ?, ?, 0, 100.00, 100.00, 0, ?
                )
                """,
                PRICE_PLAN_ID,
                accountId,
                symbol,
                targetInventory,
                targetInventory - 10L,
                NOW
        );
    }

    private void seedInstitution(
            long portfolioId,
            long accountId,
            String code,
            String style
    ) {
        jdbcTemplate.update(
                """
                insert into stock_institution_portfolio(
                    id, participant_id, account_id, portfolio_code,
                    display_name, investment_style,
                    execution_mode, status,
                    base_stock_allocation_rate,
                    min_stock_allocation_rate,
                    max_stock_allocation_rate,
                    policy_version, created_at, updated_at
                ) values (
                    ?, ?, ?, ?, ?, ?,
                    'LIVE', 'ACTIVE',
                    0.600000, 0.400000, 0.800000,
                    1, ?, ?
                )
                """,
                portfolioId,
                portfolioId,
                accountId,
                code,
                code,
                style,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_institution_symbol_mandate(
                    portfolio_id, symbol,
                    base_symbol_weight,
                    min_portfolio_allocation_rate,
                    max_portfolio_allocation_rate,
                    price_pressure_sensitivity,
                    momentum_sensitivity, value_sensitivity,
                    report_sensitivity,
                    reference_daily_volume,
                    daily_participation_rate,
                    enabled, created_at, updated_at
                ) values (
                    ?, 'TEST001',
                    1.000000, 0.000000, 0.800000,
                    0.010000, 0.020000, 0.030000, 0.040000,
                    10, 0.050000, true, ?, ?
                )
                """,
                portfolioId,
                NOW,
                NOW
        );
    }

    private Path batchH2Ddl() {
        Path workingDirectory = Path.of(
                System.getProperty("user.dir")
        );
        Path moduleRelative = workingDirectory.resolve(
                "../stock-batch-service/src/main/resources/db/ddl/"
                        + "stock_h2.sql"
        ).normalize();
        if (Files.isRegularFile(moduleRelative)) {
            return moduleRelative;
        }
        return workingDirectory.resolve(
                "stock-batch-service/src/main/resources/db/ddl/"
                        + "stock_h2.sql"
        ).normalize();
    }
}

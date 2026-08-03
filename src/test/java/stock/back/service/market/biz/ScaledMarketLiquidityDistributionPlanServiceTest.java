package stock.back.service.market.biz;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketLiquidityDistributionPlanRequest;

class ScaledMarketLiquidityDistributionPlanServiceTest {

    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 4, 11);
    private static final LocalDateTime NOW = BUSINESS_DATE.atTime(18, 30);
    private static final long CONTRACT_VERSION = 1L;
    private static final String SYMBOL = "TEST001";

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketLiquidityDistributionPlanService enabledService;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_liquidity_distribution_"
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

        SimulationClockService clockService = mock(SimulationClockService.class);
        MarketLedgerFreezeGuard freezeGuard =
                mock(MarketLedgerFreezeGuard.class);
        MarketRoleActivationDateService activationDateService =
                mock(MarketRoleActivationDateService.class);
        when(freezeGuard.acquireJdbcMutationPermit(
                "scaled-market liquidity distribution draft"
        )).thenReturn(BUSINESS_DATE);
        when(clockService.currentSnapshot()).thenReturn(
                new web.common.core.simulation.SimulationClockSnapshot(
                        BUSINESS_DATE,
                        NOW,
                        BUSINESS_DATE.atStartOfDay(),
                        NOW,
                        BUSINESS_DATE.atStartOfDay(),
                        7_200,
                        false,
                        false,
                        0L,
                        null,
                        null
                )
        );
        enabledService = new ScaledMarketLiquidityDistributionPlanService(
                jdbcTemplate,
                new ObjectMapper(),
                clockService,
                freezeGuard,
                activationDateService,
                true
        );
        seedMarket();
    }

    @Test
    void createDraft_referenceVolume_pinsTenAndTwoPercentLimits() {
        var plan = enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        36_750L,
                        "move distributed inventory into the dedicated LP"
                ),
                "admin-user"
        );

        assertThat(plan.status()).isEqualTo("DRAFT");
        assertThat(plan.referenceDailyVolume()).isEqualTo(100_000L);
        assertThat(plan.dailyQuantityLimit()).isEqualTo(10_000L);
        assertThat(plan.maxOrderQuantity()).isEqualTo(2_000L);
        assertThat(plan.estimatedTradingDays()).isEqualTo(4);
        assertThat(plan.remainingQuantity()).isEqualTo(36_750L);
    }

    @Test
    void createDraft_fallbackSourceGroupMatchesTarget_rejectsSelfTrade() {
        jdbcTemplate.update(
                """
                update stock_account
                   set self_trade_group_id = 'ACCOUNT:100'
                 where id = 200
                """
        );
        jdbcTemplate.update(
                """
                update stock_market_participant
                   set self_trade_group_id = 'ACCOUNT:100'
                 where id = 10
                """
        );

        assertThatThrownBy(() -> enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        1L,
                        "fallback group must still prevent a self trade"
                ),
                "admin-user"
        )).hasMessageContaining(
                "cannot share a self-trade group"
        );
    }

    @Test
    void createDraft_featureDisabled_rejectsBeforeWritingPlan() {
        ScaledMarketLiquidityDistributionPlanService disabledService =
                new ScaledMarketLiquidityDistributionPlanService(
                        jdbcTemplate,
                        new ObjectMapper(),
                        mock(SimulationClockService.class),
                        mock(MarketLedgerFreezeGuard.class),
                        mock(MarketRoleActivationDateService.class),
                        false
                );

        assertThatThrownBy(() -> disabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        1L,
                        "must remain closed without an explicit replay opt-in"
                ),
                "admin-user"
        )).hasMessageContaining(
                "liquidity distribution is disabled"
        );
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_scaled_market_liquidity_distribution_plan
                """,
                Integer.class
        )).isZero();
    }

    @Test
    void createDraft_onlyFirstOrderFunded_rejectsIncompletePlanCapacity() {
        jdbcTemplate.update(
                "update stock_account set cash_balance = 30000000.00 where id = 201"
        );

        assertThatThrownBy(() -> enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        36_750L,
                        "must fund the complete distribution plan"
                ),
                "admin-user"
        )).hasMessageContaining(
                "full distribution plan"
        );
    }

    @Test
    void createDraft_manualSourceWithScheduledUnderwriterCheckpoint_rejectsOverlap() {
        seedScheduledUnderwriterSupply(90L);

        assertThatThrownBy(() -> enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        1L,
                        "manual transfer must be the only symbol lever"
                ),
                "admin-user"
        )).hasMessageContaining(
                "underwriting checkpoint to be suspended"
        );
    }

    @Test
    void createDraft_underwriterSourceWithOwnedCheckpoint_acceptsExactRemainder() {
        jdbcTemplate.update(
                """
                update stock_account
                   set participant_category = 'ISSUE_UNDERWRITER',
                       self_trade_group_id = 'UW:SOURCE'
                 where id = 100
                """
        );
        seedScheduledUnderwriterSupply(100L);

        var plan = enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        36_750L,
                        "bind the exact checkpoint remainder to the dedicated LP"
                ),
                "admin-user"
        );

        assertThat(plan.sourceParticipantCategory())
                .isEqualTo("ISSUE_UNDERWRITER");
    }

    @Test
    void createDraft_underwriterSourceOwnedByAnotherContract_rejectsOverlap() {
        jdbcTemplate.update(
                """
                update stock_account
                   set participant_category = 'ISSUE_UNDERWRITER',
                       self_trade_group_id = 'UW:SOURCE'
                 where id = 100
                """
        );
        seedScheduledUnderwriterSupply(90L);

        assertThatThrownBy(() -> enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        36_750L,
                        "a different underwriter must not source this transfer"
                ),
                "admin-user"
        )).hasMessageContaining(
                "does not own the scaled-market checkpoint"
        );
    }

    @Test
    void createDraft_underwriterSourceWithPartialTarget_rejectsNumericShortfall() {
        jdbcTemplate.update(
                """
                update stock_account
                   set participant_category = 'ISSUE_UNDERWRITER',
                       self_trade_group_id = 'UW:SOURCE'
                 where id = 100
                """
        );
        seedScheduledUnderwriterSupply(100L);

        assertThatThrownBy(() -> enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        36_749L,
                        "do not leave one checkpoint share without an LP owner"
                ),
                "admin-user"
        )).hasMessageContaining(
                "checkpoint remainder: 36750"
        );
    }

    @Test
    void schema_secondOpenPlan_rejectsAtDatabaseBoundary() {
        enabledService.createDraft(
                CONTRACT_VERSION,
                SYMBOL,
                new ScaledMarketLiquidityDistributionPlanRequest(
                        100L,
                        1L,
                        201L,
                        1L,
                        "first globally open distribution plan"
                ),
                "admin-user"
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                insert into stock_scaled_market_liquidity_distribution_plan(
                    contract_version, symbol,
                    source_account_id, source_participant_category,
                    target_account_id, target_liquidity_mandate_id,
                    target_participant_id, funding_source_account_id,
                    target_quantity, reference_daily_volume,
                    daily_quantity_limit, max_order_quantity,
                    source_opening_quantity,
                    source_opening_reserved_quantity,
                    target_opening_quantity, target_opening_cash,
                    funding_source_opening_cash,
                    source_business_date, state_reason,
                    change_reason, created_by, created_at, updated_at
                ) values (
                    ?, 'TEST002',
                    301, 'MANUAL_PARTICIPANT',
                    302, 2, 12, 303,
                    1, 1, 1, 1,
                    1, 0, 0, 0.00, 0.00,
                    ?, 'DRAFT_CREATED',
                    'must conflict with the open slot',
                    'TEST', ?, ?
                )
                """,
                CONTRACT_VERSION,
                BUSINESS_DATE,
                NOW,
                NOW
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void seedMarket() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares, target_market_capitalization,
                    target_daily_volume, target_daily_turnover_lower,
                    target_daily_turnover_upper, status,
                    change_reason, created_by, created_at
                ) values (
                    ?, 'KOSPI_COMMON', date '2026-07-30',
                    0.01000000, 1,
                    1000000, 10000000000.00,
                    100000, 100000000.00,
                    200000000.00, 'DRAFT',
                    'test contract', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                NOW
        );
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
                    ?, ?, 1.00000000, 1.00000000,
                    1000000, 1000000,
                    10000.00, 10000000000.00,
                    100000, 1.00000000, 'STRESS', ?,
                    ?, ?
                )
                """,
                CONTRACT_VERSION,
                SYMBOL,
                BUSINESS_DATE.minusDays(30),
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares,
                    tick_size, price_limit_rate,
                    enabled, created_at, updated_at
                ) values (
                    ?, 'Test', 'KOSPI', 10000.00,
                    1000000, 1000000,
                    10.00, 30.00,
                    true, ?, ?
                )
                """,
                SYMBOL,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_price(
                    symbol, current_price, previous_close,
                    price_time, provider
                ) values (?, 10000.00, 10000.00, ?, 'TEST')
                """,
                SYMBOL,
                NOW
        );
        seedAccount(
                100L,
                "SOURCE",
                "MANUAL_PARTICIPANT",
                null,
                "0.00"
        );
        seedAccount(
                200L,
                "TARGET",
                "LIQUIDITY_PROVIDER",
                "LP:TARGET",
                "0.00"
        );
        seedAccount(
                201L,
                "FUNDER",
                "LIQUIDITY_PROVIDER",
                "LP:FUNDER",
                "500000000.00"
        );
        seedHolding(100L, 100_000L);
        seedHolding(200L, 10_000L);
        jdbcTemplate.update(
                """
                insert into stock_market_participant(
                    id, participant_code, display_name,
                    participant_type, status,
                    self_trade_group_id, created_at, updated_at
                ) values
                  (10, 'LP-TARGET', 'Target LP',
                   'LIQUIDITY_PROVIDER', 'ACTIVE',
                   'LP:TARGET', ?, ?),
                  (11, 'LP-FUNDER', 'Funding LP',
                   'LIQUIDITY_PROVIDER', 'ACTIVE',
                   'LP:FUNDER', ?, ?)
                """,
                NOW,
                NOW,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_market_participant_account(
                    participant_id, account_id,
                    account_role, desk_code,
                    effective_from, status,
                    created_at, updated_at
                ) values
                  (10, 200,
                   'LIQUIDITY_PROVIDER', ?,
                   ?, 'ACTIVE', ?, ?),
                  (11, 201,
                   'LIQUIDITY_PROVIDER', 'FUNDING',
                   ?, 'ACTIVE', ?, ?)
                """,
                SYMBOL,
                BUSINESS_DATE.minusDays(10),
                NOW,
                NOW,
                BUSINESS_DATE.minusDays(10),
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_liquidity_mandate(
                    id, participant_id, account_id,
                    symbol, mandate_code,
                    execution_mode, status,
                    contract_start_date,
                    target_spread_ticks, max_spread_ticks,
                    max_order_quantity, reference_daily_volume,
                    target_open_participation_rate,
                    max_open_participation_rate,
                    max_single_order_participation_rate,
                    external_depth_levels,
                    max_external_depth_participation_rate,
                    daily_execution_participation_rate,
                    daily_submission_multiplier,
                    target_inventory_quantity,
                    inventory_band_quantity,
                    inventory_skew_ticks,
                    primary_regime_weight,
                    liquidity_size_sensitivity,
                    volatility_spread_max_ticks,
                    price_regime_max_skew_ticks,
                    passive_only,
                    minimum_quote_lifetime_seconds,
                    reprice_threshold_ticks,
                    order_ttl_seconds,
                    quote_interval_seconds,
                    daily_loss_limit_amount,
                    policy_version,
                    created_at, updated_at
                ) values (
                    1, 10, 200,
                    ?, 'LP-TEST001',
                    'LIVE', 'ACTIVE',
                    ?,
                    2, 8,
                    1000, 100000,
                    0.050000, 0.080000, 0.010000,
                    5, 0.100000,
                    0.100000, 2.0000,
                    10000, 5000, 3,
                    0.700000, 0.250000,
                    4, 1, true,
                    30, 2, 300, 30,
                    1000000.00, 1,
                    ?, ?
                )
                """,
                SYMBOL,
                BUSINESS_DATE.minusDays(10),
                NOW,
                NOW
        );
    }

    private void seedAccount(
            long accountId,
            String accountCode,
            String participantCategory,
            String selfTradeGroupId,
            String cash
    ) {
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, account_code, status,
                    participant_category, self_trade_group_id,
                    cash_balance, created_at, updated_at
                ) values (?, ?, 'ACTIVE', ?, ?, ?, ?, ?)
                """,
                accountId,
                accountCode,
                participantCategory,
                selfTradeGroupId,
                new java.math.BigDecimal(cash),
                NOW,
                NOW
        );
    }

    private void seedScheduledUnderwriterSupply(long accountId) {
        jdbcTemplate.update(
                """
                insert into stock_underwriting_contract(
                    id, contract_code, symbol,
                    participant_id, account_id,
                    total_issue_quantity,
                    tradable_allocation_quantity,
                    locked_allocation_quantity,
                    external_allocation_quantity,
                    underwritten_quantity, issue_price,
                    status, policy_version,
                    created_at, updated_at
                ) values (
                    90, 'UW-TEST001', ?,
                    90, ?,
                    1000000, 500000, 500000,
                    0, 500000, 10000.00,
                    'ALLOCATED', 1,
                    ?, ?
                )
                """,
                SYMBOL,
                accountId,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_market_policy_version(
                    policy_scope, scope_key, version_no,
                    effective_business_date, status, config_json,
                    change_reason, changed_by, created_at, updated_at
                ) values (
                    'UNDERWRITING_CONTRACT', 'UW-TEST001', 2,
                    ?, 'SCHEDULED', ?,
                    'scheduled checkpoint', 'TEST', ?, ?
                )
                """,
                BUSINESS_DATE.plusDays(1),
                """
                {
                  "preset":"DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1",
                  "activationAction":"ACTIVATE_SUPPLY",
                  "contractId":90,
                  "contractCode":"UW-TEST001",
                  "symbol":"TEST001",
                  "capacityReferenceContractVersion":1,
                  "capacityReferenceDailyVolume":100000,
                  "requiredCheckpointQuantity":36750
                }
                """,
                NOW,
                NOW
        );
    }

    private void seedHolding(long accountId, long quantity) {
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity,
                    reserved_quantity, average_price, updated_at
                ) values (?, ?, ?, 0, 10000.00, ?)
                """,
                accountId,
                SYMBOL,
                quantity,
                NOW
        );
    }

    private Path batchH2Ddl() {
        Path workingDirectory = Path.of(System.getProperty("user.dir"));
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

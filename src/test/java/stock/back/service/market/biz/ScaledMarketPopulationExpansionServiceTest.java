package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketPopulationExpansionRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketPopulationExpansionServiceTest {

    private static final List<String> PROFILE_TYPES = List.of(
            "NEWS_REACTIVE", "MOMENTUM_FOLLOWER", "CONTRARIAN", "LOSS_AVERSE",
            "OVERCONFIDENT", "HERD_FOLLOWER", "PASSIVE_LIMIT_TRADER", "NOISE_TRADER",
            "VALUE_ANCHOR", "SCALPER", "DAY_TRADER", "SWING_TRADER",
            "LONG_TERM_HOLDER", "PAYDAY_ACCUMULATOR", "DIVIDEND_REINVESTOR",
            "LIMIT_DOWN_TRAPPED", "AVERAGE_DOWN_BUYER", "STOP_LOSS_TRADER",
            "FOMO_BUYER", "PANIC_SELLER", "DIP_BUYER", "PROFIT_LOCKER",
            "LIQUIDITY_AVOIDANT", "CASH_DEFENSIVE", "WHALE",
            "SMALL_DIVERSIFIER", "OBSERVER"
    );

    private static final LocalDate ACTIVE_DATE = LocalDate.of(2028, 1, 10);
    private static final LocalDate EFFECTIVE_DATE = ACTIVE_DATE.plusDays(1);
    private static final LocalDateTime NOW = ACTIVE_DATE.atTime(18, 30);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketPopulationExpansionService service;
    private SimulationClockService clockService;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:population_expansion_"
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

        clockService = mock(SimulationClockService.class);
        SimulationMarketSessionService sessionService =
                mock(SimulationMarketSessionService.class);
        MarketLedgerFreezeGuard freezeGuard = mock(MarketLedgerFreezeGuard.class);
        when(clockService.currentSnapshot()).thenReturn(
                new SimulationClockSnapshot(
                        ACTIVE_DATE,
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        43_200,
                        false,
                        true,
                        0L,
                        null,
                        null
                )
        );
        when(sessionService.openTime()).thenReturn(LocalTime.of(9, 0));
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market population expansion"
        )).thenReturn(EFFECTIVE_DATE);
        service = new ScaledMarketPopulationExpansionService(
                jdbcTemplate,
                new ObjectMapper(),
                clockService,
                sessionService,
                freezeGuard
        );
        seedContract();
        seedAutoParticipant(101L, "auto-a", "100.01", "9.99", 10L);
        seedAutoParticipant(102L, "auto-b", "200.02", "10.01", 11L);
        seedInstitution();
    }

    @Test
    void expand_autoOnlyToFifteenHundred_createsExecutionShardsWithoutAssetInflation() {
        seedEveryExecutionProfile();
        var result = service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        1_500,
                        1,
                        "bounded execution shards for the represented retail population"
                ),
                "admin-user"
        );

        assertThat(result.targetAutoParticipantCount()).isEqualTo(1_500);
        assertThat(count("stock_auto_participant")).isEqualTo(1_500);
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(distinct behavior_seed)
                  from stock_auto_participant
                 where enabled = true and withdrawn_at is null
                """,
                Integer.class
        )).isEqualTo(1_500);
        assertThat(jdbcTemplate.queryForMap("""
                select represented_population_count as represented_count,
                       execution_account_count as execution_count,
                       target_auto_participant_aum as target_aum,
                       model_contract
                  from stock_auto_profile_population_contract
                 where contract_version = 1
                """))
                .containsEntry("represented_count", 150_000L)
                .containsEntry("execution_count", 1_500)
                .containsEntry("target_aum", new BigDecimal("2400.03"))
                .containsEntry("model_contract", "PROFILE_COHORT_EXECUTION_SHARDS");
        assertThat(jdbcTemplate.queryForObject("""
                select sum(represented_population_count)
                  from stock_auto_profile_cohort
                 where enabled = true
                """, Long.class)).isEqualTo(150_000L);
        assertThat(jdbcTemplate.queryForObject("""
                select sum(execution_account_count)
                  from stock_auto_profile_cohort
                 where enabled = true
                """, Long.class)).isEqualTo(1_500L);
        assertThat(jdbcTemplate.queryForObject("""
                select target_partition_count
                  from stock_auto_profile_cohort
                 where profile_type = 'SCALPER'
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                select target_partition_count
                  from stock_auto_profile_cohort
                 where profile_type = 'LONG_TERM_HOLDER'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                select sum(target_partition_count)
                  from stock_auto_profile_cohort
                 where enabled = true
                """, Long.class)).isEqualTo(33L);
        assertThat(roleCash("AUTO_PARTICIPANT"))
                .isEqualByComparingTo("300.03");
        assertThat(roleHoldingQuantity("AUTO_PARTICIPANT")).isEqualTo(21L);
        assertThat(roleHoldingCost("AUTO_PARTICIPANT"))
                .isEqualByComparingTo("2100.00");
        assertThat(count("stock_institution_portfolio")).isEqualTo(1);
        assertThat(count("stock_institution_symbol_mandate")).isEqualTo(1);
    }

    @Test
    void expand_toOneHundredFiftyThousand_preparesResumableWorkWithoutPartialActivation() {
        seedEveryExecutionProfile();

        var result = service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        150_000,
                        1,
                        "prepare actual automatic-participant accounts"
                ),
                "admin-user"
        );

        assertThat(result.status()).isEqualTo("PREPARING");
        assertThat(result.sourceAutoParticipantCount()).isEqualTo(27);
        assertThat(result.targetAutoParticipantCount()).isEqualTo(150_000);
        assertThat(result.sourceWorkCount()).isEqualTo(149_973);
        assertThat(result.completedSourceWorkCount()).isZero();
        assertThat(count("stock_auto_participant")).isEqualTo(27);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_market_population_expansion_work "
                        + "where expansion_id = ?",
                Integer.class,
                result.expansionId()
        )).isEqualTo(27);
        assertThat(jdbcTemplate.queryForObject(
                "select sum(target_group_size) "
                        + "from stock_market_population_expansion_work "
                        + "where expansion_id = ?",
                Long.class,
                result.expansionId()
        )).isEqualTo(150_000L);
        assertThat(count("stock_market_population_expansion_account")).isZero();
        assertThat(roleCash("AUTO_PARTICIPANT"))
                .isEqualByComparingTo(result.autoCashAmount());
        assertThat(roleHoldingQuantity("AUTO_PARTICIPANT"))
                .isEqualTo(result.autoHoldingQuantity());
    }

    @Test
    void expand_toOneHundredFiftyThousand_withUnrebasedAum_rejectsWithoutChangingLiveAssets() {
        seedEveryExecutionProfile();
        jdbcTemplate.update(
                "update stock_account set cash_balance = cash_balance + 1200.00 where id = 99"
        );
        BigDecimal autoBefore = marketAum("AUTO_PARTICIPANT");
        BigDecimal custodyBefore = marketAum("SYSTEM_CUSTODY");

        assertThatThrownBy(() -> service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        150_000,
                        1,
                        "actual accounts must not partially rebase live assets"
                ),
                "admin-user"
        )).hasMessageContaining(
                "Complete the price-capital rebase first"
        );

        assertThat(marketAum("AUTO_PARTICIPANT"))
                .isEqualByComparingTo(autoBefore);
        assertThat(marketAum("SYSTEM_CUSTODY"))
                .isEqualByComparingTo(custodyBefore);
        assertThat(count("stock_market_population_expansion")).isZero();
        assertThat(count("stock_account_asset_transfer")).isZero();
    }

    @Test
    void expand_completedRequestAfterManualAumChange_returnsImmutableCompletedContract() {
        seedEveryExecutionProfile();
        var request = new ScaledMarketPopulationExpansionRequest(
                1_500,
                1,
                "completed expansion must remain tied to its capital snapshot"
        );
        var first = service.expand(request, "admin-user");

        jdbcTemplate.update(
                "update stock_account set cash_balance = cash_balance + 100.00 where id = 99"
        );
        var repeated = service.expand(request, "admin-user");

        assertThat(repeated.expansionId()).isEqualTo(first.expansionId());
        assertThat(jdbcTemplate.queryForObject(
                "select target_auto_participant_aum "
                        + "from stock_auto_profile_population_contract "
                        + "where contract_version = 1",
                BigDecimal.class
        )).isEqualByComparingTo("2400.03");
    }

    @Test
    void expand_toFifteenHundredWithAcceleratedClock_rejectsBeforeMutation() {
        when(clockService.currentSnapshot()).thenReturn(
                new SimulationClockSnapshot(
                        ACTIVE_DATE,
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        NOW,
                        ACTIVE_DATE.atStartOfDay(),
                        7_200,
                        false,
                        true,
                        0L,
                        null,
                        null
                )
        );

        assertThatThrownBy(() -> service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        1_500,
                        1,
                        "accelerated clock must not activate the supported cohort"
                ),
                "admin-user"
        )).hasMessageContaining(
                "requires at least 43200 real seconds per simulation day"
        );
        assertThat(count("stock_market_population_expansion")).isZero();
    }

    @Test
    void expand_withLowerDerivedAutoAum_transfersExcessAssetsToCustodyWithoutCreatingCapital() {
        seedEveryExecutionProfile();
        jdbcTemplate.update(
                "update stock_account set cash_balance = cash_balance + 1200.00 where id = 99"
        );
        BigDecimal combinedBefore = marketAum("AUTO_PARTICIPANT")
                .add(marketAum("SYSTEM_CUSTODY"));

        service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        1_500,
                        1,
                        "normalize the automatic program to the residual household resident-equity AUM"
                ),
                "admin-user"
        );

        assertThat(marketAum("AUTO_PARTICIPANT"))
                .isEqualByComparingTo("1200.03");
        assertThat(marketAum("AUTO_PARTICIPANT")
                .add(marketAum("SYSTEM_CUSTODY")))
                .isEqualByComparingTo(combinedBefore);
        assertThat(jdbcTemplate.queryForObject("""
                select target_auto_participant_aum
                  from stock_auto_profile_population_contract
                 where contract_version = 1
                """, BigDecimal.class)).isEqualByComparingTo("1200.03");
    }

    private void seedEveryExecutionProfile() {
        jdbcTemplate.update(
                "update stock_auto_participant set profile_type = ? where user_key = 'auto-a'",
                PROFILE_TYPES.get(0)
        );
        jdbcTemplate.update(
                "update stock_auto_participant set profile_type = ? where user_key = 'auto-b'",
                PROFILE_TYPES.get(1)
        );
        for (int index = 2; index < PROFILE_TYPES.size(); index++) {
            long accountId = 101L + index;
            String userKey = "profile-source-" + index;
            seedAutoParticipant(accountId, userKey, "0.00", "0.00", 0L);
            jdbcTemplate.update(
                    "update stock_auto_participant set profile_type = ? where user_key = ?",
                    PROFILE_TYPES.get(index),
                    userKey
            );
        }
        jdbcTemplate.update(
                "update stock_auto_participant_population_contract "
                        + "set engine_participant_count = ? where contract_version = 1",
                PROFILE_TYPES.size()
        );
    }

    @Test
    void expand_activeAutomaticAccountWithoutParticipant_rejectsBeforeMutation() {
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (999, 'orphan-auto-account', 'ACTIVE',
                          'AUTO_PARTICIPANT', 'AUTO:orphan-auto-account',
                          1.00, ?, ?)
                """,
                NOW,
                NOW
        );

        assertThatThrownBy(() -> service.expand(
                new ScaledMarketPopulationExpansionRequest(
                        5,
                        1,
                        "identity mismatch must fail before expansion"
                ),
                "admin-user"
        )).hasMessageContaining(
                "participantWithoutActiveAccount=0, activeAccountWithoutParticipant=1"
        );
        assertThat(count("stock_market_population_expansion")).isZero();
        assertThat(count("stock_auto_participant")).isEqualTo(2);
    }

    private void seedContract() {
        jdbcTemplate.update("""
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    baseline_close_run_id, baseline_business_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares, target_market_capitalization,
                    target_daily_volume, target_daily_turnover_lower,
                    target_daily_turnover_upper, effective_business_date,
                    share_rebase_plan_id, price_capital_rebase_plan_id,
                    role_capacity_plan_id, status, change_reason, created_by,
                    created_at, schedule_reason, scheduled_by, scheduled_at,
                    activated_at
                ) values (
                    1, 'KOSPI_COMMON', DATE '2026-07-30',
                    7, DATE '2028-01-09', 0.01000000, 1,
                    1000, 1000000.00, 1000, 10000.00, 20000.00,
                    ?, 11, 21, 31, 'ACTIVE', 'test', 'TEST', ?,
                    'test', 'TEST', ?, ?
                )
                """, ACTIVE_DATE, NOW, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_auto_participant_population_contract(
                    contract_version, engine_participant_count,
                    target_auto_submitted_order_count,
                    target_auto_participant_aum,
                    target_auto_participant_aum_rate,
                    capital_basis, created_at, updated_at
                ) values (1, 2, 100, 2400.00, 0.10000000,
                          'PRESERVE_BASELINE_AUM_RATE', ?, ?)
                """, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_scaled_market_role_capacity_plan(
                    plan_id, price_capital_plan_id,
                    target_liquidity_mandate_count,
                    target_auto_market_config_count,
                    target_institution_portfolio_count,
                    target_institution_mandate_count,
                    target_institution_gross_participation_rate,
                    minimum_institution_buy_participation_rate,
                    minimum_institution_sell_participation_rate, created_at
                ) values (31, 21, 1, 1, 1, 1,
                          0.200000, 0.050000, 0.050000, ?)
                """, NOW);
        jdbcTemplate.update("""
                insert into stock_price(
                    symbol, current_price, previous_close,
                    price_time, provider
                ) values ('TEST001', 100.00, 100.00, ?, 'TEST')
                """, NOW);
        jdbcTemplate.update("""
                insert into stock_account(
                    id, user_key, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (99, 'manual-retail', 'ACTIVE', 'MANUAL_PARTICIPANT',
                          'MANUAL:manual-retail', 12270689997599.97, ?, ?)
                """, NOW, NOW);
    }

    private void seedAutoParticipant(
            long accountId,
            String userKey,
            String cash,
            String recurringCash,
            long holdingQuantity
    ) {
        jdbcTemplate.update("""
                insert into stock_account(
                    id, user_key, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (?, ?, 'ACTIVE', 'AUTO_PARTICIPANT', ?, ?, ?, ?)
                """, accountId, userKey, "AUTO:" + userKey, cash, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_auto_participant(
                    user_key, display_name, enabled, profile_type,
                    behavior_seed, recurring_cash_amount,
                    recurring_cash_interval_value,
                    recurring_cash_interval_unit, created_at, updated_at
                ) values (?, ?, true, 'NOISE_TRADER', ?, ?, 1, 'MONTH', ?, ?)
                """, userKey, userKey, accountId, recurringCash, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_auto_participant_symbol_config(
                    user_key, symbol, enabled, intensity, updated_at
                ) values (?, 'TEST001', true, 5, ?)
                """, userKey, NOW);
        jdbcTemplate.update("""
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (?, 'TEST001', ?, 0, 100.00, ?)
                """, accountId, holdingQuantity, NOW);
        jdbcTemplate.update("""
                insert into stock_auto_participant_position_state(
                    account_id, symbol, position_opened_business_date,
                    holding_trading_days, average_down_rounds,
                    peak_close_price, last_seen_business_date, updated_at
                ) values (?, 'TEST001', ?, 3, 0, 110.00, ?, ?)
                """, accountId, ACTIVE_DATE.minusDays(3), ACTIVE_DATE, NOW);
        jdbcTemplate.update("""
                insert into stock_auto_participant_performance_state(
                    account_id, recent_profitable_trading_days,
                    recent_closed_trading_days,
                    last_seen_business_date, updated_at
                ) values (?, 1, 2, ?, ?)
                """, accountId, ACTIVE_DATE, NOW);
    }

    private void seedInstitution() {
        jdbcTemplate.update("""
                insert into stock_market_participant(
                    id, participant_code, display_name, participant_type,
                    status, self_trade_group_id, created_at, updated_at
                ) values (301, 'INST-1', '기관 1',
                          'INSTITUTIONAL_INVESTOR', 'ACTIVE',
                          'INSTITUTION:INST-1', ?, ?)
                """, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_account(
                    id, user_key, account_code, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (201, 'institution-1', 'INST-1', 'ACTIVE',
                          'INSTITUTIONAL_INVESTOR', 'INSTITUTION:INST-1',
                          300.03, ?, ?)
                """, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_market_participant_account(
                    participant_id, account_id, account_role, desk_code,
                    effective_from, status, created_at, updated_at
                ) values (301, 201, 'INSTITUTIONAL_INVESTOR',
                          'INSTITUTION:INST-1', ?, 'ACTIVE', ?, ?)
                """, ACTIVE_DATE, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_institution_portfolio(
                    id, participant_id, account_id, portfolio_code,
                    display_name, investment_style, execution_mode, status,
                    base_stock_allocation_rate, min_stock_allocation_rate,
                    max_stock_allocation_rate, decision_interval_minutes,
                    build_horizon_days, build_participation_rate,
                    rebalance_horizon_days, passive_expiry_escalation_count,
                    next_decision_at, policy_version, created_at, updated_at
                ) values (401, 301, 201, 'INST-1', '기관 1',
                          'BALANCED_LONG_TERM', 'LIVE', 'ACTIVE',
                          0.700000, 0.500000, 0.900000, 60,
                          20, 0.120000, 10, 3, ?, 1, ?, ?)
                """, EFFECTIVE_DATE.atTime(9, 0), NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_institution_symbol_mandate(
                    id, portfolio_id, symbol, base_symbol_weight,
                    min_portfolio_allocation_rate,
                    max_portfolio_allocation_rate,
                    reference_daily_volume, daily_participation_rate,
                    enabled, created_at, updated_at
                ) values (501, 401, 'TEST001', 1.000000,
                          0.000000, 1.000000, 1000, 0.090000,
                          true, ?, ?)
                """, NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (201, 'TEST001', 14, 0, 200.00, ?)
                """, NOW);
        jdbcTemplate.update("""
                insert into stock_market_policy_version(
                    policy_scope, scope_key, version_no,
                    effective_business_date, status, config_json,
                    change_reason, changed_by, created_at, updated_at
                ) values ('INSTITUTIONAL_PORTFOLIO', 'INST-1', 1,
                          ?, 'ACTIVE', ?, 'test', 'TEST', ?, ?)
                """, ACTIVE_DATE, institutionPolicyJson(), NOW, NOW);
        jdbcTemplate.update("""
                insert into stock_scaled_market_institution_capacity_plan(
                    plan_id, portfolio_id, account_id, portfolio_code,
                    investment_style, source_policy_version,
                    target_policy_version, symbol, source_mandate_id,
                    source_base_symbol_weight, target_base_symbol_weight,
                    source_max_portfolio_allocation_rate,
                    target_max_portfolio_allocation_rate,
                    source_reference_daily_volume,
                    target_reference_daily_volume,
                    source_daily_participation_rate,
                    target_daily_participation_rate,
                    target_min_portfolio_allocation_rate,
                    target_price_pressure_sensitivity,
                    target_momentum_sensitivity,
                    target_value_sensitivity,
                    target_report_sensitivity, created_at
                ) values (31, 401, 201, 'INST-1', 'BALANCED_LONG_TERM',
                          1, 2, 'TEST001', 501, 1.000000, 1.000000,
                          1.000000, 1.000000, 1000, 1000,
                          0.090000, 0.090000, 0.000000,
                          0.000000, 0.000000, 0.000000, 0.000000, ?)
                """, NOW);
        jdbcTemplate.update("""
                insert into stock_institution_execution_program(
                    portfolio_id, symbol, policy_version,
                    program_generation, side, status, arrival_price,
                    target_quantity, remaining_quantity, committed_quantity,
                    target_amount, residual_target_amount,
                    cumulative_filled_quantity, cumulative_filled_amount,
                    started_trade_date, target_completion_date,
                    urgency_rate, effective_participation_rate,
                    intraday_market_volume, pov_headroom_quantity,
                    scheduled_daily_quantity, schedule_headroom_quantity,
                    schedule_trade_date, consecutive_passive_expiry_count,
                    version, created_at, updated_at
                ) values (
                    401, 'TEST001', 1, 1, 'BUY', 'ACTIVE', 100.00,
                    10, 10, 0, 1000.00, 0.00, 0, 0.00,
                    ?, ?, 0.500000, 0.030000, 1000, 10,
                    10, 10, ?, 0, 0, ?, ?
                )
                """,
                ACTIVE_DATE,
                EFFECTIVE_DATE,
                ACTIVE_DATE,
                NOW,
                NOW
        );
    }

    private String institutionPolicyJson() {
        return """
                {"portfolioCode":"INST-1","displayName":"기관 1",
                 "buildParticipationRate":0.120000,
                 "mandates":[{"symbol":"TEST001",
                 "dailyParticipationRate":0.090000}]}
                """;
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject(
                "select count(*) from " + table,
                Integer.class
        );
    }

    private BigDecimal decimal(String sql) {
        return jdbcTemplate.queryForObject(sql, BigDecimal.class);
    }

    private BigDecimal roleCash(String participantCategory) {
        return jdbcTemplate.queryForObject("""
                select sum(cash_balance)
                  from stock_account
                 where status = 'ACTIVE'
                   and participant_category = ?
                """, BigDecimal.class, participantCategory);
    }

    private BigDecimal marketAum(String participantCategory) {
        return jdbcTemplate.queryForObject("""
                select coalesce(sum(account.cash_balance), 0)
                       + coalesce((
                           select sum(holding.quantity * coalesce(
                               price.current_price, holding.average_price, 0
                           ))
                             from stock_holding holding
                             join stock_account holding_account
                               on holding_account.id = holding.account_id
                              and holding_account.status = 'ACTIVE'
                              and holding_account.participant_category = ?
                             left join stock_price price on price.symbol = holding.symbol
                       ), 0)
                  from stock_account account
                 where account.status = 'ACTIVE'
                   and account.participant_category = ?
                """, BigDecimal.class, participantCategory, participantCategory);
    }

    private long roleHoldingQuantity(String participantCategory) {
        return jdbcTemplate.queryForObject("""
                select sum(holding.quantity)
                  from stock_holding holding
                  join stock_account account on account.id = holding.account_id
                 where account.status = 'ACTIVE'
                   and account.participant_category = ?
                """, Long.class, participantCategory);
    }

    private BigDecimal roleHoldingCost(String participantCategory) {
        return jdbcTemplate.queryForObject("""
                select sum(holding.quantity * holding.average_price)
                  from stock_holding holding
                  join stock_account account on account.id = holding.account_id
                 where account.status = 'ACTIVE'
                   and account.participant_category = ?
                """, BigDecimal.class, participantCategory);
    }

    private String batchH2Ddl() {
        Path modulePath = Path.of("").toAbsolutePath().normalize();
        Path repositoryRoot = "stock-back-service".equals(
                modulePath.getFileName().toString()
        ) ? modulePath.getParent() : modulePath;
        Path ddl = repositoryRoot.resolve(
                "stock-batch-service/src/main/resources/db/ddl/stock_h2.sql"
        );
        assertThat(Files.isRegularFile(ddl)).isTrue();
        return ddl.toString();
    }
}

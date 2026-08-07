package stock.back.service.market.biz;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.ScaledMarketContractScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketContractScheduleServiceTest {

    private static final long CONTRACT_VERSION = 51L;
    private static final long SHARE_PLAN_ID = 71L;
    private static final long PRICE_PLAN_ID = 72L;
    private static final long ROLE_PLAN_ID = 73L;
    private static final LocalDate BASELINE_DATE =
            LocalDate.of(2027, 2, 9);
    private static final LocalDate PREPARING_DATE =
            BASELINE_DATE.plusDays(1);
    private static final LocalDateTime NOW =
            PREPARING_DATE.atTime(8, 40);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketContractScheduleService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_contract_schedule_"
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
                        PREPARING_DATE,
                        NOW,
                        PREPARING_DATE.atStartOfDay(),
                        NOW,
                        PREPARING_DATE.atStartOfDay(),
                        7_200,
                        true,
                        false,
                        0L,
                        null,
                        null
                )
        );
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market contract schedule"
        )).thenReturn(PREPARING_DATE);
        service = new ScaledMarketContractScheduleService(
                jdbcTemplate,
                clockService,
                freezeGuard
        );
        seedContract();
        seedTargetAndRuntime();
        seedPlans();
    }

    @Test
    void schedule_exactShareAndPricePlans_pinsContract() {
        var result = service.schedule(
                CONTRACT_VERSION,
                new ScaledMarketContractScheduleRequest(
                        PREPARING_DATE,
                        SHARE_PLAN_ID,
                        PRICE_PLAN_ID,
                        ROLE_PLAN_ID,
                        "activate exact one-hundredth market"
                ),
                "schedule-admin"
        );

        assertThat(result.status()).isEqualTo("SCHEDULED");
        assertThat(result.shareRebasePlanId())
                .isEqualTo(SHARE_PLAN_ID);
        assertThat(result.priceCapitalRebasePlanId())
                .isEqualTo(PRICE_PLAN_ID);
        assertThat(result.roleCapacityPlanId())
                .isEqualTo(ROLE_PLAN_ID);
        assertThat(result.targetIssuedShares()).isEqualTo(100L);
        assertThat(jdbcTemplate.queryForMap(
                """
                select status, share_rebase_plan_id,
                       price_capital_rebase_plan_id,
                       role_capacity_plan_id,
                       schedule_reason, scheduled_by, scheduled_at
                  from stock_scaled_market_contract
                 where contract_version = ?
                """,
                CONTRACT_VERSION
        ))
                .containsEntry("status", "SCHEDULED")
                .containsEntry(
                        "share_rebase_plan_id",
                        SHARE_PLAN_ID
                )
                .containsEntry(
                        "price_capital_rebase_plan_id",
                        PRICE_PLAN_ID
                )
                .containsEntry(
                        "role_capacity_plan_id",
                        ROLE_PLAN_ID
                )
                .containsEntry(
                        "schedule_reason",
                        "activate exact one-hundredth market"
                )
                .containsEntry("scheduled_by", "schedule-admin")
                .containsEntry(
                        "scheduled_at",
                        java.sql.Timestamp.valueOf(NOW)
                );
    }

    @Test
    void schedule_appliedEarlierPricePlan_pinsContract() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'APPLIED',
                       effective_business_date = ?,
                       applied_at = ?
                 where plan_id = ?
                """,
                PREPARING_DATE.minusDays(1),
                NOW.minusMinutes(1),
                PRICE_PLAN_ID
        );

        var result = service.schedule(
                CONTRACT_VERSION,
                new ScaledMarketContractScheduleRequest(
                        PREPARING_DATE,
                        SHARE_PLAN_ID,
                        PRICE_PLAN_ID,
                        ROLE_PLAN_ID,
                        "activate after capital and inventory distribution"
                ),
                "schedule-admin"
        );

        assertThat(result.status()).isEqualTo("SCHEDULED");
        assertThat(result.priceCapitalRebasePlanId())
                .isEqualTo(PRICE_PLAN_ID);
    }

    @Test
    void schedule_appliedEarlierPriceAndRolePlans_pinsContract() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'APPLIED',
                       effective_business_date = ?,
                       applied_at = ?
                 where plan_id in (?, ?)
                """,
                PREPARING_DATE.minusDays(1),
                NOW.minusMinutes(1),
                PRICE_PLAN_ID,
                ROLE_PLAN_ID
        );

        var result = service.schedule(
                CONTRACT_VERSION,
                new ScaledMarketContractScheduleRequest(
                        PREPARING_DATE,
                        SHARE_PLAN_ID,
                        PRICE_PLAN_ID,
                        ROLE_PLAN_ID,
                        "activate after completed role reconstruction"
                ),
                "schedule-admin"
        );

        assertThat(
                result.status()
                        + "|" + result.priceCapitalRebasePlanStatus()
                        + "|" + result.roleCapacityPlanStatus()
        ).isEqualTo("SCHEDULED|APPLIED|APPLIED");
    }

    @Test
    void schedule_pricePlanNotScheduled_keepsContractDraft() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set status = 'CANCELLED'
                 where plan_id = ?
                """,
                PRICE_PLAN_ID
        );

        assertThatThrownBy(() -> service.schedule(
                CONTRACT_VERSION,
                new ScaledMarketContractScheduleRequest(
                        PREPARING_DATE,
                        SHARE_PLAN_ID,
                        PRICE_PLAN_ID,
                        ROLE_PLAN_ID,
                        "must reject cancelled price plan"
                ),
                "schedule-admin"
        )).hasMessageContaining(
                "one same-day SCHEDULED or earlier APPLIED price plan"
        );
        assertThat(jdbcTemplate.queryForObject(
                """
                select status
                  from stock_scaled_market_contract
                 where contract_version = ?
                """,
                String.class,
                CONTRACT_VERSION
        )).isEqualTo("DRAFT");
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
                    259, ?, 0.01000000, 1,
                    100, 20000.00, 1, 100.00, 200.00,
                    'DRAFT', 'test draft contract', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                BASELINE_DATE,
                NOW.minusDays(1)
        );
    }

    private void seedTargetAndRuntime() {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol,
                    target_issued_share_weight,
                    target_market_cap_weight,
                    target_issued_shares,
                    target_tradable_shares,
                    target_reference_price,
                    target_market_capitalization,
                    target_daily_volume,
                    distributed_tradable_share_rate,
                    lifecycle_status,
                    activation_business_date,
                    created_at, updated_at
                ) values (
                    ?, 'TEST001', 1.00000000, 1.00000000,
                    100, 100, 200.00, 20000.00, 1,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                PREPARING_DATE,
                NOW.minusDays(1),
                NOW.minusDays(1)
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
                    21000.00, 1.00000000,
                    'PRESERVE_BASELINE_AUM_RATE', ?, ?
                )
                """,
                CONTRACT_VERSION,
                NOW.minusDays(1),
                NOW.minusDays(1)
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    behavior_model_version, status, effective_trade_date,
                    runtime_enabled, policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values (
                    'V5', 'ACTIVE', ?, true,
                    '{"model":"V5","algorithmRevision":"V5-FRESH-1"}',
                    'TEST', ?, ?, null
                )
                """,
                PREPARING_DATE.minusDays(1),
                NOW.minusDays(1),
                NOW.minusDays(1)
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares, tick_size,
                    price_limit_rate, enabled, created_at, updated_at
                ) values (
                    'TEST001', 'Test One', 'KOSPI', 200.00,
                    100, 100, 1.00, 30.00, true, ?, ?
                )
                """,
                NOW.minusDays(1),
                NOW.minusMinutes(5)
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_market_config(
                    symbol, enabled, market_status, updated_at
                ) values ('TEST001', true, 'CLOSED', ?)
                """,
                NOW.minusMinutes(5)
        );
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status,
                    participant_category, self_trade_group_id,
                    cash_balance, created_at, updated_at
                ) values (
                    1001, 'auto-test-001', 'AUTO-TEST-001',
                    'ACTIVE', 'AUTO_PARTICIPANT', null,
                    1000.00, ?, ?
                )
                """,
                NOW.minusDays(1),
                NOW.minusMinutes(5)
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant(
                    user_key, display_name, enabled, profile_type,
                    behavior_seed, created_at, updated_at
                ) values (
                    'auto-test-001', 'Auto Test', true,
                    'NOISE_TRADER', 1001, ?, ?
                )
                """,
                NOW.minusDays(1),
                NOW.minusMinutes(5)
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity,
                    reserved_quantity, average_price, updated_at
                ) values (
                    1001, 'TEST001', 100, 0, 200.00, ?
                )
                """,
                NOW.minusMinutes(5)
        );
    }

    private void seedPlans() {
        insertPlan(
                SHARE_PLAN_ID,
                "SHARE_STRUCTURE",
                "APPLIED",
                "SHARES",
                "100.00000000",
                PREPARING_DATE.minusDays(1)
        );
        insertPlan(
                PRICE_PLAN_ID,
                "PRICE_CAPITAL",
                "SCHEDULED",
                "WEIGHTED_PRICE_KRW",
                "200.00000000",
                PREPARING_DATE
        );
        insertPlan(
                ROLE_PLAN_ID,
                "MARKET_ROLE_CAPACITY",
                "SCHEDULED",
                "DAILY_VOLUME",
                "1.00000000",
                PREPARING_DATE
        );
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_role_capacity_plan(
                    plan_id, price_capital_plan_id,
                    target_liquidity_mandate_count,
                    target_auto_market_config_count,
                    target_institution_portfolio_count,
                    target_institution_mandate_count,
                    created_at
                ) values (?, ?, 1, 1, 1, 1, ?)
                """,
                ROLE_PLAN_ID,
                PRICE_PLAN_ID,
                NOW.minusMinutes(35)
        );
    }

    private void insertPlan(
            long planId,
            String stage,
            String status,
            String unit,
            String targetValue,
            LocalDate effectiveDate
    ) {
        LocalDateTime appliedAt = "APPLIED".equals(status)
                ? NOW.minusMinutes(20)
                : null;
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_rebase_plan(
                    plan_id, contract_version, rebase_stage,
                    source_close_run_id, source_business_date,
                    source_state_version, effective_business_date,
                    status, target_numeric_value,
                    target_numeric_unit, change_reason,
                    created_by, created_at,
                    scheduled_at, scheduled_by, applied_at
                ) values (
                    ?, ?, ?, 259, ?,
                    7, ?, ?, ?, ?,
                    'test pinned plan', 'TEST', ?,
                    ?, 'TEST', ?
                )
                """,
                planId,
                CONTRACT_VERSION,
                stage,
                BASELINE_DATE,
                effectiveDate,
                status,
                targetValue,
                unit,
                NOW.minusMinutes(40),
                NOW.minusMinutes(30),
                appliedAt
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
        Path rootRelative = workingDirectory.resolve(
                "stock-batch-service/src/main/resources/db/ddl/"
                        + "stock_h2.sql"
        ).normalize();
        assertThat(rootRelative).isRegularFile();
        return rootRelative;
    }
}

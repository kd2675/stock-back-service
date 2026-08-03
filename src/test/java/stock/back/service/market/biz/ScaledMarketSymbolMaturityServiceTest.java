package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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

import stock.back.service.market.vo.ScaledMarketSymbolMaturityRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class ScaledMarketSymbolMaturityServiceTest {

    private static final long CONTRACT_VERSION = 51L;
    private static final LocalDate ACTIVE_DATE = LocalDate.of(2027, 2, 10);
    private static final LocalDate EFFECTIVE_DATE = ACTIVE_DATE.plusDays(1);
    private static final LocalDateTime NOW = ACTIVE_DATE.atTime(20, 0);

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketSymbolMaturityService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_maturity_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl()))
                .execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);

        SimulationClockService clockService = mock(SimulationClockService.class);
        SimulationClockSnapshot clock = new SimulationClockSnapshot(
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
        );
        when(clockService.currentSnapshot()).thenReturn(clock);
        MarketLedgerFreezeGuard freezeGuard =
                mock(MarketLedgerFreezeGuard.class);
        when(freezeGuard.acquireJdbcMutationPermit(
                "scaled-market symbol maturity promotion"
        )).thenReturn(ACTIVE_DATE);
        MarketRoleActivationDateService activationDateService =
                mock(MarketRoleActivationDateService.class);
        when(activationDateService.resolveNextOpeningDate(
                any(),
                eq(ACTIVE_DATE)
        )).thenReturn(EFFECTIVE_DATE);

        service = new ScaledMarketSymbolMaturityService(
                jdbcTemplate,
                clockService,
                freezeGuard,
                activationDateService
        );
        seedContract();
        seedRuntimeSymbol();
        seedCompletedClose();
    }

    @Test
    void promote_completedDistribution_persistsOneDayMaturityAudit() {
        var result = service.promote(
                CONTRACT_VERSION,
                "demo004",
                new ScaledMarketSymbolMaturityRequest(
                        "promote after the 100 percent fill checkpoint"
                ),
                "admin-user"
        );

        assertThat(result.symbol()).isEqualTo("DEMO004");
        assertThat(result.sourceLifecycleStatus()).isEqualTo("STRESS");
        assertThat(result.targetLifecycleStatus()).isEqualTo("MATURE");
        assertThat(result.sourceContractDistributedShareRate())
                .isEqualByComparingTo("0.05000000");
        assertThat(result.observedDistributedShareRate())
                .isEqualByComparingTo("1.00000000");
        assertThat(result.sourceUnderwriterQuantity()).isZero();
        assertThat(result.effectiveBusinessDate()).isEqualTo(EFFECTIVE_DATE);
        assertThat(jdbcTemplate.queryForMap(
                """
                select lifecycle_status,
                       distributed_tradable_share_rate,
                       activation_business_date
                  from stock_scaled_market_symbol_target
                 where contract_version = ?
                   and symbol = 'DEMO004'
                """,
                CONTRACT_VERSION
        )).containsEntry("lifecycle_status", "MATURE")
                .containsEntry(
                        "distributed_tradable_share_rate",
                        new BigDecimal("1.00000000")
                )
                .containsEntry(
                        "activation_business_date",
                        java.sql.Date.valueOf(EFFECTIVE_DATE)
                );
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_scaled_market_symbol_maturity_change
                 where contract_version = ?
                   and symbol = 'DEMO004'
                   and effective_business_date = ?
                """,
                Integer.class,
                CONTRACT_VERSION,
                EFFECTIVE_DATE
        )).isOne();
    }

    @Test
    void promote_underwriterInventoryRemains_rejectsWithoutMutation() {
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 1
                 where account_id = 101
                   and symbol = 'DEMO004'
                """
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 99
                 where account_id = 102
                   and symbol = 'DEMO004'
                """
        );

        assertThatThrownBy(() -> service.promote(
                CONTRACT_VERSION,
                "DEMO004",
                new ScaledMarketSymbolMaturityRequest("too early"),
                "admin-user"
        )).hasMessageContaining("not maturity-ready");

        assertThat(jdbcTemplate.queryForObject(
                """
                select lifecycle_status
                  from stock_scaled_market_symbol_target
                 where contract_version = ?
                   and symbol = 'DEMO004'
                """,
                String.class,
                CONTRACT_VERSION
        )).isEqualTo("STRESS");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) "
                        + "from stock_scaled_market_symbol_maturity_change",
                Integer.class
        )).isZero();
    }

    @Test
    void promote_preRebaseSourcePriceDiffers_rejectsWithoutMutation() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_symbol_target
                   set pre_rebase_issued_shares = 100,
                       pre_rebase_tradable_shares = 50,
                       pre_rebase_reference_price = 101.00
                 where contract_version = ?
                   and symbol = 'DEMO004'
                """,
                CONTRACT_VERSION
        );

        assertThatThrownBy(() -> service.promote(
                CONTRACT_VERSION,
                "DEMO004",
                new ScaledMarketSymbolMaturityRequest(
                        "pre-rebase source mismatch"
                ),
                "admin-user"
        )).hasMessageContaining("not maturity-ready");

        assertThat(jdbcTemplate.queryForObject(
                """
                select lifecycle_status
                  from stock_scaled_market_symbol_target
                 where contract_version = ?
                   and symbol = 'DEMO004'
                """,
                String.class,
                CONTRACT_VERSION
        )).isEqualTo("STRESS");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) "
                        + "from stock_scaled_market_symbol_maturity_change",
                Integer.class
        )).isZero();
    }

    @Test
    void promote_latestCompletedCloseIsStale_rejectsWithoutMutation() {
        LocalDate staleCloseDate = ACTIVE_DATE.minusDays(1);
        jdbcTemplate.update(
                """
                update stock_market_close_run
                   set business_date = ?
                 where id = 300
                """,
                staleCloseDate
        );
        jdbcTemplate.update(
                """
                update stock_order_book_daily_snapshot
                   set simulation_trade_date = ?
                 where close_run_id = 300
                   and symbol = 'DEMO004'
                """,
                staleCloseDate
        );

        assertThatThrownBy(() -> service.promote(
                CONTRACT_VERSION,
                "DEMO004",
                new ScaledMarketSymbolMaturityRequest(
                        "stale completed close must not authorize maturity"
                ),
                "admin-user"
        )).hasMessageContaining("not maturity-ready");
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
                    259, DATE '2027-02-09',
                    0.01000000, 2,
                    200, 20000.00, 200, 1000.00, 2000.00, null,
                    'DRAFT', 'test maturity contract', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                NOW
        );
        seedTarget("DEMO001", "MATURE", "1.00000000");
        seedTarget("DEMO004", "STRESS", "0.05000000");
    }

    private void seedTarget(
            String symbol,
            String lifecycle,
            String distributedRate
    ) {
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_symbol_target(
                    contract_version, symbol,
                    target_issued_share_weight, target_market_cap_weight,
                    target_issued_shares, target_tradable_shares,
                    target_reference_price, target_market_capitalization,
                    target_daily_volume, distributed_tradable_share_rate,
                    lifecycle_status, activation_business_date,
                    created_at, updated_at
                ) values (
                    ?, ?, 0.50000000, 0.50000000,
                    100, 50, 100.00, 10000.00,
                    100, ?, ?, ?, ?, ?
                )
                """,
                CONTRACT_VERSION,
                symbol,
                new BigDecimal(distributedRate),
                lifecycle,
                "MATURE".equals(lifecycle)
                        ? LocalDate.of(2027, 2, 9)
                        : LocalDate.of(2027, 2, 10),
                NOW,
                NOW
        );
    }

    private void seedRuntimeSymbol() {
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares, tick_size,
                    price_limit_rate, enabled, created_at, updated_at
                ) values (
                    'DEMO004', 'Demo Four', 'KOSPI', 100.00,
                    100, 50, 1.00, 30.00, true, ?, ?
                )
                """,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_market_config(
                    symbol, enabled, market_status, updated_at
                ) values ('DEMO004', true, 'CLOSED', ?)
                """,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status,
                    participant_category, self_trade_group_id,
                    cash_balance, created_at, updated_at
                ) values
                    (
                        101, 'maturity-underwriter', 'MATURITY-UW',
                        'ACTIVE', 'ISSUE_UNDERWRITER', 'UW:MATURITY',
                        0.00, ?, ?
                    ),
                    (
                        102, 'maturity-custody', 'MATURITY-CUSTODY',
                        'ACTIVE', 'SYSTEM_CUSTODY',
                        'SYSTEM_CUSTODY:DEFAULT', 0.00, ?, ?
                    )
                """,
                NOW,
                NOW,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values
                    (101, 'DEMO004', 0, 0, 100.00, ?),
                    (102, 'DEMO004', 100, 0, 100.00, ?)
                """,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_underwriting_contract(
                    id, contract_code, symbol, participant_id, account_id,
                    total_issue_quantity, tradable_allocation_quantity,
                    locked_allocation_quantity, external_allocation_quantity,
                    underwritten_quantity, issue_price, underwriting_type,
                    stabilization_quantity_limit, stabilization_amount_limit,
                    status, policy_version, created_at, updated_at
                ) values (
                    201, 'MATURITY-DEMO004', 'DEMO004', 301, 101,
                    100, 50, 50, 0, 50, 100.00,
                    'FIRM_COMMITMENT', 50, 5000.00,
                    'COMPLETED', 7, ?, ?
                )
                """,
                NOW,
                NOW
        );
    }

    private void seedCompletedClose() {
        jdbcTemplate.update(
                """
                insert into stock_market_close_run(
                    id, symbol, business_date, closed_at, status,
                    created_at, completed_at
                ) values (
                    300, null, ?, ?, 'COMPLETED', ?, ?
                )
                """,
                ACTIVE_DATE,
                ACTIVE_DATE.atTime(18, 0),
                ACTIVE_DATE.atTime(18, 0),
                ACTIVE_DATE.atTime(18, 5)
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
                    300, 'DEMO004', ?, ?, 'Demo Four', 'KOSPI', true,
                    true, 'CLOSED',
                    100, 50,
                    100.00, 1.00, 30.00,
                    100.00, 100.00, 10000.00,
                    100, 1, 100, ?
                )
                """,
                ACTIVE_DATE,
                ACTIVE_DATE.atTime(18, 5),
                ACTIVE_DATE.atTime(18, 5)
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

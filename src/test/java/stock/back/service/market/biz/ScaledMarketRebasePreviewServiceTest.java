package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;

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

import stock.back.service.market.vo.ScaledMarketRebasePreviewResponse;

class ScaledMarketRebasePreviewServiceTest {

    private static final LocalDate BASELINE_DATE = LocalDate.of(2027, 2, 9);
    private static final LocalDate ACTIVE_DATE = BASELINE_DATE.plusDays(1);
    private static final LocalDateTime BASELINE_AT = BASELINE_DATE.atTime(18, 5);
    private static final long CLOSE_RUN_ID = 259L;
    private static final long CONTRACT_VERSION = 41L;

    private JdbcTemplate jdbcTemplate;
    private ScaledMarketRebasePreviewService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:scaled_market_rebase_preview_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl()))
                .execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        service = new ScaledMarketRebasePreviewService(
                JdbcClient.create(dataSource)
        );
        seedBusinessState();
        seedBaseline();
        seedContract();
        seedCurrentInstrument("TEST001", 100L, 80L, "100.00", 1001L);
        seedCurrentInstrument("TEST002", 200L, 100L, "200.00", 1002L);
    }

    @Test
    void getPreview_pinnedBaseline_exposesExistingAndNewSymbolGaps() {
        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(preview.baselineCloseRunId()).isEqualTo(CLOSE_RUN_ID);
        assertThat(preview.baselineBusinessDate()).isEqualTo(BASELINE_DATE);
        assertThat(preview.aggregateGap().baselineSymbolCount()).isEqualTo(1);
        assertThat(preview.aggregateGap().currentInstrumentCount()).isEqualTo(2);
        assertThat(preview.aggregateGap().targetSymbolCount()).isEqualTo(2);
        assertThat(preview.aggregateGap().baselineIssuedShares()).isEqualTo(100L);
        assertThat(preview.aggregateGap().targetIssuedShares()).isEqualTo(500L);
        assertThat(preview.aggregateGap().issuedShareGapFromBaseline()).isEqualTo(400L);
        assertThat(preview.aggregateGap().issuedShareGapFromCurrent()).isEqualTo(200L);
        assertThat(preview.aggregateGap().currentIssuedShareMultiplier())
                .isEqualByComparingTo("1.66666667");
        assertThat(preview.aggregateGap().targetMarketCapitalization())
                .isEqualByComparingTo("130000.00");
        assertThat(preview.aggregateGap().marketCapitalizationGapFromCurrent())
                .isEqualByComparingTo("80000.00");
        assertThat(preview.symbols()).extracting(
                gap -> gap.symbol() + ":" + gap.requiresNewListing()
        ).containsExactly("TEST001:false", "TEST002:true");
        assertThat(preview.symbols().getFirst().issuedShareGapFromCurrent())
                .isEqualTo(200L);
        assertThat(preview.symbols().getFirst().currentIssuedShareMultiplier())
                .isEqualByComparingTo("3.00000000");
        assertThat(preview.symbols().get(1).issuedShareGapFromCurrent())
                .isZero();
    }

    @Test
    void getPreview_closedReconciledLedgers_marksShareRebaseReady() {
        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(preview.preconditions().draftContract()).isTrue();
        assertThat(preview.preconditions().baselinePinned()).isTrue();
        assertThat(preview.preconditions().baselineRunCompleted()).isTrue();
        assertThat(preview.preconditions().baselineDateMatched()).isTrue();
        assertThat(preview.preconditions().targetAggregateReconciled()).isTrue();
        assertThat(preview.preconditions().allTargetInstrumentsPresent()).isTrue();
        assertThat(
                preview.preconditions()
                        .preRebaseSourceContractComplete()
        ).isTrue();
        assertThat(
                preview.preconditions()
                        .currentStructureMatchesExpectedSource()
        ).isTrue();
        assertThat(preview.preconditions().currentHoldingsReconciled()).isTrue();
        assertThat(preview.preconditions().underwriterFloatCleared()).isTrue();
        assertThat(preview.preconditions().allTargetMarketsClosed()).isTrue();
        assertThat(preview.preconditions().shareRebaseReady()).isTrue();
    }

    @Test
    void getPreview_paidCashDividend_doesNotBlockShareRebase() {
        jdbcTemplate.update(
                """
                insert into stock_corporate_action(
                    symbol, action_type, dividend_amount, status,
                    base_price, theoretical_ex_rights_price,
                    ex_rights_date, payment_date, paid_at,
                    description, created_at
                ) values (
                    'TEST001', 'CASH_DIVIDEND', 1.00, 'PAID',
                    100.00, 99.00, ?, ?, ?,
                    'terminal paid cash dividend', ?
                )
                """,
                BASELINE_DATE.minusDays(2),
                BASELINE_DATE.minusDays(1),
                BASELINE_AT,
                BASELINE_AT.minusDays(2)
        );

        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(preview.preconditions().pendingCorporateActionCount())
                .isZero();
        assertThat(preview.preconditions().shareRebaseReady()).isTrue();
    }

    @Test
    void getPreview_paidBonusIssueAwaitingListing_blocksShareRebase() {
        jdbcTemplate.update(
                """
                insert into stock_corporate_action(
                    symbol, action_type, share_quantity, status,
                    base_price, theoretical_ex_rights_price,
                    ex_rights_date, listing_date,
                    description, created_at
                ) values (
                    'TEST001', 'BONUS_ISSUE', 10, 'PAID',
                    100.00, 90.00, ?, ?,
                    'paid bonus issue awaiting listing', ?
                )
                """,
                BASELINE_DATE.minusDays(1),
                ACTIVE_DATE.plusDays(1),
                BASELINE_AT
        );

        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(preview.preconditions().pendingCorporateActionCount())
                .isEqualTo(1L);
        assertThat(preview.preconditions().shareRebaseReady()).isFalse();
    }

    @Test
    void getPreview_newSymbolStagingMismatch_blocksShareRebase() {
        jdbcTemplate.update(
                """
                update stock_order_book_instrument
                   set issued_shares = issued_shares + 1
                 where symbol = 'TEST002'
                """
        );

        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(
                preview.preconditions()
                        .currentStructureMatchesExpectedSource()
        ).isFalse();
        assertThat(preview.preconditions().shareRebaseReady()).isFalse();
    }

    @Test
    void getPreview_rebasedNewSymbol_distinguishesTargetFromPinnedStaging() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_symbol_target
                   set target_issued_shares = 250,
                       target_tradable_shares = 120,
                       target_reference_price = 250.00,
                       target_market_capitalization = 62500.00
                 where contract_version = ?
                   and symbol = 'TEST002'
                """,
                CONTRACT_VERSION
        );
        jdbcTemplate.update(
                """
                update stock_order_book_instrument
                   set issued_shares = 250,
                       tradable_shares = 120,
                       initial_price = 250.00
                 where symbol = 'TEST002'
                """
        );
        jdbcTemplate.update(
                """
                update stock_price
                   set current_price = 260.00
                 where symbol = 'TEST002'
                """
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = 250
                 where symbol = 'TEST002'
                """
        );

        var target = service.getPreview(CONTRACT_VERSION).symbols().stream()
                .filter(gap -> "TEST002".equals(gap.symbol()))
                .findFirst()
                .orElseThrow();

        assertThat(target).extracting(
                ScaledMarketRebasePreviewResponse.SymbolGap
                        ::currentMatchesExpectedSourceStructure,
                ScaledMarketRebasePreviewResponse.SymbolGap
                        ::currentMatchesTargetStructure,
                ScaledMarketRebasePreviewResponse.SymbolGap
                        ::currentHoldingReconciled
        ).containsExactly(false, true, true);
    }

    @Test
    void getPreview_newSymbolWithoutPinnedStaging_blocksShareRebase() {
        jdbcTemplate.update(
                """
                update stock_scaled_market_symbol_target
                   set pre_rebase_issued_shares = null,
                       pre_rebase_tradable_shares = null,
                       pre_rebase_reference_price = null
                 where contract_version = ?
                   and symbol = 'TEST002'
                """,
                CONTRACT_VERSION
        );

        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(
                preview.preconditions()
                        .preRebaseSourceContractComplete()
        ).isFalse();
        assertThat(preview.preconditions().shareRebaseReady()).isFalse();
    }

    @Test
    void getPreview_underwriterResidual_blocksShareRebase() {
        jdbcTemplate.update(
                """
                insert into stock_market_participant(
                    id, participant_code, display_name, participant_type,
                    status, self_trade_group_id, created_at, updated_at
                ) values (
                    9001, 'TEST-UW', 'test underwriter', 'ISSUE_UNDERWRITER',
                    'ACTIVE', 'TEST-UW', ?, ?
                )
                """,
                BASELINE_AT,
                BASELINE_AT
        );
        jdbcTemplate.update(
                """
                insert into stock_market_participant_account(
                    participant_id, account_id, account_role, desk_code,
                    effective_from, status, created_at, updated_at
                ) values (
                    9001, 1001, 'ISSUE_UNDERWRITER', 'TEST001',
                    ?, 'ACTIVE', ?, ?
                )
                """,
                BASELINE_DATE,
                BASELINE_AT,
                BASELINE_AT
        );

        var preview = service.getPreview(CONTRACT_VERSION);

        assertThat(preview.preconditions().underwriterResidualQuantity())
                .isEqualTo(100L);
        assertThat(preview.preconditions().underwriterFloatCleared()).isFalse();
        assertThat(preview.preconditions().shareRebaseReady()).isFalse();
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
                BASELINE_AT,
                BASELINE_AT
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
                BASELINE_AT.minusMinutes(5),
                BASELINE_AT.minusMinutes(5),
                BASELINE_AT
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
                    execution_quantity, buy_quantity, holder_count, holding_quantity, created_at
                ) values (
                    ?, 'TEST001', ?, ?, 'TEST001', 'KOSPI', true,
                    true, 'CLOSED',
                    100, 80,
                    100.00, 1.00, 30.00,
                    100.00, 100.00, 1000.00,
                    10, 10, 1, 100, ?
                )
                """,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                BASELINE_AT,
                BASELINE_AT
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
                    500, 130000.00, 50, 5000.00, 7000.00, null,
                    'DRAFT', 'test rebase preview', 'TEST', ?
                )
                """,
                CONTRACT_VERSION,
                CLOSE_RUN_ID,
                BASELINE_DATE,
                BASELINE_AT
        );
        seedTarget(
                "TEST001",
                "0.60000000",
                "0.69230769",
                300L,
                240L,
                "300.00",
                "90000.00",
                30L
        );
        seedTarget(
                "TEST002",
                "0.40000000",
                "0.30769231",
                200L,
                100L,
                "200.00",
                "40000.00",
                20L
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
            long dailyVolume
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
                dailyVolume,
                "TEST002".equals(symbol) ? 200L : null,
                "TEST002".equals(symbol) ? 100L : null,
                "TEST002".equals(symbol)
                        ? new BigDecimal("200.00")
                        : null,
                BASELINE_DATE,
                BASELINE_AT,
                BASELINE_AT
        );
    }

    private void seedCurrentInstrument(
            String symbol,
            long issuedShares,
            long tradableShares,
            String price,
            long accountId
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
                BASELINE_AT,
                BASELINE_AT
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
                BASELINE_AT
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_market_config(
                    symbol, enabled, market_status, updated_at
                ) values (?, false, 'CLOSED', ?)
                """,
                symbol,
                BASELINE_AT
        );
        jdbcTemplate.update(
                """
                insert into stock_account(
                    id, user_key, account_code, status, participant_category,
                    cash_balance, created_at, updated_at
                ) values (
                    ?, ?, ?, 'ACTIVE', 'MANUAL_PARTICIPANT',
                    1000.00, ?, ?
                )
                """,
                accountId,
                "test-user-" + accountId,
                "TEST-" + accountId,
                BASELINE_AT,
                BASELINE_AT
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (?, ?, ?, 0, ?, ?)
                """,
                accountId,
                symbol,
                issuedShares,
                new BigDecimal(price),
                BASELINE_AT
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

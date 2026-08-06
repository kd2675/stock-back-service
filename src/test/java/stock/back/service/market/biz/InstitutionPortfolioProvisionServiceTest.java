package stock.back.service.market.biz;

import com.fasterxml.jackson.databind.ObjectMapper;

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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.InstitutionPortfolioCashAdjustmentRequest;
import stock.back.service.market.vo.InstitutionPortfolioCreateRequest;
import stock.back.service.market.vo.InstitutionPortfolioPolicyUpdateRequest;
import stock.back.service.market.vo.InstitutionPortfolioResponse;
import stock.back.service.market.vo.InstitutionSuspensionRequest;
import stock.back.service.market.vo.InstitutionSymbolMandateResponse;
import stock.back.service.market.vo.InstitutionSymbolPolicyUpdateRequest;
import web.common.core.simulation.SimulationClockSnapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InstitutionPortfolioProvisionServiceTest {

    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 1, 27);
    private static final LocalDateTime NOW = BUSINESS_DATE.atTime(5, 0);

    private JdbcTemplate jdbcTemplate;
    private TransactionTemplate transactionTemplate;
    private InstitutionPortfolioProvisionService provisionService;
    private InstitutionPortfolioCashAdjustmentService cashAdjustmentService;
    private InstitutionPortfolioPolicyControlService policyControlService;
    private InstitutionPortfolioRecommendationService recommendationService;
    private InstitutionEmergencyStopService emergencyStopService;
    private InstitutionPortfolioQueryService queryService;
    private MarketLedgerFreezeGuard freezeGuard;
    private SimulationClockService simulationClockService;
    private DataSourceTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:institution_preset_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        transactionTemplate = new TransactionTemplate(transactionManager);

        simulationClockService = mock(SimulationClockService.class);
        when(simulationClockService.currentMarketDateTime()).thenReturn(NOW);
        when(simulationClockService.currentSnapshot()).thenReturn(clockSnapshot(true));
        SimulationMarketSessionService marketSessionService =
                new SimulationMarketSessionService(simulationClockService, "06:00", "18:00");
        freezeGuard = mock(MarketLedgerFreezeGuard.class);
        when(freezeGuard.acquireJdbcPreOpenMutationPermit("institution portfolio creation"))
                .thenReturn(BUSINESS_DATE);
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "institution portfolio policy scheduling"
        )).thenReturn(BUSINESS_DATE);
        when(freezeGuard.acquireJdbcMutationPermit(
                "institution portfolio emergency suspension"
        )).thenReturn(BUSINESS_DATE);
        when(freezeGuard.acquireJdbcMutationPermit(
                "institution portfolio cash adjustment"
        )).thenReturn(BUSINESS_DATE);
        MarketReferenceVolumeResolver referenceVolumeResolver =
                new MarketReferenceVolumeResolver(JdbcClient.create(dataSource));

        provisionService = new InstitutionPortfolioProvisionService(
                jdbcTemplate,
                new ObjectMapper(),
                simulationClockService,
                marketSessionService,
                freezeGuard,
                referenceVolumeResolver
        );
        policyControlService = new InstitutionPortfolioPolicyControlService(
                jdbcTemplate,
                new ObjectMapper(),
                simulationClockService,
                marketSessionService,
                freezeGuard
        );
        cashAdjustmentService = new InstitutionPortfolioCashAdjustmentService(
                jdbcTemplate,
                simulationClockService,
                freezeGuard
        );
        emergencyStopService = new InstitutionEmergencyStopService(
                jdbcTemplate,
                new ObjectMapper(),
                simulationClockService,
                freezeGuard,
                new MarketRoleOrderCleanupService(jdbcTemplate),
                transactionManager
        );
        queryService = new InstitutionPortfolioQueryService(
                JdbcClient.create(dataSource),
                new ObjectMapper(),
                simulationClockService
        );
        recommendationService = new InstitutionPortfolioRecommendationService(
                JdbcClient.create(dataSource),
                referenceVolumeResolver
        );
        seedPreOpenSymbols();
    }

    @Test
    void createPortfolio_runningPreOpen_createsOneLivePortfolioForCurrentOpening() {
        createDefaultPortfolio();

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_market_participant "
                        + "where participant_type = 'INSTITUTIONAL_INVESTOR'",
                Integer.class
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_account "
                        + "where participant_category = 'INSTITUTIONAL_INVESTOR'",
                Integer.class
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_market_participant_account "
                        + "where account_role = 'INSTITUTIONAL_INVESTOR'",
                Integer.class
        )).isEqualTo(1);
        assertThat(count("stock_institution_portfolio")).isEqualTo(1);
        assertThat(count("stock_institution_symbol_mandate")).isEqualTo(3);
        assertThat(count("stock_account_cash_flow")).isEqualTo(1);
        assertThat(count("stock_market_policy_version")).isEqualTo(1);
        assertThat(count("stock_order")).isZero();

        assertThat(jdbcTemplate.queryForList(
                "select cash_balance from stock_account "
                        + "where participant_category = 'INSTITUTIONAL_INVESTOR' order by id",
                BigDecimal.class
        )).allSatisfy(value -> assertThat(value).isEqualByComparingTo("6000000.00"));
        assertThat(jdbcTemplate.queryForList(
                "select distinct reference_daily_volume from stock_institution_symbol_mandate",
                Long.class
        )).containsExactly(30_000L);
        assertInstitutionActivationScheduledFor(BUSINESS_DATE);
    }

    @Test
    void createPortfolio_twoIndependentCalls_createOnlyRequestedPortfolios() {
        createDefaultPortfolio();
        createPortfolio("INST_VALUE", "VALUE_CONTRARIAN");

        assertThat(count("stock_institution_portfolio")).isEqualTo(2);
        assertThat(count("stock_account_cash_flow")).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "select sum(cash_balance) from stock_account",
                BigDecimal.class
        )).isEqualByComparingTo("12000000.00");
        verify(freezeGuard, times(2))
                .acquireJdbcPreOpenMutationPermit("institution portfolio creation");
    }

    @Test
    void createPortfolio_dominantSymbol_expandsMaximumToFitMarketWeightAtStockCeiling() {
        seedActivationPendingSymbol();

        long portfolioId = transactionTemplate.execute(status ->
                provisionService.createPortfolio(
                        new InstitutionPortfolioCreateRequest(
                                "INST_DOMINANT",
                                "대형 종목 추종 기관",
                                "BALANCED_LONG_TERM",
                                new BigDecimal("0.010000"),
                                List.of("DEMO001", "DEMO002", "DEMO003", "DEMO004"),
                                "유통 시가총액 비중 상한 검증"
                        ),
                        "stock-admin"
                )
        );

        assertThat(portfolioId).isPositive();
        assertThat(jdbcTemplate.queryForMap(
                """
                select base_symbol_weight, max_portfolio_allocation_rate
                  from stock_institution_symbol_mandate
                 where portfolio_id = ?
                   and symbol = 'DEMO004'
                """,
                portfolioId
        )).containsEntry(
                "max_portfolio_allocation_rate",
                new BigDecimal("0.673077")
        );
    }

    @Test
    void createPortfolio_selectedSymbol_sizesAumFromSelectedMarketCapitalization() {
        transactionTemplate.executeWithoutResult(status ->
                provisionService.createPortfolio(
                        new InstitutionPortfolioCreateRequest(
                                "INST_ONE",
                                "단일 종목 기관",
                                "BALANCED_LONG_TERM",
                                new BigDecimal("0.010000"),
                                List.of("DEMO001"),
                                "single symbol mandate"
                        ),
                        "stock-admin"
                )
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select account.cash_balance
                  from stock_institution_portfolio portfolio
                  join stock_account account on account.id = portfolio.account_id
                 where portfolio.portfolio_code = 'INST_ONE'
                """,
                BigDecimal.class
        )).isEqualByComparingTo("1000000.00");
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_institution_symbol_mandate mandate
                  join stock_institution_portfolio portfolio
                    on portfolio.id = mandate.portfolio_id
                 where portfolio.portfolio_code = 'INST_ONE'
                """,
                Integer.class
        )).isEqualTo(1);
    }

    @Test
    void getPortfolio_executionProgram_reportsProgressAveragePriceAndSlippage() {
        long portfolioId = createDefaultPortfolio();
        InstitutionPortfolioResponse created = queryService.getPortfolio(portfolioId);
        String symbol = created.mandates().getFirst().symbol();
        jdbcTemplate.update(
                """
                insert into stock_institution_execution_program(
                    portfolio_id, symbol, policy_version, program_generation,
                    side, status, arrival_price,
                    target_quantity, remaining_quantity, committed_quantity,
                    target_amount, residual_target_amount,
                    cumulative_filled_quantity, cumulative_filled_amount,
                    started_trade_date, target_completion_date,
                    urgency_rate, effective_participation_rate,
                    intraday_market_volume, pov_headroom_quantity,
                    scheduled_daily_quantity, schedule_headroom_quantity,
                    schedule_trade_date,
                    last_decision_run_id, last_order_id, last_order_status,
                    completed_at, version, created_at, updated_at
                ) values (
                    ?, ?, 1, 3, 'BUY', 'ACTIVE', 100.00,
                    100, 75, 0, 10000.00, 0.00,
                    25, 2525.00, ?, ?,
                    0.400000, 0.080000, 1000, 55, 10, 4, ?,
                    null, null, 'COMPLETED', null, 1, ?, ?
                )
                """,
                portfolioId,
                symbol,
                BUSINESS_DATE.minusDays(2),
                BUSINESS_DATE.plusDays(17),
                BUSINESS_DATE,
                NOW,
                NOW
        );

        InstitutionSymbolMandateResponse mandate = queryService.getPortfolio(portfolioId)
                .mandates()
                .getFirst();

        assertThat(mandate.executionProgramArrivalPrice()).isEqualByComparingTo("100.00");
        assertThat(mandate.executionProgramAverageFilledPrice())
                .isEqualByComparingTo("101.00");
        assertThat(mandate.executionProgramCompletionRate())
                .isEqualByComparingTo("0.25");
        assertThat(mandate.executionProgramSlippageRate())
                .isEqualByComparingTo("0.01");
        assertThat(mandate.executionProgramGeneration()).isEqualTo(3L);
        assertThat(mandate.scheduledDailyQuantity()).isEqualTo(10L);
        assertThat(mandate.scheduleHeadroomQuantity()).isEqualTo(4L);
        assertThat(mandate.programScheduleTradeDate()).isEqualTo(BUSINESS_DATE);
    }

    @Test
    void createPortfolio_omittedAum_usesStyleRecommendationForSelectedSymbols() {
        transactionTemplate.executeWithoutResult(status ->
                provisionService.createPortfolio(
                        new InstitutionPortfolioCreateRequest(
                                "INST_ACTIVE",
                                "단기 적극 기관",
                                "ACTIVE_SHORT_TERM",
                                null,
                                List.of("DEMO003"),
                                "style default"
                        ),
                        "stock-admin"
                )
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select account.cash_balance
                  from stock_institution_portfolio portfolio
                  join stock_account account on account.id = portfolio.account_id
                 where portfolio.portfolio_code = 'INST_ACTIVE'
                """,
                BigDecimal.class
        )).isEqualByComparingTo("3000000.00");
    }

    @Test
    void adjustCash_deposit_recalculatesCurrentAumAndWritesExternalCashLedger() {
        long portfolioId = createDefaultPortfolio();

        transactionTemplate.executeWithoutResult(status ->
                cashAdjustmentService.adjustCash(
                        portfolioId,
                        new InstitutionPortfolioCashAdjustmentRequest(
                                "DEPOSIT",
                                new BigDecimal("1250000.00")
                        ),
                        "stock-admin"
                )
        );

        InstitutionPortfolioResponse portfolio = queryService.getPortfolio(portfolioId);
        assertThat(portfolio.cashBalance()).isEqualByComparingTo("7250000.00");
        assertThat(portfolio.totalAsset()).isEqualByComparingTo("7250000.00");
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_account_cash_flow cash_flow
                  join stock_institution_portfolio portfolio
                    on portfolio.account_id = cash_flow.account_id
                 where portfolio.id = ?
                   and cash_flow.flow_type = 'DEPOSIT'
                   and cash_flow.reason = 'ADMIN_DEPOSIT'
                   and cash_flow.amount = 1250000.00
                   and cash_flow.created_by = 'stock-admin'
                """,
                Integer.class,
                portfolioId
        )).isEqualTo(1);
    }

    @Test
    void adjustCash_withdraw_usesOnlyAvailableCashAndPreservesReservedOrders() {
        long portfolioId = createDefaultPortfolio();
        long accountId = accountId(portfolioId);
        seedOpenBuyOrder(accountId, "DEMO001", new BigDecimal("500000.00"));
        jdbcTemplate.update(
                "update stock_account set cash_balance = cash_balance - 500000.00 where id = ?",
                accountId
        );

        transactionTemplate.executeWithoutResult(status ->
                cashAdjustmentService.adjustCash(
                        portfolioId,
                        new InstitutionPortfolioCashAdjustmentRequest(
                                "WITHDRAW",
                                new BigDecimal("5500000.00")
                        ),
                        "stock-admin"
                )
        );

        InstitutionPortfolioResponse portfolio = queryService.getPortfolio(portfolioId);
        assertThat(portfolio.cashBalance()).isZero();
        assertThat(portfolio.openBuyReservedCash()).isEqualByComparingTo("500000.00");
        assertThat(portfolio.institutionalOpenOrderCount()).isEqualTo(1L);
    }

    @Test
    void adjustCash_withdrawAboveAvailableCash_rollsBackWithoutLedgerEntry() {
        long portfolioId = createDefaultPortfolio();

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status ->
                cashAdjustmentService.adjustCash(
                        portfolioId,
                        new InstitutionPortfolioCashAdjustmentRequest(
                                "WITHDRAW",
                                new BigDecimal("6000000.01")
                        ),
                        "stock-admin"
                )
        )).isInstanceOf(StockException.class);

        assertThat(queryService.getPortfolio(portfolioId).cashBalance())
                .isEqualByComparingTo("6000000.00");
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_account_cash_flow
                 where reason = 'ADMIN_WITHDRAW'
                """,
                Integer.class
        )).isZero();
    }

    @Test
    void schedulePolicy_existingCreationSchedule_rebasesToNextVersionWithFullPolicy() {
        long portfolioId = createDefaultPortfolio();

        transactionTemplate.executeWithoutResult(status ->
                policyControlService.schedulePolicy(
                        portfolioId,
                        momentumPolicyRequest("첫 정책 조정"),
                        "stock-admin"
                )
        );

        assertThat(jdbcTemplate.query(
                """
                select version_no, status, change_reason
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                 order by version_no
                """,
                (rs, rowNum) -> List.of(
                        rs.getLong("version_no"),
                        rs.getString("status"),
                        rs.getString("change_reason")
                )
        )).containsExactly(
                List.of(1L, "RETIRED", "independent institution baseline"),
                List.of(2L, "SCHEDULED", "첫 정책 조정")
        );
        InstitutionPortfolioResponse portfolio = queryService.getPortfolio(portfolioId);
        assertThat(portfolio.scheduledPolicy()).isNotNull();
        assertThat(portfolio.scheduledPolicy().policyVersion()).isEqualTo(2L);
        assertThat(portfolio.scheduledPolicy().investmentStyle()).isEqualTo("MOMENTUM");
        assertThat(portfolio.scheduledPolicy().mandates())
                .extracting(mandate -> mandate.symbol())
                .containsExactly("DEMO001", "DEMO003");
        assertThat(jdbcTemplate.queryForObject(
                "select policy_version from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        )).isEqualTo(1L);
    }

    @Test
    void schedulePolicy_secondEdit_replacesSameNextVersion() {
        long portfolioId = createDefaultPortfolio();
        transactionTemplate.executeWithoutResult(status ->
                policyControlService.schedulePolicy(
                        portfolioId,
                        momentumPolicyRequest("첫 정책 조정"),
                        "stock-admin"
                )
        );

        transactionTemplate.executeWithoutResult(status ->
                policyControlService.schedulePolicy(
                        portfolioId,
                        momentumPolicyRequest("예약 정책 다시 계산"),
                        "stock-risk-admin"
                )
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                   and status = 'SCHEDULED'
                """,
                Integer.class
        )).isOne();
        assertThat(queryService.getPortfolio(portfolioId).scheduledPolicy().changeReason())
                .isEqualTo("예약 정책 다시 계산");
    }

    @Test
    void schedulePolicy_activationPendingSymbol_allowsNextOpenMandateReservation() {
        long portfolioId = createDefaultPortfolio();
        seedActivationPendingSymbol();
        InstitutionPortfolioPolicyUpdateRequest source =
                momentumPolicyRequest("신규 종목 편입");
        InstitutionPortfolioPolicyUpdateRequest request =
                withMandates(
                        source,
                        List.of(
                                withBaseWeight(source.mandates().get(0), "0.250000"),
                                withSymbol(
                                        withBaseWeight(
                                                source.mandates().get(1),
                                                "0.750000"
                                        ),
                                        "DEMO004"
                                )
                        )
                );

        transactionTemplate.executeWithoutResult(status ->
                policyControlService.schedulePolicy(
                        portfolioId,
                        request,
                        "stock-admin"
                )
        );

        assertThat(queryService.getPortfolio(portfolioId).scheduledPolicy().mandates())
                .extracting(mandate -> mandate.symbol())
                .containsExactly("DEMO001", "DEMO004");
    }

    @Test
    void schedulePolicy_invalidBaseWeightSum_rejectsWithoutReplacingCreationPolicy() {
        long portfolioId = createDefaultPortfolio();
        InstitutionPortfolioPolicyUpdateRequest invalid = momentumPolicyRequest(
                "잘못된 비중"
        );
        invalid = new InstitutionPortfolioPolicyUpdateRequest(
                invalid.displayName(),
                invalid.investmentStyle(),
                invalid.baseStockAllocationRate(),
                invalid.minStockAllocationRate(),
                invalid.maxStockAllocationRate(),
                invalid.primaryRegimeWeight(),
                invalid.assetPreferenceSensitivity(),
                invalid.volatilitySensitivity(),
                invalid.entryThresholdRate(),
                invalid.exitThresholdRate(),
                invalid.dailyTurnoverLimitRate(),
                invalid.maxDecisionTurnoverRate(),
                invalid.decisionIntervalMinutes(),
                List.of(
                        withBaseWeight(invalid.mandates().get(0), "0.700000"),
                        withBaseWeight(invalid.mandates().get(1), "0.700000")
                ),
                invalid.changeReason()
        );
        InstitutionPortfolioPolicyUpdateRequest request = invalid;

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status ->
                policyControlService.schedulePolicy(
                        portfolioId,
                        request,
                        "stock-admin"
                )
        ))
                .isInstanceOf(StockException.class)
                .hasMessageContaining("base weights must sum");

        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                   and status = 'SCHEDULED'
                   and version_no = 1
                """,
                Integer.class
        )).isOne();
    }

    @Test
    void getRecommendation_threeSymbols_reportsStyleSpecificAumAndSelectableSymbols() {
        var recommendation = recommendationService.getRecommendation();

        assertThat(List.of(
                recommendation.activeSymbolCount(),
                recommendation.policyEligibleSymbolCount(),
                recommendation.recommendedPortfolioCount(),
                recommendation.recommendedRemainingCount(),
                recommendation.recommendedAumAmountPerPortfolio()
        )).containsExactly(3, 3, 3, 3L, new BigDecimal("30000000.00"));
        assertThat(recommendation.styles())
                .extracting(style -> List.of(
                        style.investmentStyle(),
                        style.recommended(),
                        style.recommendedAumRateOfMarketCap(),
                        style.recommendedAumAmountPerPortfolio()
                ))
                .containsExactly(
                        List.of(
                                "BALANCED_LONG_TERM",
                                true,
                                new BigDecimal("0.050000"),
                                new BigDecimal("30000000.00")
                        ),
                        List.of(
                                "VALUE_CONTRARIAN",
                                false,
                                new BigDecimal("0.030000"),
                                new BigDecimal("18000000.00")
                        ),
                        List.of(
                                "MOMENTUM",
                                false,
                                new BigDecimal("0.020000"),
                                new BigDecimal("12000000.00")
                        ),
                        List.of(
                                "ACTIVE_SHORT_TERM",
                                false,
                                new BigDecimal("0.010000"),
                                new BigDecimal("6000000.00")
                        )
                );
        assertThat(recommendation.symbols())
                .extracting(symbol -> List.of(
                        symbol.symbol(),
                        symbol.name(),
                        symbol.recommendedReferenceDailyVolume()
                ))
                .containsExactly(
                        List.of("DEMO001", "테스트 종목 1", 30_000L),
                        List.of("DEMO002", "테스트 종목 2", 30_000L),
                        List.of("DEMO003", "테스트 종목 3", 30_000L)
                );
    }

    @Test
    void getRecommendation_activeProgram_reportsCurrentAndProjectedInstitutionalOwnership() {
        long portfolioId = createDefaultPortfolio();
        long accountId = jdbcTemplate.queryForObject(
                "select account_id from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity,
                    average_price, updated_at
                ) values (?, 'DEMO001', 100000, 0, 100.00, ?)
                """,
                accountId,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_institution_execution_program(
                    portfolio_id, symbol, policy_version, program_generation,
                    side, status, arrival_price, target_quantity,
                    remaining_quantity, committed_quantity, target_amount,
                    residual_target_amount, cumulative_filled_quantity,
                    cumulative_filled_amount, started_trade_date,
                    target_completion_date, urgency_rate,
                    effective_participation_rate, intraday_market_volume,
                    pov_headroom_quantity, scheduled_daily_quantity,
                    schedule_headroom_quantity, schedule_trade_date,
                    consecutive_passive_expiry_count, version,
                    created_at, updated_at
                ) values (
                    ?, 'DEMO001', 1, 1,
                    'SELL', 'ACTIVE', 100.00, 20000,
                    20000, 0, 2000000.00,
                    0.00, 0, 0.00, ?,
                    ?, 0.100000,
                    0.010000, 0,
                    0, 20000,
                    20000, ?,
                    0, 0,
                    ?, ?
                )
                """,
                portfolioId,
                BUSINESS_DATE,
                BUSINESS_DATE.plusDays(5),
                BUSINESS_DATE,
                NOW,
                NOW
        );

        var recommendation = recommendationService.getRecommendation();
        var demo001 = recommendation.symbols().stream()
                .filter(symbol -> "DEMO001".equals(symbol.symbol()))
                .findFirst()
                .orElseThrow();

        assertThat(List.of(
                recommendation.totalTradableShares(),
                recommendation.currentInstitutionalHoldingQuantity(),
                recommendation.projectedInstitutionalHoldingQuantity(),
                demo001.currentInstitutionalHoldingQuantity(),
                demo001.projectedInstitutionalHoldingQuantity()
        )).containsExactly(
                3_000_000L,
                100_000L,
                80_000L,
                100_000L,
                80_000L
        );
        assertThat(List.of(
                recommendation.currentInstitutionalOwnershipRate(),
                recommendation.projectedInstitutionalOwnershipRate(),
                demo001.currentInstitutionalOwnershipRate(),
                demo001.projectedInstitutionalOwnershipRate()
        )).containsExactly(
                new BigDecimal("0.03333333"),
                new BigDecimal("0.02666667"),
                new BigDecimal("0.10000000"),
                new BigDecimal("0.08000000")
        );
    }

    @Test
    void getRecommendation_activationPendingSymbol_includesCandidateAndReweightsToOne() {
        seedActivationPendingSymbol();

        var recommendation = recommendationService.getRecommendation();

        assertThat(recommendation.activeSymbolCount()).isEqualTo(3);
        assertThat(recommendation.policyEligibleSymbolCount()).isEqualTo(4);
        assertThat(recommendation.symbols())
                .extracting(symbol -> List.of(
                        symbol.symbol(),
                        symbol.marketActivationStatus()
                ))
                .containsExactly(
                        List.of("DEMO001", "ACTIVE"),
                        List.of("DEMO002", "ACTIVE"),
                        List.of("DEMO003", "ACTIVE"),
                        List.of("DEMO004", "PENDING_MARKET_ACTIVATION")
                );
        assertThat(recommendation.symbols().stream()
                .map(symbol -> symbol.marketWeight())
                .reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(BigDecimal.ONE);
    }

    @Test
    void getRecommendation_suspendedPortfolio_doesNotReduceActiveRecommendation() {
        createDefaultPortfolio();
        jdbcTemplate.update(
                "update stock_institution_portfolio set status = 'SUSPENDED'"
        );

        var recommendation = recommendationService.getRecommendation();

        assertThat(List.of(
                recommendation.currentPortfolioCount(),
                recommendation.recommendedRemainingCount()
        )).containsExactly(0L, 3L);
    }

    @Test
    void createPortfolio_runningRegularSession_schedulesNextOpeningAcrossAllEffectiveDates() {
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(BUSINESS_DATE.atTime(10, 0), true));

        createDefaultPortfolio();

        assertInstitutionActivationScheduledFor(BUSINESS_DATE.plusDays(1));
    }

    @Test
    void createPortfolio_atOpeningBoundary_schedulesFollowingOpening() {
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(BUSINESS_DATE.atTime(6, 0), true));

        createDefaultPortfolio();

        assertInstitutionActivationScheduledFor(BUSINESS_DATE.plusDays(1));
    }

    @Test
    void createPortfolio_runningAfterClose_schedulesNextOpeningAcrossAllEffectiveDates() {
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(BUSINESS_DATE.atTime(21, 0), true));

        createDefaultPortfolio();

        assertInstitutionActivationScheduledFor(BUSINESS_DATE.plusDays(1));
    }

    @Test
    void createPortfolio_businessDateLagBeyondOneDay_rejectsBeforeOpeningCapitalMutation() {
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(BUSINESS_DATE.plusDays(2).atTime(10, 0), true));

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status ->
                provisionService.createPortfolio(defaultCreateRequest(), "stock-admin")
        )).isInstanceOf(StockException.class)
                .hasMessageContaining("inconsistent with the market business state");

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_account "
                        + "where participant_category = 'INSTITUTIONAL_INVESTOR'",
                Integer.class
        )).isZero();
    }

    @Test
    void createPortfolio_eodFreezeInProgress_rejectsBeforeOpeningCapitalMutation() {
        when(freezeGuard.acquireJdbcPreOpenMutationPermit(
                "institution portfolio creation"
        )).thenThrow(StockException.conflict("ledger freeze is in progress"));

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status ->
                provisionService.createPortfolio(defaultCreateRequest(), "stock-admin")
        )).isInstanceOf(StockException.class)
                .hasMessageContaining("ledger freeze is in progress");

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_account "
                        + "where participant_category = 'INSTITUTIONAL_INVESTOR'",
                Integer.class
        )).isZero();
    }

    @Test
    void getPortfolios_afterProvision_exposesAccountMandatesAndNoLiveOriginOrders() {
        createDefaultPortfolio();

        List<InstitutionPortfolioResponse> portfolios =
                transactionTemplate.execute(status -> queryService.getPortfolios());

        assertThat(portfolios).hasSize(1);
        assertThat(portfolios).allSatisfy(portfolio -> {
            assertThat(portfolio.executionMode()).isEqualTo("LIVE");
            assertThat(portfolio.accountStatus()).isEqualTo("ACTIVE");
            assertThat(portfolio.accountSelfTradeGroupId())
                    .isEqualTo(portfolio.participantSelfTradeGroupId());
            assertThat(portfolio.cashBalance()).isEqualByComparingTo("6000000.00");
            assertThat(portfolio.totalAsset()).isEqualByComparingTo("6000000.00");
            assertThat(portfolio.currentStockAllocationRate()).isEqualByComparingTo("0.000000");
            assertThat(portfolio.institutionalOpenOrderCount()).isZero();
            assertThat(portfolio.completedDecisionTradingDays()).isZero();
            assertThat(portfolio.recentDecisionFailureCount()).isZero();
            assertThat(portfolio.mandates()).hasSize(3);
            assertThat(portfolio.mandates()).allSatisfy(mandate -> {
                assertThat(mandate.referenceDailyVolume()).isEqualTo(30_000L);
                assertThat(mandate.projectedQuantity()).isZero();
                assertThat(mandate.action()).isNull();
            });
        });
    }

    @Test
    void getPortfolios_afterProvision_exposesFundingAccountUserKey() {
        createDefaultPortfolio();

        InstitutionPortfolioResponse portfolio =
                transactionTemplate.execute(status -> queryService.getPortfolios().getFirst());

        assertThat(portfolio.accountUserKey()).isEqualTo("stock-institution-inst-pension");
    }

    @Test
    void getPortfolios_dailyPlans_withoutOpenOrders_areNotCountedAsProjectedHoldings() {
        createDefaultPortfolio();
        jdbcTemplate.update(
                """
                insert into stock_institution_daily_budget(
                    simulation_trade_date, portfolio_id, symbol,
                    reference_daily_volume, gross_quantity_limit, gross_notional_limit,
                    planned_buy_quantity, planned_sell_quantity,
                    planned_buy_amount, planned_sell_amount,
                    submitted_buy_amount, submitted_sell_amount,
                    executed_buy_amount, executed_sell_amount,
                    policy_version, version, created_at, updated_at
                )
                select ?, id, 'DEMO001',
                       30000, 1000, 100000.00,
                       100, 20, 10000.00, 2000.00,
                       0, 0, 0, 0, 1, 0, ?, ?
                  from stock_institution_portfolio
                 where portfolio_code = 'INST_PENSION'
                """,
                BUSINESS_DATE,
                NOW,
                NOW
        );

        InstitutionPortfolioResponse pension = transactionTemplate.execute(
                status -> queryService.getPortfolios().stream()
                        .filter(portfolio -> "INST_PENSION".equals(portfolio.portfolioCode()))
                        .findFirst()
                        .orElseThrow()
        );
        InstitutionSymbolMandateResponse demo001 = pension.mandates().stream()
                .filter(mandate -> "DEMO001".equals(mandate.symbol()))
                .findFirst()
                .orElseThrow();

        assertThat(demo001.projectedQuantity()).isZero();
    }

    @Test
    void suspendLive_runningClock_suspendsRejectsIntentAndCancelsOrdersAtomically() {
        createDefaultPortfolio();
        long portfolioId = portfolioId("INST_PENSION");
        LocalDateTime emergencyStopNow = BUSINESS_DATE.atTime(6, 30);
        long decisionRunId = insertPendingLiveIntent(portfolioId, emergencyStopNow);
        Long accountId = jdbcTemplate.queryForObject(
                "select account_id from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        );
        assertThat(accountId).isNotNull();
        insertInstitutionOpenBuyOrder(
                accountId,
                portfolioId,
                decisionRunId,
                emergencyStopNow
        );
        when(simulationClockService.currentMarketDateTime()).thenReturn(emergencyStopNow);
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(emergencyStopNow, true));

        emergencyStopService.suspend(
                portfolioId,
                new InstitutionSuspensionRequest("운영자 즉시 중단 검증"),
                "stock-admin"
        );
        emergencyStopService.suspend(
                portfolioId,
                new InstitutionSuspensionRequest("멱등 재시도"),
                "stock-admin"
        );

        assertThat(jdbcTemplate.queryForMap(
                """
                select execution_mode, status, policy_version, next_decision_at
                  from stock_institution_portfolio
                 where id = ?
                """,
                portfolioId
        )).containsEntry("execution_mode", "LIVE")
                .containsEntry("status", "SUSPENDED")
                .containsEntry("policy_version", 2L)
                .containsEntry("next_decision_at", null);
        assertThat(jdbcTemplate.queryForMap(
                """
                select status, submission_reason
                  from stock_institution_order_intent
                 where decision_run_id = ?
                   and symbol = 'DEMO002'
                """,
                decisionRunId
        )).containsEntry("status", "REJECTED")
                .containsEntry(
                        "submission_reason",
                        "ADMIN_EMERGENCY_SUSPEND:운영자 즉시 중단 검증"
                );
        assertThat(jdbcTemplate.queryForMap(
                """
                select version_no, status, change_reason
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                   and version_no = 2
                """
        )).containsEntry("version_no", 2L)
                .containsEntry("status", "ACTIVE")
                .containsEntry("change_reason", "운영자 즉시 중단 검증");
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                   and version_no = 2
                """,
                Integer.class
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForMap(
                "select status, reserved_cash from stock_order where id = 8801"
        )).containsEntry("status", "CANCELLED")
                .containsEntry("reserved_cash", BigDecimal.ZERO.setScale(2));
        assertThat(jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where id = ?",
                BigDecimal.class,
                accountId
        )).isEqualByComparingTo("6000000.00");
        verify(freezeGuard, times(2)).acquireJdbcMutationPermit(
                "institution portfolio emergency suspension"
        );
    }

    @Test
    void suspendLive_orderCleanupFails_rollsBackPortfolioIntentAndPolicyTogether() {
        createDefaultPortfolio();
        long portfolioId = portfolioId("INST_PENSION");
        LocalDateTime emergencyStopNow = BUSINESS_DATE.atTime(6, 30);
        long decisionRunId = insertPendingLiveIntent(portfolioId, emergencyStopNow);
        Long accountId = jdbcTemplate.queryForObject(
                "select account_id from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        );
        assertThat(accountId).isNotNull();
        MarketRoleOrderCleanupService failingCleanup =
                mock(MarketRoleOrderCleanupService.class);
        doThrow(new IllegalStateException("cleanup failed"))
                .when(failingCleanup)
                .cancelOpenOrderBookOrders(
                        accountId,
                        "INSTITUTIONAL_INVESTOR",
                        null,
                        emergencyStopNow
                );
        InstitutionEmergencyStopService failingEmergencyStopService =
                new InstitutionEmergencyStopService(
                        jdbcTemplate,
                        new ObjectMapper(),
                        simulationClockService,
                        freezeGuard,
                        failingCleanup,
                        transactionManager
                );
        when(simulationClockService.currentMarketDateTime()).thenReturn(emergencyStopNow);
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(emergencyStopNow, true));

        assertThatThrownBy(() -> failingEmergencyStopService.suspend(
                portfolioId,
                new InstitutionSuspensionRequest("rollback verification"),
                "stock-admin"
        )).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cleanup failed");

        assertThat(jdbcTemplate.queryForMap(
                """
                select execution_mode, status, policy_version
                  from stock_institution_portfolio
                 where id = ?
                """,
                portfolioId
        )).containsEntry("execution_mode", "LIVE")
                .containsEntry("status", "ACTIVE")
                .containsEntry("policy_version", 1L);
        assertThat(jdbcTemplate.queryForMap(
                """
                select status, submission_reason
                  from stock_institution_order_intent
                 where decision_run_id = ?
                   and symbol = 'DEMO002'
                """,
                decisionRunId
        )).containsEntry("status", "PENDING")
                .containsEntry("submission_reason", null);
        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_policy_version
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = 'INST_PENSION'
                   and version_no = 2
                """,
                Integer.class
        )).isZero();
    }

    @Test
    void suspendLive_eodFreezeInProgress_leavesPortfolioAndIntentUnchanged() {
        createDefaultPortfolio();
        long portfolioId = portfolioId("INST_PENSION");
        LocalDateTime emergencyStopNow = BUSINESS_DATE.atTime(6, 30);
        long decisionRunId = insertPendingLiveIntent(portfolioId, emergencyStopNow);
        when(simulationClockService.currentSnapshot())
                .thenReturn(clockSnapshot(emergencyStopNow, true));
        when(freezeGuard.acquireJdbcMutationPermit(
                "institution portfolio emergency suspension"
        )).thenThrow(StockException.conflict("ledger freeze is in progress"));

        assertThatThrownBy(() -> emergencyStopService.suspend(
                portfolioId,
                new InstitutionSuspensionRequest("동결 중 중단 요청"),
                "stock-admin"
        ))
                .isInstanceOf(StockException.class)
                .hasMessageContaining("ledger freeze is in progress");

        assertThat(jdbcTemplate.queryForMap(
                """
                select status, policy_version
                  from stock_institution_portfolio
                 where id = ?
                """,
                portfolioId
        )).containsEntry("status", "ACTIVE")
                .containsEntry("policy_version", 1L);
        assertThat(jdbcTemplate.queryForMap(
                """
                select status, submission_reason
                  from stock_institution_order_intent
                 where decision_run_id = ?
                   and symbol = 'DEMO002'
                """,
                decisionRunId
        )).containsEntry("status", "PENDING")
                .containsEntry("submission_reason", null);
    }

    private long createDefaultPortfolio() {
        Long portfolioId = transactionTemplate.execute(status ->
                provisionService.createPortfolio(defaultCreateRequest(), "stock-admin")
        );
        assertThat(portfolioId).isNotNull();
        return portfolioId;
    }

    private void createPortfolio(String portfolioCode, String investmentStyle) {
        transactionTemplate.executeWithoutResult(status ->
                provisionService.createPortfolio(
                        new InstitutionPortfolioCreateRequest(
                                portfolioCode,
                                portfolioCode + " 테스트",
                                investmentStyle,
                                new BigDecimal("0.010000"),
                                List.of("DEMO001", "DEMO002", "DEMO003"),
                                "independent institution test"
                        ),
                        "stock-admin"
                )
        );
    }

    private void assertInstitutionActivationScheduledFor(LocalDate businessDate) {
        LocalDateTime nextMarketOpen = businessDate.atTime(6, 0);
        assertThat(List.of(
                jdbcTemplate.queryForObject(
                        "select next_decision_at from stock_institution_portfolio "
                                + "where portfolio_code = 'INST_PENSION'",
                        LocalDateTime.class
                ),
                jdbcTemplate.queryForObject(
                        """
                        select mapping.effective_from
                          from stock_market_participant_account mapping
                          join stock_institution_portfolio portfolio
                            on portfolio.participant_id = mapping.participant_id
                           and portfolio.account_id = mapping.account_id
                         where portfolio.portfolio_code = 'INST_PENSION'
                        """,
                        LocalDate.class
                ),
                jdbcTemplate.queryForObject(
                        """
                        select cash_flow.effective_business_date
                          from stock_account_cash_flow cash_flow
                          join stock_institution_portfolio portfolio
                            on portfolio.account_id = cash_flow.account_id
                         where portfolio.portfolio_code = 'INST_PENSION'
                           and cash_flow.reason = 'OPENING_GRANT'
                        """,
                        LocalDate.class
                ),
                jdbcTemplate.queryForObject(
                        """
                        select effective_business_date
                          from stock_market_policy_version
                         where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                           and scope_key = 'INST_PENSION'
                           and version_no = 1
                        """,
                        LocalDate.class
                ),
                jdbcTemplate.queryForObject(
                        "select count(*) from stock_order",
                        Integer.class
                )
        )).containsExactly(
                nextMarketOpen,
                businessDate,
                businessDate,
                businessDate,
                0
        );
    }

    private InstitutionPortfolioCreateRequest defaultCreateRequest() {
        return new InstitutionPortfolioCreateRequest(
                "INST_PENSION",
                "축소 연기금 균형형",
                "BALANCED_LONG_TERM",
                new BigDecimal("0.010000"),
                List.of("DEMO001", "DEMO002", "DEMO003"),
                "independent institution baseline"
        );
    }

    private InstitutionPortfolioPolicyUpdateRequest momentumPolicyRequest(
            String changeReason
    ) {
        return new InstitutionPortfolioPolicyUpdateRequest(
                "축소 성장 기관",
                "MOMENTUM",
                new BigDecimal("0.600000"),
                new BigDecimal("0.350000"),
                new BigDecimal("0.850000"),
                new BigDecimal("0.600000"),
                new BigDecimal("0.015000"),
                new BigDecimal("0.025000"),
                new BigDecimal("0.004000"),
                new BigDecimal("0.001500"),
                new BigDecimal("0.015000"),
                new BigDecimal("0.003000"),
                60,
                List.of(
                        new InstitutionSymbolPolicyUpdateRequest(
                                "DEMO001",
                                new BigDecimal("0.250000"),
                                BigDecimal.ZERO,
                                new BigDecimal("0.500000"),
                                new BigDecimal("0.150000"),
                                new BigDecimal("0.250000"),
                                new BigDecimal("-0.030000"),
                                new BigDecimal("0.100000"),
                                30_000L,
                                new BigDecimal("0.020000")
                        ),
                        new InstitutionSymbolPolicyUpdateRequest(
                                "DEMO003",
                                new BigDecimal("0.750000"),
                                BigDecimal.ZERO,
                                new BigDecimal("0.500000"),
                                new BigDecimal("0.150000"),
                                new BigDecimal("0.250000"),
                                new BigDecimal("-0.030000"),
                                new BigDecimal("0.100000"),
                                30_000L,
                                new BigDecimal("0.020000")
                        )
                ),
                changeReason
        );
    }

    private InstitutionSymbolPolicyUpdateRequest withBaseWeight(
            InstitutionSymbolPolicyUpdateRequest source,
            String baseWeight
    ) {
        return new InstitutionSymbolPolicyUpdateRequest(
                source.symbol(),
                new BigDecimal(baseWeight),
                source.minPortfolioAllocationRate(),
                source.maxPortfolioAllocationRate(),
                source.pricePressureSensitivity(),
                source.momentumSensitivity(),
                source.valueSensitivity(),
                source.reportSensitivity(),
                source.referenceDailyVolume(),
                source.dailyParticipationRate()
        );
    }

    private InstitutionSymbolPolicyUpdateRequest withSymbol(
            InstitutionSymbolPolicyUpdateRequest source,
            String symbol
    ) {
        return new InstitutionSymbolPolicyUpdateRequest(
                symbol,
                source.baseSymbolWeight(),
                source.minPortfolioAllocationRate(),
                source.maxPortfolioAllocationRate(),
                source.pricePressureSensitivity(),
                source.momentumSensitivity(),
                source.valueSensitivity(),
                source.reportSensitivity(),
                source.referenceDailyVolume(),
                source.dailyParticipationRate()
        );
    }

    private InstitutionPortfolioPolicyUpdateRequest withMandates(
            InstitutionPortfolioPolicyUpdateRequest source,
            List<InstitutionSymbolPolicyUpdateRequest> mandates
    ) {
        return new InstitutionPortfolioPolicyUpdateRequest(
                source.displayName(),
                source.investmentStyle(),
                source.baseStockAllocationRate(),
                source.minStockAllocationRate(),
                source.maxStockAllocationRate(),
                source.primaryRegimeWeight(),
                source.assetPreferenceSensitivity(),
                source.volatilitySensitivity(),
                source.entryThresholdRate(),
                source.exitThresholdRate(),
                source.dailyTurnoverLimitRate(),
                source.maxDecisionTurnoverRate(),
                source.decisionIntervalMinutes(),
                mandates,
                source.changeReason()
        );
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject(
                "select count(*) from " + table,
                Integer.class
        );
    }

    private long portfolioId(String portfolioCode) {
        Long portfolioId = jdbcTemplate.queryForObject(
                "select id from stock_institution_portfolio where portfolio_code = ?",
                Long.class,
                portfolioCode
        );
        assertThat(portfolioId).isNotNull();
        return portfolioId;
    }

    private long insertPendingLiveIntent(long portfolioId, LocalDateTime decisionSlot) {
        jdbcTemplate.update(
                """
                insert into stock_institution_decision_run(
                    decision_slot, simulation_trade_date, portfolio_id,
                    execution_mode, policy_version, deterministic_seed,
                    status, error_message, created_at, completed_at
                ) values (?, ?, ?, 'LIVE', 1, 99, 'COMPLETED', null, ?, ?)
                """,
                decisionSlot,
                decisionSlot.toLocalDate(),
                portfolioId,
                decisionSlot,
                decisionSlot
        );
        Long decisionRunId = jdbcTemplate.queryForObject(
                """
                select id
                  from stock_institution_decision_run
                 where portfolio_id = ?
                   and decision_slot = ?
                """,
                Long.class,
                portfolioId,
                decisionSlot
        );
        assertThat(decisionRunId).isNotNull();
        jdbcTemplate.update(
                """
                insert into stock_institution_order_intent(
                    decision_run_id, symbol, portfolio_id, participant_id, account_id,
                    side, requested_quantity, planned_amount, reference_daily_volume,
                    execution_aggression_pressure, policy_version, status, attempt_count,
                    submitted_order_id, submitted_price, submitted_quantity,
                    submission_reason, created_at, updated_at, submitted_at
                )
                select ?, 'DEMO002', id, participant_id, account_id,
                       'BUY', 10, 1000.00, 30000,
                       0.000000, 1, 'PENDING', 0,
                       null, null, 0, null, ?, ?, null
                  from stock_institution_portfolio
                 where id = ?
                """,
                decisionRunId,
                decisionSlot,
                decisionSlot,
                portfolioId
        );
        return decisionRunId;
    }

    private void insertInstitutionOpenBuyOrder(
            long accountId,
            long portfolioId,
            long decisionRunId,
            LocalDateTime createdAt
    ) {
        Long participantId = jdbcTemplate.queryForObject(
                "select participant_id from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        );
        assertThat(participantId).isNotNull();
        jdbcTemplate.update(
                "update stock_account set cash_balance = cash_balance - 1000 where id = ?",
                accountId
        );
        jdbcTemplate.update(
                """
                insert into stock_order(
                    id, client_order_id, account_id, origin_type,
                    self_trade_group_id, symbol, market_type, side,
                    order_type, status, limit_price, quantity,
                    filled_quantity, reserved_cash, expires_at,
                    created_at, updated_at
                ) values (
                    8801, 'institution-open-buy', ?, 'INSTITUTIONAL_INVESTOR',
                    'INSTITUTIONAL_INVESTOR:INST_PENSION', 'DEMO001',
                    'ORDER_BOOK', 'BUY', 'LIMIT', 'PENDING',
                    100, 10, 0, 1000, ?, ?, ?
                )
                """,
                accountId,
                createdAt.plusHours(1),
                createdAt,
                createdAt
        );
        jdbcTemplate.update(
                """
                insert into stock_order_strategy_origin(
                    order_id, origin_type, participant_id, portfolio_id,
                    decision_run_id, policy_version, created_at
                ) values (
                    8801, 'INSTITUTIONAL_INVESTOR', ?, ?, ?, 1, ?
                )
                """,
                participantId,
                portfolioId,
                decisionRunId,
                createdAt
        );
    }

    private long accountId(long portfolioId) {
        Long accountId = jdbcTemplate.queryForObject(
                "select account_id from stock_institution_portfolio where id = ?",
                Long.class,
                portfolioId
        );
        assertThat(accountId).isNotNull();
        return accountId;
    }

    private void seedOpenBuyOrder(
            long accountId,
            String symbol,
            BigDecimal reservedCash
    ) {
        jdbcTemplate.update(
                """
                insert into stock_order(
                    id, client_order_id, account_id, origin_type,
                    self_trade_group_id, symbol, market_type, side,
                    order_type, status, limit_price, quantity,
                    filled_quantity, reserved_cash, expires_at,
                    created_at, updated_at
                ) values (
                    9901, 'institution-cash-adjustment-open-buy', ?,
                    'INSTITUTIONAL_INVESTOR',
                    'INSTITUTIONAL_INVESTOR:INST_PENSION', ?,
                    'ORDER_BOOK', 'BUY', 'LIMIT', 'PENDING',
                    100, 5000, 0, ?, ?, ?, ?
                )
                """,
                accountId,
                symbol,
                reservedCash,
                NOW.plusHours(1),
                NOW,
                NOW
        );
    }

    private void seedPreOpenSymbols() {
        for (int index = 1; index <= 3; index++) {
            String symbol = "DEMO00" + index;
            BigDecimal price = BigDecimal.valueOf(index * 100L);
            jdbcTemplate.update(
                    """
                    insert into stock_order_book_instrument(
                        symbol, name, market, initial_price,
                        issued_shares, tradable_shares, tick_size,
                        price_limit_rate, enabled, created_at, updated_at
                    ) values (?, ?, 'ORDER_BOOK', ?, 2000000, 1000000, 1, 30, true, ?, ?)
                    """,
                    symbol,
                    "테스트 종목 " + index,
                    price,
                    NOW,
                    NOW
            );
            jdbcTemplate.update(
                    """
                    insert into stock_order_book_market_config(
                        symbol, enabled, market_status, updated_at
                    ) values (?, true, 'CLOSED', ?)
                    """,
                    symbol,
                    NOW
            );
            jdbcTemplate.update(
                    """
                    insert into stock_price(
                        symbol, current_price, previous_close, price_time, provider
                    ) values (?, ?, ?, ?, 'test')
                    """,
                    symbol,
                    price,
                    price,
                    NOW
            );
        }
    }

    private void seedActivationPendingSymbol() {
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                    symbol, name, market, initial_price,
                    issued_shares, tradable_shares, tick_size,
                    price_limit_rate, enabled, created_at, updated_at
                ) values (
                    'DEMO004', '신규 대기 종목', 'ORDER_BOOK', 3000,
                    10000000, 5000000, 5,
                    30, true, ?, ?
                )
                """,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_order_book_market_config(
                    symbol, enabled, market_status, updated_at
                ) values ('DEMO004', false, 'CLOSED', ?)
                """,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_price(
                    symbol, current_price, previous_close, price_time, provider
                ) values ('DEMO004', 3000, 3000, ?, 'test')
                """,
                NOW
        );
    }

    private SimulationClockSnapshot clockSnapshot(boolean running) {
        return clockSnapshot(NOW, running);
    }

    private SimulationClockSnapshot clockSnapshot(
            LocalDateTime simulationDateTime,
            boolean running
    ) {
        LocalDate simulationDate = simulationDateTime.toLocalDate();
        return new SimulationClockSnapshot(
                simulationDate,
                simulationDateTime,
                simulationDate.atStartOfDay(),
                simulationDateTime,
                simulationDate.atStartOfDay(),
                7_200,
                running,
                false,
                0L,
                null,
                null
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

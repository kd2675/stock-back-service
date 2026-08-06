package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.AutoParticipantV4PolicyScheduleRequest;
import stock.back.service.market.vo.AutoParticipantV4NeutralCutoverRequest;
import stock.back.service.market.vo.AutoParticipantV4RuntimeRequest;
import web.common.core.simulation.SimulationClockSnapshot;
import web.common.core.simulation.SimulationMarketSession;

class AutoParticipantV4OperationsServiceTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2027, 1, 27);
    private static final LocalDateTime NOW = TRADE_DATE.atTime(10, 0);

    private JdbcTemplate jdbcTemplate;
    private SimulationClockService simulationClockService;
    private SimulationMarketSessionService simulationMarketSessionService;
    private MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private AutoParticipantV4OperationsService service;
    private CalibrationBasis calibrationBasis;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:v4_operations_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(
                new FileSystemResource(batchH2Ddl())
        ).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        simulationClockService = org.mockito.Mockito.mock(SimulationClockService.class);
        when(simulationClockService.currentSnapshot()).thenReturn(
                new SimulationClockSnapshot(
                        TRADE_DATE,
                        NOW,
                        TRADE_DATE.atStartOfDay(),
                        NOW,
                        TRADE_DATE.atStartOfDay(),
                        7_200,
                        true,
                        false,
                        0L,
                        null,
                        null
                )
        );
        simulationMarketSessionService = mock(SimulationMarketSessionService.class);
        marketLedgerFreezeGuard = mock(MarketLedgerFreezeGuard.class);
        when(simulationMarketSessionService.currentSession())
                .thenReturn(SimulationMarketSession.PRE_OPEN);
        when(marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(anyString()))
                .thenReturn(TRADE_DATE);
        AutoParticipantV4CalibrationService calibrationService =
                new AutoParticipantV4CalibrationService(
                        JdbcClient.create(jdbcTemplate)
                );
        service = new AutoParticipantV4OperationsService(
                jdbcTemplate,
                simulationClockService,
                simulationMarketSessionService,
                marketLedgerFreezeGuard,
                calibrationService
        );
    }

    @Test
    void getOperations_emptyTradeDateStillExposesActiveV4Policy() {
        var operations = service.getOperations();

        assertThat(operations.simulationTradeDate()).isEqualTo(TRADE_DATE);
        assertThat(operations.policies()).hasSize(1);
        assertThat(operations.policies().getFirst().behaviorModelVersion()).isEqualTo("V4");
        assertThat(operations.policies().getFirst().status()).isEqualTo("ACTIVE");
        assertThat(operations.policies().getFirst().policyJson()).contains("\"model\":\"V4\"");
        assertThat(operations.dailySummary().accountCount()).isZero();
        assertThat(operations.profileOrderContractViolationCount()).isZero();
    }

    @Test
    void getOperations_executionSummaryExposesObservedBuyAndSellQuantities() {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_daily_behavior_state(
                    simulation_trade_date, account_id, user_key, profile_type,
                    policy_version, participant_config_version,
                    activity_state, activity_session, daily_seed,
                    fatigue_updated_at, created_at, updated_at
                ) values (?, 101, 'stock-auto-101', 'NOISE_TRADER',
                          1, 1, 'NORMAL', 'RANDOM', 101, ?, ?, ?)
                """,
                TRADE_DATE,
                NOW,
                NOW,
                NOW
        );
        jdbcTemplate.update(
                """
                insert into stock_execution_account_day_summary(
                    simulation_trade_date, account_id, execution_count,
                    buy_quantity, sell_quantity, gross_amount, updated_at
                ) values (?, 101, 4, 125, 80, 2500000, ?)
                """,
                TRADE_DATE,
                NOW
        );

        var operations = service.getOperations();

        assertThat(java.util.List.of(
                operations.accountStates().getFirst().observedExecutionBuyQuantity(),
                operations.accountStates().getFirst().observedExecutionSellQuantity(),
                operations.dailySummary().observedExecutionBuyQuantity(),
                operations.dailySummary().observedExecutionSellQuantity()
        )).containsExactly(125L, 80L, 125L, 80L);
    }

    @Test
    void updateRuntime_requiresReasonAndMutatesOnlyActiveRuntimeFlag() {
        assertThatThrownBy(() -> service.updateRuntime(
                new AutoParticipantV4RuntimeRequest(false, " "),
                "admin"
        )).hasMessageContaining("reason");

        service.updateRuntime(
                new AutoParticipantV4RuntimeRequest(false, "Emergency stop"),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select runtime_enabled
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'ACTIVE'
                """,
                Boolean.class
        )).isFalse();
    }

    @Test
    void schedulePolicy_futureDatePersistsExplicitSnapshotWithoutReplacingActivePolicy() {
        seedCompletedCalibrationBasis();

        service.schedulePolicy(
                policyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'ACTIVE'
                """,
                Integer.class
        )).isEqualTo(1);
        var scheduled = jdbcTemplate.queryForMap(
                """
                select behavior_model_version, status,
                       effective_trade_date, policy_json, created_by
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'SCHEDULED'
                """
        );
        assertThat(scheduled)
                .containsEntry("behavior_model_version", "V4")
                .containsEntry("status", "SCHEDULED")
                .containsEntry(
                        "effective_trade_date",
                        java.sql.Date.valueOf(TRADE_DATE.plusDays(1))
                )
                .containsEntry("created_by", "admin");
        assertThat((String) scheduled.get("policy_json"))
                .contains("\"model\":\"V4\"")
                .contains("\"attentionScale\":1.0")
                .contains("\"directionalUrgencyScale\":0.75")
                .contains("\"ordinaryChildNotionalRate\":0.0")
                .contains("\"changedCalibrationFields\":[\"directionalUrgencyScale\"]")
                .contains("\"changedCalibrationField\":\"directionalUrgencyScale\"")
                .contains("\"basisCloseRunId\":700")
                .contains("\"changeReason\":\"probabilistic calibration\"")
                .doesNotContain("flowCalibrationStage")
                .doesNotContain("targetOrderCount")
                .doesNotContain("targetTradingValue")
                .doesNotContain("flowScaleTarget");
    }

    @Test
    void schedulePolicy_currentDateRejectsImmediateMeaningChange() {
        assertThatThrownBy(() -> service.schedulePolicy(
                policyRequest(TRADE_DATE),
                "admin"
        )).hasMessageContaining("future simulation trade date");
    }

    @Test
    void scheduleNeutralCutover_currentPreparedDatePromotesOnlyNeutralDraft() {
        seedNeutralDraft();
        seedPreparingFence();

        service.scheduleNeutralCutover(
                new AutoParticipantV4NeutralCutoverRequest(
                        TRADE_DATE,
                        "recover failed PRE_OPEN V4 cutover"
                ),
                "admin"
        );

        assertThat(jdbcTemplate.queryForMap(
                """
                select status, effective_trade_date, runtime_enabled,
                       created_by, runtime_change_reason, policy_json
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                """
        ))
                .containsEntry("status", "SCHEDULED")
                .containsEntry(
                        "effective_trade_date",
                        java.sql.Date.valueOf(TRADE_DATE)
                )
                .containsEntry("runtime_enabled", true)
                .containsEntry("created_by", "admin")
                .containsEntry(
                        "runtime_change_reason",
                        "recover failed PRE_OPEN V4 cutover"
                )
                .satisfies(row -> assertThat((String) row.get("policy_json"))
                        .contains("\"changedCalibrationFields\":[\"INITIAL_NEUTRAL\"]")
                        .contains("\"changedCalibrationField\":\"INITIAL_NEUTRAL\"")
                        .contains("\"directionalUrgencyScale\":0.0"));
    }

    @Test
    void scheduleNeutralCutover_regularSessionRejectsSameDayBootstrap() {
        seedNeutralDraft();
        seedPreparingFence();
        when(simulationMarketSessionService.currentSession())
                .thenReturn(SimulationMarketSession.REGULAR);

        assertThatThrownBy(() -> service.scheduleNeutralCutover(
                new AutoParticipantV4NeutralCutoverRequest(
                        TRADE_DATE,
                        "invalid regular-session cutover"
                ),
                "admin"
        )).hasMessageContaining("only during PRE_OPEN");
    }

    @Test
    void scheduleNeutralCutover_existingActivePolicyRejectsSecondLivePolicy() {
        seedPreparingFence();

        assertThatThrownBy(() -> service.scheduleNeutralCutover(
                new AutoParticipantV4NeutralCutoverRequest(
                        TRADE_DATE,
                        "invalid duplicate cutover"
                ),
                "admin"
        )).hasMessageContaining("zero ACTIVE or SCHEDULED");
    }

    @Test
    void schedulePolicy_missingFieldRejectsImplicitNumericDefault() {
        AutoParticipantV4PolicyScheduleRequest complete =
                policyRequest(TRADE_DATE.plusDays(1));
        AutoParticipantV4PolicyScheduleRequest incomplete =
                new AutoParticipantV4PolicyScheduleRequest(
                        complete.effectiveTradeDate(),
                        complete.changeReason(),
                        complete.basisCloseRunId(),
                        complete.basisBusinessDate(),
                        complete.basisContractVersion(),
                        complete.basisPolicyVersion(),
                        null,
                        complete.signalSensitivity(),
                        complete.fatigueSensitivity(),
                        complete.fatigueHalfLifeSeconds(),
                        complete.reentryTauSeconds(),
                        complete.ordinaryQuantityGamma(),
                        complete.rareOrderProbability(),
                        complete.attentionScale(),
                        complete.executionInterceptOffset(),
                        complete.followThroughScale(),
                        complete.ordinaryChildNotionalRate(),
                        complete.rareChildNotionalRate(),
                        complete.directionalUrgencyScale(),
                        complete.maxAttentionEventsPerSession()
                );

        assertThatThrownBy(() -> service.schedulePolicy(incomplete, "admin"))
                .hasMessageContaining("fields are required");
    }

    @Test
    void schedulePolicy_multipleCalibrationChanges_persistsAuditableFieldList() {
        seedCompletedCalibrationBasis();
        AutoParticipantV4PolicyScheduleRequest current =
                policyRequest(TRADE_DATE.plusDays(1));
        AutoParticipantV4PolicyScheduleRequest request =
                new AutoParticipantV4PolicyScheduleRequest(
                        current.effectiveTradeDate(),
                        "two controls at once",
                        current.basisCloseRunId(),
                        current.basisBusinessDate(),
                        current.basisContractVersion(),
                        current.basisPolicyVersion(),
                        -0.35,
                        1.70,
                        1.15,
                        2_700.0,
                        180.0,
                        3.0,
                        0.025,
                        1.25,
                        0.0,
                        1.0,
                        0.0,
                        0.0,
                        0.75,
                        0.0
                );

        service.schedulePolicy(request, "admin");

        String policyJson = jdbcTemplate.queryForObject(
                """
                select policy_json
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'SCHEDULED'
                """,
                String.class
        );
        assertThat(policyJson)
                .contains("\"changedCalibrationFields\":[\"attentionScale\",\"directionalUrgencyScale\"]")
                .doesNotContain("\"changedCalibrationField\":");
    }

    @Test
    void schedulePolicy_withoutCalibrationChange_rejectsNoOpRevision() {
        assertThatThrownBy(() -> service.schedulePolicy(
                neutralPolicyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        )).hasMessageContaining("At least one V4 calibration field");
    }

    @Test
    void schedulePolicy_kernelFieldChange_rejectsCalibrationRevision() {
        AutoParticipantV4PolicyScheduleRequest request =
                new AutoParticipantV4PolicyScheduleRequest(
                        TRADE_DATE.plusDays(1),
                        "kernel and calibration",
                        null,
                        null,
                        null,
                        null,
                        -0.35,
                        1.70,
                        1.15,
                        2_700.0,
                        180.0,
                        2.5,
                        0.025,
                        1.0,
                        0.0,
                        1.0,
                        0.0,
                        0.0,
                        0.75,
                        0.0
                );

        assertThatThrownBy(() -> service.schedulePolicy(request, "admin"))
                .hasMessageContaining("kernel fields are immutable")
                .hasMessageContaining("ordinaryQuantityGamma");
    }

    @Test
    void schedulePolicy_ordinaryNotionalOnly_acceptsRareNotionalDisabled() {
        seedCompletedCalibrationBasis();

        AutoParticipantV4PolicyScheduleRequest request =
                new AutoParticipantV4PolicyScheduleRequest(
                        TRADE_DATE.plusDays(1),
                        "ordinary child notional stage",
                        calibrationBasis.closeRunId(),
                        calibrationBasis.businessDate(),
                        calibrationBasis.contractVersion(),
                        calibrationBasis.policyVersion(),
                        -0.35,
                        1.70,
                        1.15,
                        2_700.0,
                        180.0,
                        3.0,
                        0.025,
                        1.0,
                        0.0,
                        1.0,
                        0.001,
                        0.0,
                        0.0,
                        0.0
                );

        service.schedulePolicy(request, "admin");

        assertThat(jdbcTemplate.queryForObject(
                """
                select policy_json
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'SCHEDULED'
                """,
                String.class
        ))
                .contains("\"ordinaryChildNotionalRate\":0.001")
                .contains("\"rareChildNotionalRate\":0.0");
    }

    @Test
    void schedulePolicy_firstV4Policy_requiresNeutralCutoverSnapshot() {
        jdbcTemplate.update(
                """
                delete from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                """
        );

        assertThatThrownBy(() -> service.schedulePolicy(
                policyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        )).hasMessageContaining("neutral V4 snapshot");

        service.schedulePolicy(
                neutralPolicyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'SCHEDULED'
                """,
                Integer.class
        )).isEqualTo(1);
    }

    @Test
    void getOperations_completedScaledDay_exposesActualGapWithoutPopulationMultiplication() {
        seedCompletedCalibrationBasis();

        var readiness = service.getOperations().calibrationReadiness();

        assertThat(java.util.List.of(
                readiness.targetDailyVolume(),
                readiness.observedDailyVolume(),
                readiness.dailyVolumeGap(),
                readiness.representedParticipantCount()
        )).containsExactly(100L, 80L, 20L, 100L);
        assertThat(readiness.volumeAttainmentRate())
                .isEqualByComparingTo("0.800000");
        assertThat(readiness.turnoverBandStatus()).isEqualTo("BELOW");
        assertThat(readiness.activeParticipantCount()).isOne();
        assertThat(readiness.participantIdentityMismatchCount()).isZero();
        assertThat(java.util.List.of(
                readiness.institutionBuyQuantity(),
                readiness.institutionSellQuantity(),
                readiness.institutionParticipationObserved(),
                readiness.institutionBuyMinimumAttained(),
                readiness.institutionSellMinimumAttained(),
                readiness.institutionGrossTargetAttained()
        )).containsExactly(8L, 4L, true, true, true, false);
        assertThat(java.util.List.of(
                readiness.institutionBuyParticipationRate(),
                readiness.institutionSellParticipationRate(),
                readiness.institutionGrossParticipationRate(),
                readiness.institutionAccountSideShareRate(),
                readiness.institutionGrossAttainmentRate()
        )).containsExactly(
                new BigDecimal("0.10000000"),
                new BigDecimal("0.05000000"),
                new BigDecimal("0.15000000"),
                new BigDecimal("0.07500000"),
                new BigDecimal("0.75000000")
        );
        assertThat(readiness.nextRevisionAllowed()).isTrue();
        assertThat(readiness.symbols()).singleElement().satisfies(symbol -> {
            assertThat(symbol.targetDailyVolumeRate())
                    .isEqualByComparingTo("0.10000000");
            assertThat(symbol.observedDailyVolumeRate())
                    .isEqualByComparingTo("0.08000000");
            assertThat(symbol.referenceCapacityMatched()).isTrue();
            assertThat(symbol.shareStructureMatched()).isTrue();
        });
    }

    @Test
    void schedulePolicy_activeContractWithoutPostCloseSnapshot_rejectsRevision() {
        seedCompletedCalibrationBasis();
        jdbcTemplate.update(
                """
                delete from
                    stock_auto_participant_v4_calibration_symbol_snapshot
                 where close_run_id = ?
                """,
                calibrationBasis.closeRunId()
        );
        jdbcTemplate.update(
                """
                delete from stock_auto_participant_v4_calibration_snapshot
                 where close_run_id = ?
                """,
                calibrationBasis.closeRunId()
        );

        assertThatThrownBy(() -> service.schedulePolicy(
                policyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        )).hasMessageContaining("complete reconciled day")
                .hasMessageContaining(
                        "COMPLETED_CALIBRATION_SNAPSHOT_NOT_FOUND"
                );
    }

    @Test
    void schedulePolicy_staleCompletedDayBasis_rejectsRevision() {
        seedCompletedCalibrationBasis();
        AutoParticipantV4PolicyScheduleRequest current =
                policyRequest(TRADE_DATE.plusDays(1));
        AutoParticipantV4PolicyScheduleRequest stale =
                new AutoParticipantV4PolicyScheduleRequest(
                        current.effectiveTradeDate(),
                        current.changeReason(),
                        current.basisCloseRunId() - 1L,
                        current.basisBusinessDate(),
                        current.basisContractVersion(),
                        current.basisPolicyVersion(),
                        current.executionIntercept(),
                        current.signalSensitivity(),
                        current.fatigueSensitivity(),
                        current.fatigueHalfLifeSeconds(),
                        current.reentryTauSeconds(),
                        current.ordinaryQuantityGamma(),
                        current.rareOrderProbability(),
                        current.attentionScale(),
                        current.executionInterceptOffset(),
                        current.followThroughScale(),
                        current.ordinaryChildNotionalRate(),
                        current.rareChildNotionalRate(),
                        current.directionalUrgencyScale(),
                        current.maxAttentionEventsPerSession()
                );

        assertThatThrownBy(() -> service.schedulePolicy(stale, "admin"))
                .hasMessageContaining("basis is stale");
    }

    private AutoParticipantV4PolicyScheduleRequest policyRequest(
            LocalDate effectiveTradeDate
    ) {
        return new AutoParticipantV4PolicyScheduleRequest(
                effectiveTradeDate,
                "probabilistic calibration",
                calibrationBasis == null ? null : calibrationBasis.closeRunId(),
                calibrationBasis == null ? null : calibrationBasis.businessDate(),
                calibrationBasis == null ? null : calibrationBasis.contractVersion(),
                calibrationBasis == null ? null : calibrationBasis.policyVersion(),
                -0.35,
                1.70,
                1.15,
                2_700.0,
                180.0,
                3.0,
                0.025,
                1.0,
                0.0,
                1.0,
                0.0,
                0.0,
                0.75,
                0.0
        );
    }

    private AutoParticipantV4PolicyScheduleRequest neutralPolicyRequest(
            LocalDate effectiveTradeDate
    ) {
        return new AutoParticipantV4PolicyScheduleRequest(
                effectiveTradeDate,
                "neutral V4 cutover",
                null,
                null,
                null,
                null,
                -0.35,
                1.70,
                1.15,
                2_700.0,
                180.0,
                3.0,
                0.025,
                1.0,
                0.0,
                1.0,
                0.0,
                0.0,
                0.0,
                0.0
        );
    }

    private void seedNeutralDraft() {
        jdbcTemplate.update(
                """
                delete from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                """
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    behavior_model_version, status, effective_trade_date,
                    runtime_enabled, policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values (
                    'V4', 'DRAFT', null, false,
                    '{"model":"V4","executionIntercept":-0.35,'
                    || '"signalSensitivity":1.70,"fatigueSensitivity":1.15,'
                    || '"fatigueHalfLifeSeconds":2700,"reentryTauSeconds":180,'
                    || '"ordinaryQuantityGamma":3.0,"rareOrderProbability":0.025,'
                    || '"attentionScale":1.0,"executionInterceptOffset":0.0,'
                    || '"followThroughScale":1.0,"ordinaryChildNotionalRate":0.0,'
                    || '"rareChildNotionalRate":0.0,"directionalUrgencyScale":0.0,'
                    || '"maxAttentionEventsPerSession":0.0}',
                    'SYSTEM_V4_RECONSTRUCTION', ?, null, null
                )
                """,
                NOW.minusDays(1)
        );
    }

    private void seedPreparingFence() {
        jdbcTemplate.update(
                """
                insert into stock_market_session_fence(
                    market_type, symbol, business_date, session_epoch,
                    session_state, state_changed_at, version,
                    created_at, updated_at
                ) values (
                    'ORDER_BOOK', 'DEMO004', ?, 1,
                    'PREPARING', ?, 0, ?, ?
                )
                """,
                TRADE_DATE,
                NOW,
                NOW,
                NOW
        );
    }

    private void seedCompletedCalibrationBasis() {
        long activePolicyVersion = jdbcTemplate.queryForObject(
                """
                select policy_version
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'ACTIVE'
                """,
                Long.class
        );
        LocalDate completedDate = TRADE_DATE.minusDays(1);
        jdbcTemplate.update(
                """
                insert into stock_scaled_market_contract(
                    contract_version, reference_market, reference_date,
                    market_scale_rate, target_mature_symbol_count,
                    target_issued_shares, target_market_capitalization,
                    target_daily_volume, target_daily_turnover_lower,
                    target_daily_turnover_upper, effective_business_date,
                    share_rebase_plan_id, price_capital_rebase_plan_id,
                    role_capacity_plan_id, status, change_reason,
                    created_by, created_at, schedule_reason, scheduled_by,
                    scheduled_at, activated_at
                ) values (
                    91, 'KOSPI_COMMON', DATE '2026-07-30',
                    0.01000000, 1, 1000, 100000.00,
                    100, 9000.00, 11000.00, ?,
                    81, 82, 83, 'ACTIVE', 'calibration test',
                    'TEST', ?, 'calibration test', 'TEST', ?, ?
                )
                """,
                completedDate,
                NOW.minusDays(2),
                NOW.minusDays(2),
                NOW.minusDays(2)
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_population_contract(
                    contract_version, engine_participant_count,
                    represented_participant_count, population_weight,
                    target_auto_participant_aum,
                    target_auto_participant_aum_rate, capital_basis,
                    created_at, updated_at
                ) values (
                    91, 1, 100, 100.0000, 50000.00,
                    0.50000000, 'EXTERNAL_REFERENCE', ?, ?
                )
                """,
                NOW.minusDays(2),
                NOW.minusDays(2)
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
                    91, 'DEMO004', 1.00000000, 1.00000000,
                    1000, 800, 100.00, 100000.00, 100,
                    1.00000000, 'MATURE', ?, ?, ?
                )
                """,
                completedDate,
                NOW.minusDays(2),
                NOW.minusDays(2)
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_v4_calibration_snapshot(
                    close_run_id, simulation_trade_date,
                    contract_version, policy_version,
                    target_symbol_count, observed_symbol_count,
                    engine_participant_count,
                    represented_participant_count, population_weight,
                    observed_participant_state_count,
                    active_participant_count,
                    participant_identity_mismatch_count,
                    target_daily_volume, observed_daily_volume,
                    daily_volume_gap, volume_attainment_rate,
                    target_daily_turnover_lower,
                    target_daily_turnover_upper,
                    observed_daily_turnover, turnover_band_status,
                    market_execution_count,
                    market_submitted_order_count,
                    market_cancelled_order_count,
                    session_close_cancelled_order_count,
                    auto_submitted_order_count,
                    auto_cancelled_order_count,
                    basis_order_contract_violation_count,
                    target_institution_gross_participation_rate,
                    minimum_institution_buy_participation_rate,
                    minimum_institution_sell_participation_rate,
                    institution_buy_quantity,
                    institution_sell_quantity,
                    institution_buy_participation_rate,
                    institution_sell_participation_rate,
                    institution_gross_participation_rate,
                    institution_account_side_share_rate,
                    institution_gross_attainment_rate,
                    institution_gross_target_attained,
                    institution_buy_minimum_attained,
                    institution_sell_minimum_attained,
                    institution_participation_observed,
                    reference_capacity_mismatch_count,
                    share_structure_mismatch_count,
                    next_revision_allowed, blocker_codes,
                    created_at, updated_at
                ) values (
                    700, ?, 91, ?,
                    1, 1, 1, 100, 100.0000, 1, 1, 0,
                    100, 80, 20, 0.80000000,
                    9000.00, 11000.00, 8000.00, 'BELOW',
                    10, 12, 2, 3, 8, 1, 0,
                    0.20000000, 0.05000000, 0.05000000,
                    8, 4, 0.10000000, 0.05000000,
                    0.15000000, 0.07500000, 0.75000000,
                    false, true, true, true,
                    0, 0,
                    true, '', ?, ?
                )
                """,
                completedDate,
                activePolicyVersion,
                completedDate.atTime(15, 31),
                completedDate.atTime(15, 31)
        );
        jdbcTemplate.update(
                """
                insert into
                    stock_auto_participant_v4_calibration_symbol_snapshot(
                    close_run_id, symbol, calibration_priority,
                    target_issued_shares, observed_issued_shares,
                    target_tradable_shares, observed_tradable_shares,
                    target_daily_volume, observed_daily_volume,
                    daily_volume_gap, target_daily_volume_rate,
                    observed_daily_volume_rate, volume_attainment_rate,
                    target_reference_price, observed_close_price,
                    target_daily_turnover, observed_daily_turnover,
                    execution_count, reference_capacity_matched,
                    share_structure_matched, created_at
                ) values (
                    700, 'DEMO004', 1,
                    1000, 1000, 800, 800,
                    100, 80, 20,
                    0.10000000, 0.08000000, 0.80000000,
                    100.00, 100.00, 10000.00, 8000.00,
                    10, true, true, ?
                )
                """,
                completedDate.atTime(15, 31)
        );
        calibrationBasis = new CalibrationBasis(
                700L,
                completedDate,
                91L,
                activePolicyVersion
        );
    }

    private record CalibrationBasis(
            long closeRunId,
            LocalDate businessDate,
            long contractVersion,
            long policyVersion
    ) {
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

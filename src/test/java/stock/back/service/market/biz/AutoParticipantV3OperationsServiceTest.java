package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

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
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import stock.back.service.market.vo.AutoParticipantV3RuntimeRequest;
import stock.back.service.market.vo.AutoParticipantV3PolicyScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class AutoParticipantV3OperationsServiceTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2027, 1, 27);
    private static final LocalDateTime NOW = TRADE_DATE.atTime(10, 0);

    private JdbcTemplate jdbcTemplate;
    private SimulationClockService simulationClockService;
    private AutoParticipantV3OperationsService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:v3_operations_" + UUID.randomUUID()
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
        service = new AutoParticipantV3OperationsService(
                jdbcTemplate,
                simulationClockService
        );
    }

    @Test
    void getOperations_emptyTradeDateStillExposesActiveV3Policy() {
        var operations = service.getOperations();

        assertThat(operations.simulationTradeDate()).isEqualTo(TRADE_DATE);
        assertThat(operations.policies()).hasSize(1);
        assertThat(operations.policies().getFirst().status()).isEqualTo("ACTIVE");
        assertThat(operations.policies().getFirst().policyJson()).contains("\"model\":\"V3\"");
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
                new AutoParticipantV3RuntimeRequest(false, " "),
                "admin"
        )).hasMessageContaining("reason");

        service.updateRuntime(
                new AutoParticipantV3RuntimeRequest(false, "Emergency stop"),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select runtime_enabled
                  from stock_auto_participant_policy_revision
                 where status = 'ACTIVE'
                """,
                Boolean.class
        )).isFalse();
    }

    @Test
    void schedulePolicy_futureDatePersistsExplicitSnapshotWithoutReplacingActivePolicy() {
        service.schedulePolicy(
                policyRequest(TRADE_DATE.plusDays(1)),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_policy_revision
                 where status = 'ACTIVE'
                """,
                Integer.class
        )).isEqualTo(1);
        var scheduled = jdbcTemplate.queryForMap(
                """
                select status, effective_trade_date, policy_json, created_by
                  from stock_auto_participant_policy_revision
                 where status = 'SCHEDULED'
                """
        );
        assertThat(scheduled)
                .containsEntry("status", "SCHEDULED")
                .containsEntry(
                        "effective_trade_date",
                        java.sql.Date.valueOf(TRADE_DATE.plusDays(1))
                )
                .containsEntry("created_by", "admin");
        assertThat((String) scheduled.get("policy_json"))
                .contains("\"flowCalibrationStage\":1")
                .contains("\"ordinaryChildNotionalRate\":0.01")
                .contains("\"changeReason\":\"probabilistic calibration\"")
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
    void schedulePolicy_missingFieldRejectsImplicitNumericDefault() {
        AutoParticipantV3PolicyScheduleRequest complete =
                policyRequest(TRADE_DATE.plusDays(1));
        AutoParticipantV3PolicyScheduleRequest incomplete =
                new AutoParticipantV3PolicyScheduleRequest(
                        complete.effectiveTradeDate(),
                        complete.changeReason(),
                        null,
                        complete.signalSensitivity(),
                        complete.fatigueSensitivity(),
                        complete.fatigueHalfLifeSeconds(),
                        complete.reentryTauSeconds(),
                        complete.ordinaryQuantityGamma(),
                        complete.rareLargeOrderProbability(),
                        complete.flowCalibrationStage(),
                        complete.voluntaryAttentionScale(),
                        complete.executionInterceptOffset(),
                        complete.profileFollowThroughScale(),
                        complete.ordinaryChildNotionalRate(),
                        complete.rareChildNotionalRate(),
                        complete.maxAttentionEventsPerSession()
                );

        assertThatThrownBy(() -> service.schedulePolicy(incomplete, "admin"))
                .hasMessageContaining("fields are required");
    }

    private AutoParticipantV3PolicyScheduleRequest policyRequest(
            LocalDate effectiveTradeDate
    ) {
        return new AutoParticipantV3PolicyScheduleRequest(
                effectiveTradeDate,
                "probabilistic calibration",
                -0.35,
                1.70,
                1.15,
                2_700.0,
                180.0,
                2.5,
                0.005,
                1,
                1.0,
                0.35,
                1.10,
                0.010,
                0.020,
                150.0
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

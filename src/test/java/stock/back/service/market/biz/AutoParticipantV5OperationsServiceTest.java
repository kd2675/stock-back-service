package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;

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

import stock.back.service.market.vo.AutoParticipantV5PolicyScheduleRequest;
import stock.back.service.market.vo.AutoParticipantV5RuntimeRequest;
import web.common.core.simulation.SimulationClockSnapshot;

class AutoParticipantV5OperationsServiceTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2028, 1, 3);
    private static final LocalDateTime NOW = TRADE_DATE.atTime(5, 30);

    private JdbcTemplate jdbcTemplate;
    private AutoParticipantV5OperationsService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:v5_operations_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                "",
                true
        );
        new ResourceDatabasePopulator(
                new FileSystemResource(batchH2Ddl())
        ).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update(
                """
                insert into stock_simulation_clock(
                    clock_id, base_simulation_date,
                    real_seconds_per_simulation_day,
                    accumulated_real_seconds, running,
                    last_started_at, last_heartbeat_at,
                    created_at, updated_at
                ) values ('DEFAULT', ?, 7200, 0, false, null, null, ?, ?)
                """,
                TRADE_DATE,
                NOW,
                NOW
        );
        SimulationClockService simulationClockService =
                org.mockito.Mockito.mock(SimulationClockService.class);
        when(simulationClockService.currentSnapshot()).thenReturn(clock());
        AutoParticipantV5CalibrationService calibrationService =
                new AutoParticipantV5CalibrationService(
                        JdbcClient.create(jdbcTemplate)
                );
        service = new AutoParticipantV5OperationsService(
                jdbcTemplate,
                simulationClockService,
                calibrationService,
                new ObjectMapper().findAndRegisterModules()
        );
    }

    @Test
    void getOperations_withoutV5Policy_returnsFreshEmptyState() {
        var operations = service.getOperations();

        assertThat(operations.simulationTradeDate()).isEqualTo(TRADE_DATE);
        assertThat(operations.policies()).isEmpty();
        assertThat(operations.accountStates()).isEmpty();
        assertThat(operations.dailySummary().accountCount()).isZero();
        assertThat(operations.calibrationReadiness().scaledMarketContractActive())
                .isFalse();
    }

    @Test
    void schedulePolicy_firstRevision_requiresFullV5SnapshotAndStartsDisabled() {
        service.schedulePolicy(initialPolicy(TRADE_DATE.plusDays(1)), "admin");

        PolicyRow row = jdbcTemplate.queryForObject(
                """
                select behavior_model_version, status, runtime_enabled, policy_json
                  from stock_auto_participant_policy_revision
                 where status = 'SCHEDULED'
                """,
                (resultSet, rowNumber) -> new PolicyRow(
                        resultSet.getString("behavior_model_version"),
                        resultSet.getString("status"),
                        resultSet.getBoolean("runtime_enabled"),
                        resultSet.getString("policy_json")
                )
        );
        assertThat(row).isNotNull();
        assertThat(row.modelVersion()).isEqualTo("V5");
        assertThat(row.status()).isEqualTo("SCHEDULED");
        assertThat(row.runtimeEnabled()).isFalse();
        assertThat(row.policyJson())
                .contains("\"model\":\"V5\"")
                .contains("\"algorithmRevision\":\"V5-FRESH-1\"")
                .contains("\"maxOrdersPerParticipantPerDay\":32")
                .doesNotContain("V4")
                .doesNotContain("populationWeight");
    }

    @Test
    void schedulePolicy_firstRevision_rejectsCalibrationBasisInheritance() {
        AutoParticipantV5PolicyScheduleRequest request = new AutoParticipantV5PolicyScheduleRequest(
                TRADE_DATE.plusDays(1),
                "fresh V5 policy",
                1L,
                TRADE_DATE.minusDays(1),
                1L,
                1L,
                1.0,
                0.0,
                1.0,
                1.0,
                0.0,
                32,
                2,
                0.05
        );

        assertThatThrownBy(() -> service.schedulePolicy(request, "admin"))
                .hasMessageContaining("must not inherit a calibration basis");
    }

    @Test
    void schedulePolicy_withoutCommissioningGate_rejectsPolicyCreation() {
        jdbcTemplate.update(
                "delete from stock_simulation_clock where clock_id = 'DEFAULT'"
        );

        assertThatThrownBy(() -> service.schedulePolicy(
                initialPolicy(TRADE_DATE.plusDays(1)),
                "admin"
        )).hasMessageContaining("DEFAULT simulation clock");

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from stock_auto_participant_policy_revision",
                Integer.class
        )).isZero();
    }

    @Test
    void schedulePolicy_zeroChildNotional_rejectsRuntimeInvalidPolicy() {
        AutoParticipantV5PolicyScheduleRequest baseline = initialPolicy(
                TRADE_DATE.plusDays(1)
        );
        AutoParticipantV5PolicyScheduleRequest request =
                new AutoParticipantV5PolicyScheduleRequest(
                        baseline.effectiveTradeDate(),
                        baseline.changeReason(),
                        baseline.basisCloseRunId(),
                        baseline.basisBusinessDate(),
                        baseline.basisContractVersion(),
                        baseline.basisPolicyVersion(),
                        baseline.attentionRateScale(),
                        baseline.decisionThresholdOffset(),
                        baseline.quantityScale(),
                        baseline.surpriseRateScale(),
                        baseline.cancellationThresholdOffset(),
                        baseline.maxOrdersPerParticipantPerDay(),
                        baseline.maxOpenOrdersPerParticipant(),
                        0.0
                );

        assertThatThrownBy(() -> service.schedulePolicy(request, "admin"))
                .hasMessageContaining("maxChildNotionalRate");
    }

    @Test
    void updateRuntime_changesOnlyTheSingleActiveV5Policy() {
        long policyVersion = insertActivePolicy(true);

        assertThatThrownBy(() -> service.updateRuntime(
                new AutoParticipantV5RuntimeRequest(false, " "),
                "admin"
        )).hasMessageContaining("reason");

        service.updateRuntime(
                new AutoParticipantV5RuntimeRequest(false, "operator stop"),
                "admin"
        );

        assertThat(jdbcTemplate.queryForObject(
                "select runtime_enabled from stock_auto_participant_policy_revision where policy_version = ?",
                Boolean.class,
                policyVersion
        )).isFalse();
    }

    @Test
    void schedulePolicy_withActivePolicy_requiresCompletedV5Calibration() {
        insertActivePolicy(true);

        assertThatThrownBy(() -> service.schedulePolicy(
                initialPolicy(TRADE_DATE.plusDays(1)),
                "admin"
        )).hasMessageContaining("complete reconciled day");
    }

    private long insertActivePolicy(boolean runtimeEnabled) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    behavior_model_version, status, effective_trade_date,
                    runtime_enabled, policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values ('V5', 'ACTIVE', ?, ?, ?, 'test', ?, ?, null)
                """,
                TRADE_DATE.minusDays(1),
                runtimeEnabled,
                policyJson(),
                NOW.minusDays(1),
                NOW.minusDays(1)
        );
        return jdbcTemplate.queryForObject(
                "select max(policy_version) from stock_auto_participant_policy_revision",
                Long.class
        );
    }

    private AutoParticipantV5PolicyScheduleRequest initialPolicy(
            LocalDate effectiveTradeDate
    ) {
        return new AutoParticipantV5PolicyScheduleRequest(
                effectiveTradeDate,
                "fresh V5 policy",
                null,
                null,
                null,
                null,
                1.0,
                0.0,
                1.0,
                1.0,
                0.0,
                32,
                2,
                0.05
        );
    }

    private String policyJson() {
        return """
                {"model":"V5","algorithmRevision":"V5-FRESH-1",
                 "attentionRateScale":1.0,"decisionThresholdOffset":0.0,
                 "quantityScale":1.0,"surpriseRateScale":1.0,
                 "cancellationThresholdOffset":0.0,
                 "maxOrdersPerParticipantPerDay":32,
                 "maxOpenOrdersPerParticipant":2,
                 "maxChildNotionalRate":0.05}
                """;
    }

    private SimulationClockSnapshot clock() {
        return new SimulationClockSnapshot(
                TRADE_DATE,
                NOW,
                TRADE_DATE.atStartOfDay(),
                NOW,
                TRADE_DATE.atStartOfDay(),
                7_200,
                false,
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
        return workingDirectory
                .resolve("stock-batch-service/src/main/resources/db/ddl/stock_h2.sql")
                .normalize();
    }

    private record PolicyRow(
            String modelVersion,
            String status,
            boolean runtimeEnabled,
            String policyJson
    ) {
    }
}

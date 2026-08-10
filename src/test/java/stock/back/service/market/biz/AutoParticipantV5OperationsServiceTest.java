package stock.back.service.market.biz;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import web.common.core.simulation.SimulationClockSnapshot;

class AutoParticipantV5OperationsServiceTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2028, 1, 3);
    private static final LocalDateTime NOW = TRADE_DATE.atTime(5, 30);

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
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl()))
                .execute(dataSource);
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        SimulationClockService simulationClockService =
                org.mockito.Mockito.mock(SimulationClockService.class);
        when(simulationClockService.currentSnapshot()).thenReturn(clock());
        AutoParticipantV5CalibrationService calibrationService =
                new AutoParticipantV5CalibrationService(jdbcClient);
        service = new AutoParticipantV5OperationsService(
                jdbcClient,
                simulationClockService,
                calibrationService
        );
    }

    @Test
    void getOperations_withoutRuntimeRows_reportsCodeDefinedV5Model() {
        var operations = service.getOperations();

        assertThat(operations.simulationTradeDate()).isEqualTo(TRADE_DATE);
        assertThat(operations.codeModel().behaviorModelVersion()).isEqualTo("V5");
        assertThat(operations.codeModel().modelVersion()).isEqualTo(5L);
        assertThat(operations.codeModel().configurationSource()).isEqualTo("CODE");
        assertThat(operations.accountStates()).isEmpty();
        assertThat(operations.dailySummary().accountCount()).isZero();
        assertThat(operations.calibrationReadiness().scaledMarketContractActive())
                .isFalse();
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
}

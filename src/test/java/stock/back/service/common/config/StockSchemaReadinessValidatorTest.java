package stock.back.service.common.config;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class StockSchemaReadinessValidatorTest {

    @Test
    void mysqlCheckClauseQuery_disabledChecks_excludesThemFromReadiness() {
        assertThat(StockSchemaReadinessValidator.MYSQL_ENFORCED_CHECK_CLAUSES_SQL)
                .contains(
                        "information_schema.table_constraints",
                        "table_constraint.constraint_type = 'CHECK'",
                        "table_constraint.enforced = 'YES'"
                );
    }

    @Test
    void run_completeCanonicalH2Schema_passesAllEodRequirements() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_complete;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-19-eod-v2"
        );

        assertThatCode(() -> validator.run(null)).doesNotThrowAnyException();
    }

    @Test
    void extractCheckLiterals_mysqlEscapedQuotes_returnsExactValues() {
        String checkClause = """
                (`participant_category` in (
                  _utf8mb4\\'MANUAL_PARTICIPANT\\',
                  _utf8mb4\\'AUTO_PARTICIPANT\\'
                ))
                """;

        assertThat(StockSchemaReadinessValidator.extractCheckLiterals(checkClause))
                .containsExactlyInAnyOrder("manual_participant", "auto_participant");
    }

    @Test
    void run_missingEodSchema_failsClosedBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_missing;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-19-eod-v2"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Stock EOD schema is not ready")
                .hasMessageContaining("stock_market_session_fence");
    }

    @Test
    void run_legacyEntitlementStatusCheck_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_legacy_entitlement_check;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute(
                "alter table stock_corporate_action_entitlement drop constraint chk_stock_corporate_action_entitlement_status"
        );
        jdbcTemplate.execute(
                """
                alter table stock_corporate_action_entitlement
                  add constraint chk_stock_corporate_action_entitlement_status check (
                    status in ('ANNOUNCED', 'SUBSCRIBED', 'EXPIRED', 'PAID')
                  )
                """
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-19-eod-v2"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chk_stock_corporate_action_entitlement_status CHECK token partially_subscribed");
    }

    @Test
    void run_nullableProfileExecutionPolicy_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_nullable_profile_policy;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        new JdbcTemplate(dataSource).execute(
                "alter table stock_auto_participant_profile_config alter column pricing_mode drop not null"
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stock_auto_participant_profile_config.pricing_mode NOT NULL constraint");
    }

    @Test
    void run_partialAutoProfileCheck_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_partial_profile_check;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("alter table stock_order drop constraint chk_stock_order_auto_profile_type");
        jdbcTemplate.execute(
                """
                alter table stock_order
                  add constraint chk_stock_order_auto_profile_type check (
                    auto_profile_type is null or auto_profile_type in ('PASSIVE_LIMIT_TRADER', 'OBSERVER')
                  )
                """
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chk_stock_order_auto_profile_type CHECK token news_reactive");
    }

    @Test
    void run_missingFundingBudgetActionIndex_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_funding_action_index;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        new JdbcTemplate(dataSource).execute("drop index idx_stock_auto_funding_budget_action");
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "stock_auto_participant_funding_budget.idx_stock_auto_funding_budget_action index"
                );
    }

    @Test
    void run_legacyInstitutionDecisionModeCheck_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_institution_mode;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute(
                "alter table stock_institution_decision_run "
                        + "drop constraint chk_stock_institution_decision_run_mode"
        );
        jdbcTemplate.execute(
                """
                alter table stock_institution_decision_run
                  add constraint chk_stock_institution_decision_run_mode
                  check (execution_mode in ('SHADOW', 'PILOT', 'LIVE'))
                """
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "chk_stock_institution_decision_run_mode CHECK forbidden token shadow"
                );
    }

    @Test
    void run_missingAutoParticipantCheckContract_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_missing_auto_checks;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute(
                "alter table stock_order drop constraint chk_stock_order_auto_policy_version"
        );
        jdbcTemplate.execute(
                "alter table stock_auto_participant_v5_daily_state "
                        + "drop constraint chk_stock_auto_behavior_optimistic_version"
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chk_stock_order_auto_policy_version CHECK constraint")
                .hasMessageContaining("chk_stock_auto_behavior_optimistic_version CHECK constraint");
    }

    @Test
    void run_nullableV5OrderOriginCheck_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_nullable_v5_origin;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute(
                "alter table stock_order drop constraint chk_stock_order_v5_auto_metadata"
        );
        jdbcTemplate.execute(
                """
                alter table stock_order
                  add constraint chk_stock_order_v5_auto_metadata check (
                    auto_behavior_model_version is null
                    or auto_behavior_model_version <> 'V5'
                    or (
                      origin_type = 'AUTO_PARTICIPANT'
                      and auto_profile_type is not null
                      and auto_policy_version = 5
                      and auto_behavior_event_sequence is not null
                      and auto_decision_trace is not null
                      and decision_urgency is not null
                    )
                  )
                """
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-08-07-v5-code-model"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "chk_stock_order_v5_auto_metadata CHECK fragment origin_typeisnotnull"
                );
    }

    @Test
    void run_combinedAutoBehaviorCheck_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_combined_auto_check;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        new JdbcTemplate(dataSource).execute(
                """
                alter table stock_auto_participant_v5_daily_state
                  add constraint chk_stock_auto_behavior_values check (
                    model_version = 5
                    and participant_config_version > 0
                    and event_sequence >= 0
                    and fatigue_score >= 0
                    and submitted_order_count >= 0
                    and submitted_notional >= 0
                    and observed_execution_count >= 0
                    and observed_execution_notional >= 0
                    and observed_cancel_count >= 0
                    and optimistic_version >= 0
                  )
                """
        );
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chk_stock_auto_behavior_values legacy CHECK removal");
    }

    @Test
    void run_legacyShadowSchema_failsBeforeApiAcceptsRequests() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:back_schema_readiness_legacy_shadow;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        );
        dataSource.setDriverClassName("org.h2.Driver");
        new ResourceDatabasePopulator(new FileSystemResource(batchH2Ddl())).execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("""
                alter table stock_auto_participant
                  add column behavior_evaluation_mode varchar(20) not null default 'EXECUTE'
                """);
        jdbcTemplate.execute("""
                alter table stock_auto_participant
                  add constraint chk_stock_auto_participant_behavior_evaluation
                    check (behavior_evaluation_mode in ('EXECUTE', 'SHADOW'))
                """);
        jdbcTemplate.execute("""
                create table stock_auto_profile_decision_day_summary(
                    business_date date not null primary key
                )
                """);
        jdbcTemplate.execute("""
                create table stock_listing_auto_account_config(
                    symbol varchar(20) not null primary key
                )
                """);
        @SuppressWarnings("unchecked")
        ObjectProvider<BuildProperties> buildPropertiesProvider = mock(ObjectProvider.class);
        StockSchemaReadinessValidator validator = new StockSchemaReadinessValidator(
                dataSource,
                buildPropertiesProvider,
                "2026-07-27-auto-participant-v3-probabilistic"
        );

        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("stock_auto_participant.behavior_evaluation_mode legacy column removal")
                .hasMessageContaining("stock_auto_profile_decision_day_summary legacy table removal")
                .hasMessageContaining("stock_listing_auto_account_config legacy table removal")
                .hasMessageContaining("chk_stock_auto_participant_behavior_evaluation legacy CHECK removal");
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

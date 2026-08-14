package stock.back.service.market.biz;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;

import stock.back.service.database.entity.AutoParticipantProfileType;
import stock.back.service.market.vo.AutoParticipantActivityScope;
import stock.back.service.market.vo.AutoParticipantProfileOverviewResponse;
import stock.back.service.market.vo.AutoProfileCohortResponse;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("mysql-scale")
class AutoProfileCohortMysqlScaleTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2028, 2, 1, 10, 0);
    private static final int JDBC_BATCH_SIZE = 1_000;
    private static final int QUERY_REPETITIONS = 101;
    private static final BigDecimal ACCOUNT_AUM = new BigDecimal("8180460000.00");
    private static final BigDecimal HOLDING_VALUE = new BigDecimal("50000.00");
    private static final BigDecimal ACCOUNT_CASH = ACCOUNT_AUM.subtract(HOLDING_VALUE);
    static final List<String> REQUIRED_CANONICAL_TABLES = List.of(
            "stock_account",
            "stock_account_cash_flow",
            "stock_account_asset_transfer",
            "stock_corporate_action_entitlement",
            "stock_order",
            "stock_execution_account_day_summary",
            "stock_auto_participant",
            "stock_auto_profile_cohort",
            "stock_auto_profile_symbol_config",
            "stock_holding",
            "stock_price",
            "stock_simulation_clock"
    );
    private static final List<String> PROFILE_TYPES = Arrays.stream(
                    AutoParticipantProfileType.values()
            )
            .map(Enum::name)
            .toList();
    private static final List<String> SYMBOLS = List.of(
            "DEMO001", "DEMO002", "DEMO003", "DEMO004",
            "DEMO005", "DEMO006", "DEMO007", "DEMO008"
    );

    private static MySQLContainer mysql;
    private static String jdbcUrl;
    private static String username;
    private static String password;

    @BeforeAll
    static void startDatabase() {
        String externalUrl = System.getProperty("stock.mysql.scale.jdbc-url", "").trim();
        if (!externalUrl.isBlank()) {
            if (!Boolean.getBoolean("stock.mysql.scale.external-confirm")) {
                throw new IllegalStateException(
                        "External MySQL scale test requires stock.mysql.scale.external-confirm=true"
                );
            }
            jdbcUrl = externalUrl;
            username = System.getProperty("stock.mysql.scale.username", "");
            password = System.getProperty("stock.mysql.scale.password", "");
            requireEmptyDedicatedExternalSchema();
            return;
        }
        mysql = new MySQLContainer("mysql:8.0.36")
                .withDatabaseName("stock_profile_scale_test")
                .withUsername("stock_test")
                .withPassword("stock_test");
        mysql.start();
        jdbcUrl = mysql.getJdbcUrl();
        username = mysql.getUsername();
        password = mysql.getPassword();
    }

    @AfterAll
    static void stopDatabase() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    private static void requireEmptyDedicatedExternalSchema() {
        JdbcTemplate template = new JdbcTemplate(new DriverManagerDataSource(
                jdbcUrl,
                username,
                password
        ));
        String schema = template.queryForObject("select database()", String.class);
        Long tableCount = template.queryForObject(
                "select count(*) from information_schema.tables where table_schema = database()",
                Long.class
        );
        if (schema == null || !schema.endsWith("_scale_test") || tableCount == null || tableCount != 0L) {
            throw new IllegalStateException(
                    "External MySQL scale test requires an empty schema ending in _scale_test"
            );
        }
    }

    @Test
    void profileCohortOverview_atConfiguredAccountStages_reconcilesPopulationAndAum() {
        JdbcTemplate jdbcTemplate = jdbcTemplate();
        createSchema(jdbcTemplate);
        seedReferenceData(jdbcTemplate);
        AutoProfileCohortQueryService queryService = new AutoProfileCohortQueryService(
                JdbcClient.create(jdbcTemplate)
        );
        AutoParticipantProfileOverviewQueryService fullOverviewQueryService =
                new AutoParticipantProfileOverviewQueryService(
                        jdbcTemplate,
                        new SimulationClockService(JdbcClient.create(jdbcTemplate)),
                        new SimpleMeterRegistry()
                );
        int seededAccounts = 0;

        for (int targetAccountCount : configuredAccountCounts()) {
            seedAccounts(jdbcTemplate, seededAccounts + 1, targetAccountCount);
            seededAccounts = targetAccountCount;
            refreshCohortTargets(jdbcTemplate, targetAccountCount);

            List<AutoProfileCohortResponse> cohorts = queryService.getCohorts();
            assertThat(cohorts).hasSize(PROFILE_TYPES.size());
            assertThat(cohorts.stream().mapToLong(AutoProfileCohortResponse::activeAccountCount).sum())
                    .isEqualTo(targetAccountCount);
            assertThat(cohorts.stream().map(AutoProfileCohortResponse::actualAum).reduce(
                    BigDecimal.ZERO,
                    BigDecimal::add
            )).isEqualByComparingTo(ACCOUNT_AUM.multiply(BigDecimal.valueOf(targetAccountCount)));

            long profileOverviewP99Millis = p99Millis(
                    QUERY_REPETITIONS,
                    queryService::getCohorts
            );
            List<AutoParticipantProfileOverviewResponse> fullOverviews =
                    fullOverviewQueryService.getAutoParticipantProfileOverviews(
                            AutoParticipantActivityScope.RECENT_SIMULATION_DAY,
                            List.of()
                    );
            assertThat(fullOverviews).hasSize(PROFILE_TYPES.size());
            assertThat(fullOverviews.stream()
                    .mapToLong(AutoParticipantProfileOverviewResponse::accountCount)
                    .sum()).isEqualTo(targetAccountCount);
            assertThat(fullOverviews.stream()
                    .map(AutoParticipantProfileOverviewResponse::estimatedTotalAsset)
                    .reduce(BigDecimal.ZERO, BigDecimal::add))
                    .isEqualByComparingTo(ACCOUNT_AUM.multiply(BigDecimal.valueOf(targetAccountCount)));
            assertThat(fullOverviews.stream()
                    .mapToLong(AutoParticipantProfileOverviewResponse::todayExecutionCount)
                    .sum()).isEqualTo(targetAccountCount);
            assertThat(fullOverviews.stream()
                    .map(AutoParticipantProfileOverviewResponse::netCashFlow)
                    .reduce(BigDecimal.ZERO, BigDecimal::add))
                    .isEqualByComparingTo(ACCOUNT_AUM.multiply(BigDecimal.valueOf(targetAccountCount)));
            long fullProfileOverviewP99Millis = p99Millis(
                    QUERY_REPETITIONS,
                    () -> fullOverviewQueryService.getAutoParticipantProfileOverviews(
                            AutoParticipantActivityScope.RECENT_SIMULATION_DAY,
                            List.of()
                    )
            );
            assertThat(profileOverviewP99Millis).isLessThanOrEqualTo(queryMaxMillis());
            assertThat(fullProfileOverviewP99Millis)
                    .isLessThanOrEqualTo(fullProfileOverviewMaxMillis());
            printResult(
                    jdbcTemplate,
                    targetAccountCount,
                    profileOverviewP99Millis,
                    fullProfileOverviewP99Millis,
                    schemaSizeBytes(jdbcTemplate)
            );
        }
    }

    private JdbcTemplate jdbcTemplate() {
        return new JdbcTemplate(new DriverManagerDataSource(
                jdbcUrl,
                username,
                password
        ));
    }

    private void createSchema(JdbcTemplate jdbcTemplate) {
        String canonicalDdl = readCanonicalDdl();
        for (String tableName : REQUIRED_CANONICAL_TABLES) {
            jdbcTemplate.execute(extractCreateTable(canonicalDdl, tableName));
        }
    }

    static String readCanonicalDdl() {
        List<Path> candidates = List.of(
                Path.of("stock-back-service/src/main/resources/db/ddl/stock_all.sql"),
                Path.of("src/main/resources/db/ddl/stock_all.sql")
        );
        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            try {
                return Files.readString(candidate);
            } catch (IOException exception) {
                throw new IllegalStateException("Failed to read canonical stock DDL: " + candidate, exception);
            }
        }
        throw new IllegalStateException("Canonical stock DDL was not found from " + candidates);
    }

    static String extractCreateTable(String canonicalDdl, String tableName) {
        Pattern pattern = Pattern.compile(
                "(?ms)^CREATE TABLE IF NOT EXISTS\\s+"
                        + Pattern.quote(tableName)
                        + "\\s*\\(.*?^\\);\\s*$"
        );
        Matcher matcher = pattern.matcher(canonicalDdl);
        if (!matcher.find()) {
            throw new IllegalStateException("Canonical CREATE TABLE was not found: " + tableName);
        }
        return matcher.group();
    }

    private void seedReferenceData(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.update(
                """
                insert into stock_simulation_clock(
                    clock_id, base_simulation_date, real_seconds_per_simulation_day,
                    accumulated_real_seconds, running, last_started_at,
                    last_heartbeat_at, timezone, created_at, updated_at
                ) values ('DEFAULT', date '2028-02-01', 43200, 18000, false,
                          null, null, 'Asia/Seoul', ?, ?)
                """,
                NOW,
                NOW
        );
        for (String symbol : SYMBOLS) {
            jdbcTemplate.update(
                    """
                    insert into stock_price(
                        symbol, current_price, previous_close, price_time, provider
                    ) values (?, ?, ?, ?, 'MYSQL_SCALE_TEST')
                    """,
                    symbol,
                    HOLDING_VALUE,
                    HOLDING_VALUE,
                    NOW
            );
        }
        for (String profileType : PROFILE_TYPES) {
            jdbcTemplate.update(
                    """
                    insert into stock_auto_profile_cohort(
                        profile_type, represented_population_count,
                        execution_account_count, target_aum,
                        target_partition_count, attention_scale, policy_version,
                        enabled, updated_at
                    ) values (?, 100, 1, 0, ?, 100.0, 1, true, ?)
                    """,
                    profileType,
                    1,
                    NOW
            );
            for (String symbol : SYMBOLS) {
                jdbcTemplate.update(
                        """
                        insert into stock_auto_profile_symbol_config(
                            profile_type, symbol, enabled, intensity, updated_at
                        ) values (?, ?, true, 5, ?)
                        """,
                        profileType,
                        symbol,
                        NOW
                );
            }
        }
    }

    private void seedAccounts(JdbcTemplate jdbcTemplate, int firstAccountId, int lastAccountId) {
        for (int start = firstAccountId; start <= lastAccountId; start += JDBC_BATCH_SIZE) {
            int end = Math.min(lastAccountId, start + JDBC_BATCH_SIZE - 1);
            List<Integer> accountIds = integerRange(start, end);
            jdbcTemplate.batchUpdate(
                    """
                    insert into stock_account(
                        id, user_key, status, participant_category,
                        self_trade_group_id, cash_balance, created_at, updated_at
                    ) values (?, ?, 'ACTIVE', 'AUTO_PARTICIPANT', ?, ?, ?, ?)
                    """,
                    batch(accountIds, (statement, accountId) -> {
                        statement.setLong(1, accountId);
                        statement.setString(2, userKey(accountId));
                        statement.setString(3, "AUTO:" + userKey(accountId));
                        statement.setBigDecimal(4, ACCOUNT_CASH);
                        statement.setTimestamp(5, Timestamp.valueOf(NOW.minusDays(1)));
                        statement.setTimestamp(6, Timestamp.valueOf(NOW.minusDays(1)));
                    })
            );
            jdbcTemplate.batchUpdate(
                    """
                    insert into stock_auto_participant(
                        user_key, display_name, enabled, profile_type, behavior_seed,
                        created_at, updated_at, withdrawn_at
                    ) values (?, ?, true, ?, ?, ?, ?, null)
                    """,
                    batch(accountIds, (statement, accountId) -> {
                        statement.setString(1, userKey(accountId));
                        statement.setString(2, "자동참여자 " + accountId);
                        statement.setString(3, profileType(accountId));
                        statement.setLong(4, accountId);
                        statement.setTimestamp(5, Timestamp.valueOf(NOW.minusDays(1)));
                        statement.setTimestamp(6, Timestamp.valueOf(NOW.minusDays(1)));
                    })
            );
            jdbcTemplate.batchUpdate(
                    """
                    insert into stock_holding(
                        account_id, symbol, quantity, reserved_quantity,
                        average_price, updated_at
                    ) values (?, ?, 1, 0, ?, ?)
                    """,
                    batch(accountIds, (statement, accountId) -> {
                        statement.setLong(1, accountId);
                        statement.setString(2, SYMBOLS.get(Math.floorMod(accountId - 1, SYMBOLS.size())));
                        statement.setBigDecimal(3, HOLDING_VALUE);
                        statement.setTimestamp(4, Timestamp.valueOf(NOW.minusDays(1)));
                    })
            );
            jdbcTemplate.batchUpdate(
                    """
                    insert into stock_account_cash_flow(
                        account_id, flow_type, amount, reason, created_by,
                        effective_business_date, created_at
                    ) values (?, 'DEPOSIT', ?, 'OPENING_GRANT',
                              'mysql-scale-test', ?, ?)
                    """,
                    batch(accountIds, (statement, accountId) -> {
                        statement.setLong(1, accountId);
                        statement.setBigDecimal(2, ACCOUNT_AUM);
                        statement.setObject(3, NOW.toLocalDate());
                        statement.setTimestamp(4, Timestamp.valueOf(NOW.minusDays(1)));
                    })
            );
            jdbcTemplate.batchUpdate(
                    """
                    insert into stock_execution_account_day_summary(
                        simulation_trade_date, account_id, execution_count,
                        buy_quantity, sell_quantity, gross_amount,
                        buy_gross_amount, sell_gross_amount,
                        buy_net_amount, sell_net_amount, fee_amount, tax_amount,
                        realized_profit, last_executed_at, updated_at
                    ) values (?, ?, 1, 1, 0, ?, ?, 0, ?, 0, 0, 0, 0, ?, ?)
                    """,
                    batch(accountIds, (statement, accountId) -> {
                        statement.setObject(1, NOW.toLocalDate());
                        statement.setLong(2, accountId);
                        statement.setBigDecimal(3, HOLDING_VALUE);
                        statement.setBigDecimal(4, HOLDING_VALUE);
                        statement.setBigDecimal(5, HOLDING_VALUE);
                        statement.setTimestamp(6, Timestamp.valueOf(NOW.minusMinutes(1)));
                        statement.setTimestamp(7, Timestamp.valueOf(NOW));
                    })
            );
        }
    }

    private void refreshCohortTargets(
            JdbcTemplate jdbcTemplate,
            int targetAccountCount
    ) {
        int attentionScale = 150_000 / targetAccountCount;
        jdbcTemplate.update("""
                update stock_auto_profile_cohort cohort
                   join (
                       select profile_type, count(*) as account_count
                         from stock_auto_participant
                        group by profile_type
                   ) actual on actual.profile_type = cohort.profile_type
                   set cohort.represented_population_count = actual.account_count * ?,
                       cohort.execution_account_count = actual.account_count,
                       cohort.target_aum = actual.account_count * ?,
                       cohort.target_partition_count = least(
                           case
                             when cohort.profile_type in (
                               'SCALPER','DAY_TRADER','NOISE_TRADER','MOMENTUM_FOLLOWER',
                               'FOMO_BUYER','PANIC_SELLER'
                             ) then 64
                             when cohort.profile_type in (
                               'SWING_TRADER','NEWS_REACTIVE','HERD_FOLLOWER','OVERCONFIDENT',
                               'CONTRARIAN','STOP_LOSS_TRADER','DIP_BUYER','PROFIT_LOCKER'
                             ) then 32
                             else 16
                           end,
                           greatest(1, ceil(actual.account_count / case
                             when cohort.profile_type in (
                               'SCALPER','DAY_TRADER','NOISE_TRADER','MOMENTUM_FOLLOWER',
                               'FOMO_BUYER','PANIC_SELLER'
                             ) then 512.0
                             when cohort.profile_type in (
                               'SWING_TRADER','NEWS_REACTIVE','HERD_FOLLOWER','OVERCONFIDENT',
                               'CONTRARIAN','STOP_LOSS_TRADER','DIP_BUYER','PROFIT_LOCKER'
                             ) then 768.0
                             else 1024.0
                           end))
                       ),
                       cohort.attention_scale = ?,
                       cohort.updated_at = ?
                """, attentionScale, ACCOUNT_AUM, attentionScale, NOW);
    }

    private BatchPreparedStatementSetter batch(
            List<Integer> values,
            SqlBatchBinder binder
    ) {
        return new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement statement, int index) throws java.sql.SQLException {
                binder.bind(statement, values.get(index));
            }

            @Override
            public int getBatchSize() {
                return values.size();
            }
        };
    }

    private long p99Millis(int repetitions, Supplier<?> action) {
        action.get();
        List<Long> samples = new ArrayList<>(repetitions);
        for (int index = 0; index < repetitions; index++) {
            long startedNanos = System.nanoTime();
            action.get();
            samples.add((System.nanoTime() - startedNanos) / 1_000_000L);
        }
        samples.sort(Long::compareTo);
        int percentileIndex = Math.min(
                samples.size() - 1,
                Math.max(0, (int) Math.ceil(samples.size() * 0.99) - 1)
        );
        return samples.get(percentileIndex);
    }

    private List<Integer> configuredAccountCounts() {
        String configured = System.getProperty(
                "stock.mysql.scale.account-counts",
                "150000"
        );
        List<Integer> counts = Arrays.stream(configured.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(Integer::parseInt)
                .sorted()
                .distinct()
                .toList();
        if (counts.isEmpty()
                || counts.stream().anyMatch(count -> count <= 0
                || count > 150_000
                || 150_000 % count != 0)) {
            throw new IllegalArgumentException(
                    "stock.mysql.scale.account-counts must contain positive divisors of 150000"
            );
        }
        return counts;
    }

    private long queryMaxMillis() {
        return Long.getLong("stock.mysql.scale.query-max-millis", 5_000L);
    }

    private long fullProfileOverviewMaxMillis() {
        return Long.getLong("stock.mysql.scale.full-profile-overview-max-millis", 30_000L);
    }

    private long schemaSizeBytes(JdbcTemplate jdbcTemplate) {
        return requiredLong(jdbcTemplate, """
                select coalesce(sum(data_length + index_length), 0)
                  from information_schema.tables
                 where table_schema = database()
                """);
    }

    private long requiredLong(JdbcTemplate jdbcTemplate, String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        if (value == null) {
            throw new IllegalStateException("Required scale-test value was null");
        }
        return value;
    }

    private void printResult(
            JdbcTemplate jdbcTemplate,
            int accountCount,
            long profileOverviewP99Millis,
            long fullProfileOverviewP99Millis,
            long schemaBytes
    ) {
        System.out.printf(Locale.ROOT, """
                MYSQL_SCALE_RESULT {"module":"stock-back-service","accounts":%d,"profiles":%d,"profileCohortP99Ms":%d,"fullProfileOverviewP99Ms":%d,"schemaBytes":%d,"innodbBufferPoolBytes":%d,"maxConnections":%d}%n
                """,
                accountCount,
                PROFILE_TYPES.size(),
                profileOverviewP99Millis,
                fullProfileOverviewP99Millis,
                schemaBytes,
                requiredLong(jdbcTemplate, "select @@innodb_buffer_pool_size"),
                requiredLong(jdbcTemplate, "select @@max_connections")
        );
    }

    private String profileType(int accountId) {
        return PROFILE_TYPES.get(Math.floorMod(accountId - 1, PROFILE_TYPES.size()));
    }

    private String userKey(int accountId) {
        return "stock-auto-scale-%06d".formatted(accountId);
    }

    private List<Integer> integerRange(int first, int last) {
        List<Integer> values = new ArrayList<>(last - first + 1);
        for (int value = first; value <= last; value++) {
            values.add(value);
        }
        return values;
    }

    @FunctionalInterface
    private interface SqlBatchBinder {
        void bind(PreparedStatement statement, int accountId) throws java.sql.SQLException;
    }
}

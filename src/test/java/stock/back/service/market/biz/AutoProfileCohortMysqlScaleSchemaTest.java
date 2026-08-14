package stock.back.service.market.biz;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AutoProfileCohortMysqlScaleSchemaTest {

    @Test
    void canonicalSchema_allScaleTables_areExtractable() {
        String canonicalDdl = AutoProfileCohortMysqlScaleTest.readCanonicalDdl();

        boolean allTablesExtractable = AutoProfileCohortMysqlScaleTest.REQUIRED_CANONICAL_TABLES.stream()
                .map(tableName -> AutoProfileCohortMysqlScaleTest.extractCreateTable(canonicalDdl, tableName))
                .allMatch(createTable -> createTable.startsWith("CREATE TABLE IF NOT EXISTS"));

        assertThat(allTablesExtractable).isTrue();
    }
}

package com.thirdprd.payment.config.datasource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;

class FlywaySchemaValidationTest {

    static {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @Test
    void mysqlHistorianMigrationsApplyCleanly() {
        DataSource mysqlDs = new DriverManagerDataSource(
                "jdbc:h2:mem:flyway_mysql_check;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "sa",
                ""
        );

        Flyway flyway = Flyway.configure()
                .dataSource(mysqlDs)
                .locations("classpath:db/migration/mysql")
                .load();

        MigrateResult result = flyway.migrate();
        assertTrue(result.success, "MySQL historian Flyway migrations must succeed");
        assertEquals(1, result.migrationsExecuted);
    }

    @Test
    void postgresFlywayMigrationsHaveUniqueSequentialVersionsAndNoLegacyRootDuplicates() throws Exception {
        DataSource pgDs = new DriverManagerDataSource(
                "jdbc:h2:mem:flyway_pg_check;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "sa",
                ""
        );

        Flyway flyway = Flyway.configure()
                .dataSource(pgDs)
                .locations("classpath:db/migration/postgres")
                .validateMigrationNaming(true)
                .load();

        MigrationInfo[] migrations = flyway.info().all();
        assertEquals(20, migrations.length, "Expected 20 sequential PostgreSQL migrations (V1, V1_1, V2..V19)");

        Set<String> seenVersions = new HashSet<>();
        for (MigrationInfo info : migrations) {
            assertNotNull(info.getVersion(), "Every migration must have a version");
            assertTrue(seenVersions.add(info.getVersion().getVersion()),
                    "Duplicate migration version detected: " + info.getVersion().getVersion());
        }

        // Verify legacy un-namespaced root migrations are gone
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] rootSqls = resolver.getResources("classpath*:db/migration/*.sql");
        assertEquals(0, rootSqls.length, "Root db/migration/*.sql duplicates must be removed");

        // Verify key domain tables exist across postgres migrations
        Resource[] pgResources = resolver.getResources("classpath*:db/migration/postgres/*.sql");
        StringBuilder combinedSql = new StringBuilder();
        for (Resource res : pgResources) {
            combinedSql.append(res.getContentAsString(StandardCharsets.UTF_8)).append('\n');
        }
        String allSqlLower = combinedSql.toString().toLowerCase();
        List<String> expectedTables = Arrays.asList(
                "merchants", "orders", "payments", "refunds", "ledger_entries",
                "outbox_events", "webhook_deliveries", "payment_links",
                "merchant_netbanking_banks", "merchant_team_members",
                "settlements", "settlement_items", "disputes"
        );
        for (String table : expectedTables) {
            assertTrue(allSqlLower.contains("create table if not exists " + table)
                            || allSqlLower.contains("create table " + table),
                    "Missing CREATE TABLE DDL for core entity table: " + table);
        }
        assertTrue(allSqlLower.contains("google_sub"), "Customer Google auth columns must exist in migrations");
    }
}

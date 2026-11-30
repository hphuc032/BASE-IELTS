package com.baseielts.platform.content;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_EXERCISE_MIGRATION", matches = "fresh|upgrade")
class ExerciseFixtureMigrationTest {
    @Test
    void validatesFreshOrAcceptedUpgradeAndNoOpRerun() throws SQLException {
        String database = System.getenv("BASE_TEST_STAFF_DB");
        String password = System.getenv("BASE_TEST_STAFF_MIGRATION_PASSWORD");
        assertTrue(database != null && database.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/staff_exercise_(fresh|upgrade)_[a-f0-9]{32}"));
        try (var connection = DriverManager.getConnection(database, "base_ielts_migration", password);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SHOW server_version_num")) {
            assertTrue(rows.next());
            assertEquals("170012", rows.getString(1));
        }

        boolean upgrade = "upgrade".equals(System.getenv("BASE_TEST_EXERCISE_MIGRATION"));
        var configuration = Flyway.configure().dataSource(database, "base_ielts_migration", password)
            .defaultSchema("identity").initSql("SET ROLE identity_migration_owner");
        if (upgrade) {
            var accepted = configuration.target("17.3").load();
            assertEquals(20, accepted.migrate().migrationsExecuted);
            accepted.validate();
        }

        var latest = configuration.target("22").load();
        assertEquals(upgrade ? 3 : 23, latest.migrate().migrationsExecuted);
        latest.validate();
        assertEquals(0, latest.migrate().migrationsExecuted);
        var applied = Arrays.stream(latest.info().applied()).filter(migration -> migration.getVersion() != null).toList();
        assertEquals(List.of("16", "17", "17.1", "17.2", "17.3", "20", "21", "22"),
            applied.subList(15, applied.size()).stream().map(migration -> migration.getVersion().getVersion()).toList());
        assertEquals(List.of(957144442, -1839450935, -849333919, 596848059, -574889560,
                -2093780442, 1011605651, -1743238524),
            applied.subList(15, applied.size()).stream().map(migration -> migration.getChecksum()).toList());
    }
}

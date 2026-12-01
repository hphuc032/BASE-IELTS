package com.baseielts.platform.content.publicprojection.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_MIGRATION_PASSWORD", matches = ".+")
class PublicProjectionDbMigrationTest {
    private static final String V24 = "V24__public_projection_contract.sql";
    private static final List<String> VERSIONS = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10",
        "11", "12", "13", "14", "15", "16", "17", "17.1", "17.2", "17.3", "20", "21", "22", "23", "24");
    private final String url = System.getenv("BASE_TEST_M25_PUBLIC_URL");
    private final String mode = System.getenv("BASE_TEST_M25_PUBLIC_MODE");

    @Test
    void v24InstallsWithNormalFlywayRoleAndRollsBackFailedUpgrade(@TempDir Path fault) throws Exception {
        assertTrue("fresh".equals(mode) || "upgrade".equals(mode));
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/m25_public_" + mode + "_[a-f0-9]{32}"));
        try (var owner = owner()) {
            assertEquals("170012", scalar(owner, "show server_version_num"));
            assertEquals("false", scalar(owner, "select rolcreaterole::text from pg_roles where rolname='base_ielts_migration'"));
        }
        boolean upgrade = "upgrade".equals(mode);
        if (upgrade) {
            assertEquals(24, configure().target("23").load().migrate().migrationsExecuted);
            try (var owner = owner(); var statement = owner.createStatement()) {
                String seed = Files.readString(Path.of(System.getenv("BASE_TEST_M25_DATA_FILE")), StandardCharsets.UTF_8);
                statement.execute(seed);
                assertEquals("8", scalar(owner, "select count(*)::text from content_reading.passages where slug like 'm25-%'"));
            }

            var migrations = Path.of(System.getenv("BASE_TEST_M25_MIGRATION_DIR"));
            try (var history = Files.list(migrations)) {
                for (var source : history.filter(p -> p.getFileName().toString().endsWith(".sql")).toList()) {
                    Path target = fault.resolve(source.getFileName());
                    if (V24.equals(source.getFileName().toString())) {
                        Files.writeString(target, Files.readString(source, StandardCharsets.UTF_8)
                            + "\nSELECT 1 / 0;\n", StandardCharsets.UTF_8);
                    } else {
                        Files.copy(source, target);
                    }
                }
            }
            var failed = assertThrows(FlywayException.class,
                () -> configure().locations("filesystem:" + fault.toAbsolutePath()).load().migrate());
            assertTrue(failed.getMessage().contains("22012"), failed::getMessage);
            try (var owner = owner()) {
                assertEquals("true", scalar(owner, "select (to_regnamespace('public_projection') is null)::text"));
                assertEquals("0", scalar(owner, "select count(*)::text from identity.flyway_schema_history where version='24'"));
            }
        }

        var flyway = configure().load();
        assertEquals(upgrade ? 1 : 25, flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        var applied = Arrays.stream(flyway.info().applied()).filter(row -> row.getVersion() != null).toList();
        assertEquals(VERSIONS, applied.stream().map(row -> row.getVersion().getVersion()).toList());
        assertEquals(957144442, applied.get(15).getChecksum());
        assertEquals(-574889560, applied.get(19).getChecksum());
        assertEquals(-2017238199, applied.get(23).getChecksum());
        assertEquals(V24, applied.getLast().getScript());
        System.out.printf("M25 Flyway %s V24 checksum=%d validate=true rerun=0%n", mode, applied.getLast().getChecksum());

        try (var owner = owner()) {
            assertEquals("false", scalar(owner, "select has_schema_privilege('content_public_reader','public_projection','usage')::text"));
            if (upgrade) {
                assertEquals("8", scalar(owner, "select count(*)::text from content_reading.passages where slug like 'm25-%'"));
                assertEquals("4", scalar(owner, "select count(*)::text from content_reading.translations"));
                assertEquals("1", scalar(owner, "select count(*)::text from content_reading.marking"));
                assertEquals("1", scalar(owner, "select count(*)::text from content_reading.evidence"));
            }
        }
    }

    private org.flywaydb.core.api.configuration.FluentConfiguration configure() {
        return Flyway.configure()
            .dataSource(url, "base_ielts_migration", System.getenv("BASE_TEST_M25_MIGRATION_PASSWORD"))
            .defaultSchema("identity").initSql("set role identity_migration_owner");
    }

    private Connection owner() throws Exception {
        return DriverManager.getConnection(url, "postgres", System.getenv("BASE_TEST_M25_OWNER_PASSWORD"));
    }

    private static String scalar(Connection database, String sql) throws Exception {
        try (var query = database.createStatement(); var rows = query.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }
}

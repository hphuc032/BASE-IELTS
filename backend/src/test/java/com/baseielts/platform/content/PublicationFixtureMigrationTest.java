package com.baseielts.platform.content;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M24_PUBLICATION_INSTALLED", matches = "fresh|upgrade")
class PublicationFixtureMigrationTest {
    private static final List<String> BASELINE_VERSIONS = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9",
        "10", "11", "12", "13", "14", "15", "16", "17", "17.1", "17.2", "17.3", "20", "21", "22");
    private static final List<Integer> BASELINE_CHECKSUMS = List.of(163797691, -1732981579, 1993754834, -1801631601,
        -1279815290, -886709519, -1783085774, -570006040, -284914247, -450877184, 2147179451, -616686050,
        -1101706893, -542092545, -570604612, 957144442, -1839450935, -849333919, 596848059, -574889560,
        -2093780442, 1011605651, -1743238524);

    @Test
    void validatesFreshOrV22UpgradeThroughV23AndRepeatsWithNoChanges() throws Exception {
        String database = System.getenv("BASE_TEST_STAFF_DB");
        String password = System.getenv("BASE_TEST_STAFF_MIGRATION_PASSWORD");
        assertTrue(database != null && database.matches(
            "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/staff_exercise_(fresh|upgrade)_[a-f0-9]{32}"));
        String login = "base_ielts_migration";
        try (var connection = DriverManager.getConnection(database, login, password);
             var statement = connection.createStatement();
             var server = statement.executeQuery("show server_version_num")) {
            assertTrue(server.next());
            assertEquals("170012", server.getString(1));
        }

        var config = Flyway.configure().dataSource(database, login, password)
            .defaultSchema("identity").initSql("set role identity_migration_owner");
        boolean upgrade = "upgrade".equals(System.getenv("BASE_TEST_M24_PUBLICATION_INSTALLED"));
        boolean verifyRetained = upgrade && "true".equals(System.getenv("BASE_TEST_M24_RETAINED_UPGRADE"));
        RetainedSnapshot retained = null;
        if (upgrade) {
            var v22 = config.target("22").load();
            assertEquals(23, v22.migrate().migrationsExecuted);
            v22.validate();
            assertEquals(0, v22.migrate().migrationsExecuted);
            if (verifyRetained) {
                try (var db = owner(database); var statement = db.createStatement();
                     var seed = PublicationFixtureMigrationTest.class.getResourceAsStream("/publication-v22-upgrade-seed.sql")) {
                    assertNotNull(seed);
                    statement.execute(new String(seed.readAllBytes(), StandardCharsets.UTF_8));
                    retained = retained(db);
                }
            }
        }
        var v23 = config.target("23").load();
        assertEquals(upgrade ? 1 : 24, v23.migrate().migrationsExecuted);
        v23.validate();
        assertEquals(0, v23.migrate().migrationsExecuted);

        var applied = Arrays.stream(v23.info().applied()).filter(migration -> migration.getVersion() != null).toList();
        assertEquals(24, applied.size());
        assertEquals(BASELINE_VERSIONS, applied.subList(0, 23).stream().map(m -> m.getVersion().getVersion()).toList());
        assertEquals(BASELINE_CHECKSUMS, applied.subList(0, 23).stream().map(m -> m.getChecksum()).toList());
        assertEquals("23", applied.getLast().getVersion().getVersion());
        assertEquals("V23__content_publication.sql", applied.getLast().getScript());
        assertEquals(publicationChecksum(), applied.getLast().getChecksum());
        System.out.println("Applied V23 Flyway checksum " + applied.getLast().getChecksum());
        if (verifyRetained) {
            try (var db = owner(database)) {
                assertEquals(retained, retained(db));
                assertEquals("0", scalar(db, "select count(*)::text from content_publication.receipts"));
                System.out.println("Verified retained V22 typed audit, frozen Passage pointer and exact Evidence after V23");
            }
        }
    }

    private static Connection owner(String database) throws SQLException {
        return DriverManager.getConnection(database, "postgres", System.getenv("BASE_TEST_STAFF_OWNER_PASSWORD"));
    }

    private static RetainedSnapshot retained(Connection database) throws SQLException {
        assertEquals("4", scalar(database, "select count(*)::text from content_catalog.content_audit_events"));
        assertEquals("1", scalar(database, "select count(*)::text from content_reading.evidence"));
        return new RetainedSnapshot(
            scalar(database, """
                select jsonb_agg(to_jsonb(audit) - 'publication_operation_id' order by entity_kind)::text
                from content_catalog.content_audit_events audit
                """),
            scalar(database, "select to_jsonb(evidence)::text from content_reading.evidence evidence"),
            scalar(database, "select current_version_id::text from content_reading.passages where slug='m24-retained-passage'"));
    }

    private static String scalar(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement(); var result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    private record RetainedSnapshot(String audit, String evidence, String currentPassageEdition) {}

    private static int publicationChecksum() throws Exception {
        var input = PublicationFixtureMigrationTest.class.getResourceAsStream("/db/migration/V23__content_publication.sql");
        assertNotNull(input);
        var crc = new CRC32();
        try (var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                crc.update(line.getBytes(StandardCharsets.UTF_8));
            }
        }
        return (int) crc.getValue();
    }
}

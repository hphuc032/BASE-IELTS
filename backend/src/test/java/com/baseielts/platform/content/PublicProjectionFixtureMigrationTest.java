package com.baseielts.platform.content;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_PUBLIC_MODE", matches = "fresh|upgrade")
class PublicProjectionFixtureMigrationTest {
    private static final String V24 = "V24__public_projection_contract.sql";
    private static final List<String> VERSIONS = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10",
        "11", "12", "13", "14", "15", "16", "17", "17.1", "17.2", "17.3", "20", "21", "22", "23", "24");
    private static final List<Integer> ACCEPTED = List.of(163797691, -1732981579, 1993754834, -1801631601,
        -1279815290, -886709519, -1783085774, -570006040, -284914247, -450877184, 2147179451, -616686050,
        -1101706893, -542092545, -570604612, 957144442, -1839450935, -849333919, 596848059, -574889560,
        -2093780442, 1011605651, -1743238524, -2017238199);

    @Test
    void validatesFreshOrPopulatedV23UpgradeAndRerunsWithoutChanges() throws Exception {
        String url = System.getenv("BASE_TEST_M25_PUBLIC_URL");
        String mode = System.getenv("BASE_TEST_M25_PUBLIC_MODE");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]{1,5}/m25_public_" + mode + "_[a-f0-9]{32}"));
        boolean upgrade = "upgrade".equals(mode);
        var config = Flyway.configure()
            .dataSource(url, "base_ielts_migration", System.getenv("BASE_TEST_M25_MIGRATION_PASSWORD"))
            .defaultSchema("identity").initSql("set role identity_migration_owner");
        try (var owner = DriverManager.getConnection(url, "postgres", System.getenv("BASE_TEST_M25_OWNER_PASSWORD"));
             var statement = owner.createStatement()) {
            try (var server = statement.executeQuery("show server_version_num")) {
                assertTrue(server.next());
                assertEquals("170012", server.getString(1));
            }

            String retained = null;
            if (upgrade) {
                var v23 = config.target("23").load();
                assertEquals(24, v23.migrate().migrationsExecuted);
                v23.validate();
                try (var seed = Objects.requireNonNull(getClass().getResourceAsStream("/publication-v22-upgrade-seed.sql"))) {
                    statement.execute(new String(seed.readAllBytes(), StandardCharsets.UTF_8));
                }
                retained = snapshot(statement);
            }
            var v24 = config.target("24").load();
            assertEquals(upgrade ? 1 : 25, v24.migrate().migrationsExecuted);
            v24.validate();
            assertEquals(0, v24.migrate().migrationsExecuted);
            var applied = Arrays.stream(v24.info().applied()).filter(migration -> migration.getVersion() != null).toList();
            assertEquals(VERSIONS, applied.stream().map(m -> m.getVersion().getVersion()).toList());
            assertEquals(ACCEPTED, applied.subList(0, 24).stream().map(m -> m.getChecksum()).toList());
            assertEquals(V24, applied.getLast().getScript());
            assertEquals(checksum(), applied.getLast().getChecksum());
            System.out.println("Applied V24 Flyway checksum " + applied.getLast().getChecksum());
            if (upgrade) {
                assertEquals(retained, snapshot(statement));
                System.out.println("Verified populated V23 upgrade preserved Passage pointer, typed audit and Evidence");
            }
        }
    }

    private static String snapshot(java.sql.Statement statement) throws Exception {
        try (var result = statement.executeQuery("""
            select jsonb_build_array(
                (select jsonb_agg(a order by a.event_id) from content_catalog.content_audit_events a),
                (select jsonb_agg(e order by e.question_id) from content_reading.evidence e),
                (select jsonb_agg(p order by p.id) from content_reading.passages p))::text
            """)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    private static int checksum() throws Exception {
        var crc = new CRC32();
        try (var input = Objects.requireNonNull(PublicProjectionFixtureMigrationTest.class.getResourceAsStream("/db/migration/" + V24));
             var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                crc.update(line.getBytes(StandardCharsets.UTF_8));
            }
        }
        return (int) crc.getValue();
    }
}

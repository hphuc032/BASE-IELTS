package com.baseielts.platform.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.PGConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M24_PUBLICATION_HTTP", matches = "true")
class PublicationDatabaseContentionPostgresTest {
    private static final int SECURITY_REVISION = 3;

    @Test
    void publicationSerializesItsRootWithPublishArchiveAndWithdrawal() throws Exception {
        var fixture = fixture();
        var first = fixture.publisher();
        var second = fixture.publisher();
        for (Action action : Action.values()) {
            var draft = fixture.draft(first);
            UUID operation = UUID.randomUUID();
            UUID contenderOperation = UUID.randomUUID();
            try (var leader = fixture.writer(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                int holder = leader.unwrap(PGConnection.class).getBackendPID();
                publish(leader, draft, operation, first);
                assertEquals(0, fixture.receipts(operation));
                assertEquals("DRAFT", fixture.owner().queryForObject(
                    "select state::text from content_reading.passage_versions where id=?", String.class, draft.edition()));
                var waitingPid = new CompletableFuture<Integer>();
                var competitor = workers.submit(() -> compete(fixture, draft, second, contenderOperation, action, waitingPid));
                try {
                    assertBlocked(fixture.owner(), waitingPid.get(2, TimeUnit.SECONDS), holder, action);
                    assertFalse(competitor.isDone());
                    leader.commit();
                    assertEquals(action == Action.PUBLISH ? "RD014" : "COMMITTED", competitor.get(3, TimeUnit.SECONDS));
                } finally {
                    leader.rollback();
                }
            }
            assertEquals(1, fixture.receipts(operation));
            assertEquals(0, fixture.receipts(contenderOperation));
            assertEquals("FROZEN", fixture.owner().queryForObject(
                "select state::text from content_reading.passage_versions where id=?", String.class, draft.edition()));
            assertEquals(1, fixture.audit(draft, "PUBLISH"));
            if (action == Action.PUBLISH) {
                assertEquals(draft.edition(), fixture.pointer(draft));
            } else {
                assertNull(fixture.pointer(draft));
                assertEquals(1, fixture.audit(draft, action.name()));
            }
            assertEquals(action == Action.ARCHIVE, fixture.owner().queryForObject(
                "select archived_at is not null from content_reading.passages where id=?", Boolean.class, draft.root()));
        }
    }

    @Test
    void independentRootCommitsWhileTheOtherRootStillHasAnActivePublication() throws Exception {
        var fixture = fixture();
        var first = fixture.publisher();
        var second = fixture.publisher();
        var firstDraft = fixture.draft(first);
        var secondDraft = fixture.draft(second);
        UUID firstOperation = UUID.randomUUID();
        UUID secondOperation = UUID.randomUUID();
        try (var leader = fixture.writer(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            publish(leader, firstDraft, firstOperation, first);
            var independent = workers.submit(() -> compete(fixture, secondDraft, second, secondOperation, Action.PUBLISH,
                new CompletableFuture<>()));
            assertEquals("COMMITTED", independent.get(3, TimeUnit.SECONDS));
            assertEquals(1, fixture.receipts(secondOperation));
            assertEquals(0, fixture.receipts(firstOperation));
            leader.commit();
        }
        assertEquals(1, fixture.receipts(firstOperation));
        assertEquals(firstDraft.edition(), fixture.pointer(firstDraft));
        assertEquals(secondDraft.edition(), fixture.pointer(secondDraft));
    }

    private static void assertBlocked(JdbcTemplate owner, int waiter, int holder, Action action) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(650);
        while (System.nanoTime() < until) {
            if (Boolean.TRUE.equals(owner.queryForObject("select ? = any(pg_blocking_pids(?))",
                Boolean.class, holder, waiter))) {
                System.out.printf("M2.4 contention %s observed exact PostgreSQL blocker %d waiting on %d%n",
                    action, waiter, holder);
                return;
            }
            Thread.sleep(3);
        }
        throw new AssertionError("No row lock was observed for " + action);
    }

    private static String compete(Fixture fixture, Draft draft, UUID actor, UUID operation, Action action,
                                  CompletableFuture<Integer> pid) throws SQLException {
        try (var connection = fixture.writer()) {
            pid.complete(connection.unwrap(PGConnection.class).getBackendPID());
            try {
                switch (action) {
                    case PUBLISH -> publish(connection, draft, operation, actor);
                    case ARCHIVE -> execute(connection, "select content_publisher.archive('PASSAGE',?,?,?,?)",
                        draft.root(), draft.edition(), actor, SECURITY_REVISION);
                    case WITHDRAW -> execute(connection, "select content_publisher.withdraw('PASSAGE',?,?,?,?)",
                        draft.root(), draft.edition(), actor, SECURITY_REVISION);
                }
                connection.commit();
                return "COMMITTED";
            } catch (SQLException failed) {
                connection.rollback();
                return failed.getSQLState();
            }
        }
    }

    private static void publish(Connection connection, Draft draft, UUID operation, UUID actor) throws SQLException {
        execute(connection, "select content_publisher.publish('PASSAGE',?,?,1,?,'[]',?,?)",
            draft.root(), draft.edition(), operation, actor, SECURITY_REVISION);
    }

    private static void execute(Connection connection, String sql, Object... inputs) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < inputs.length; i++) {
                statement.setObject(i + 1, inputs[i]);
            }
            statement.execute();
        }
    }

    private static Fixture fixture() {
        String url = System.getenv("BASE_TEST_STAFF_DB");
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/staff_exercise_(fresh|upgrade)_[a-f0-9]{32}"));
        var source = new DriverManagerDataSource(url, "postgres", System.getenv("BASE_TEST_STAFF_OWNER_PASSWORD"));
        var owner = new JdbcTemplate(source);
        assertEquals("170012", owner.queryForObject("show server_version_num", String.class));
        String receiptTable = Boolean.TRUE.equals(owner.queryForObject(
            "select to_regclass('content_publication.receipts') is not null", Boolean.class))
            ? "content_publication.receipts" : "publication_fixture.receipts";
        return new Fixture(url, owner, receiptTable);
    }

    private record Draft(UUID root, UUID edition) {}

    private enum Action { PUBLISH, ARCHIVE, WITHDRAW }

    private record Fixture(String url, JdbcTemplate owner, String receiptTable) {
        private Connection writer() throws SQLException {
            var connection = DriverManager.getConnection(url, "content_publisher_writer",
                System.getenv("BASE_TEST_M24_PUBLISHER_PASSWORD"));
            try {
                connection.setAutoCommit(false);
                try (var limits = connection.createStatement()) {
                    limits.execute("set local lock_timeout = '1200ms'");
                }
                return connection;
            } catch (SQLException failed) {
                connection.close();
                throw failed;
            }
        }

        private UUID publisher() {
            UUID actor = UUID.randomUUID();
            UUID grantor = UUID.randomUUID();
            owner.update("""
                insert into identity.users(id,canonical_email,display_name,status,password_hash,verified_at,
                  verification_method,security_revision)
                values (?,?,'Contention Publisher','ACTIVE','synthetic-fence-only',clock_timestamp(),'MAILBOX_TOKEN',?),
                  (?,?,'Contention Grantor','ACTIVE','synthetic-fence-only',clock_timestamp(),'MAILBOX_TOKEN',?)
                """, actor, actor + "@fixture.invalid", SECURITY_REVISION, grantor, grantor + "@fixture.invalid",
                SECURITY_REVISION);
            owner.update("insert into identity.user_roles(user_id,role_id) select ?,id from identity.roles where code='ADMIN'",
                actor);
            owner.update("""
                insert into content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
                values (?,?,'CONTENT_PUBLISH')
                """, actor, grantor);
            return actor;
        }

        private Draft draft(UUID actor) {
            UUID root = owner.queryForObject("insert into content_reading.passages(slug,author_id) values (?,?) returning id",
                UUID.class, "m24-contention-" + UUID.randomUUID(), actor);
            UUID edition = owner.queryForObject("""
                insert into content_reading.passage_versions(passage_id,version_no,title,visibility)
                values (?,1,'Publication contention','PRIVATE') returning id
                """, UUID.class, root);
            owner.update("insert into content_reading.paragraphs(passage_version_id, position, body) values (?,1,'Paragraph')",
                edition);
            return new Draft(root, edition);
        }

        private int receipts(UUID operation) {
            return owner.queryForObject("select count(*)::int from " + receiptTable + " where operation_id=?",
                Integer.class, operation);
        }

        private int audit(Draft draft, String operation) {
            return owner.queryForObject("""
                select count(*)::int from content_catalog.content_audit_events
                where passage_id=? and operation::text=?
                """, Integer.class, draft.root(), operation);
        }

        private UUID pointer(Draft draft) {
            return owner.queryForObject("select current_version_id from content_reading.passages where id=?",
                UUID.class, draft.root());
        }
    }
}

package com.baseielts.platform.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M24_PUBLICATION_HTTP", matches = "true")
class PublicationStaffApiPostgresTest {
    private static final String COLLECTION = "/api/v1/teacher/reading/";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void actualStaffHttpPreservesCommitReplayConcealmentAndWithdrawal() throws Exception {
        String url = System.getenv("BASE_TEST_STAFF_DB");
        assertTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/staff_exercise_(fresh|upgrade)_[a-f0-9]{32}"));
        var owner = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", System.getenv("BASE_TEST_STAFF_OWNER_PASSWORD")));
        assertEquals("170012", owner.queryForObject("show server_version_num", String.class));
        var sessions = new AuthSessions();
        var auth = new StaffAuthentication(sessions, new AuthenticationService(null, null, null, sessions));
        UUID grantor = createAccount(owner);
        var publisherSession = actor(owner, sessions, grantor, true);
        var otherSession = actor(owner, sessions, grantor, true);
        var unprivileged = actor(owner, sessions, grantor, false);
        var target = createDraft(owner, publisherSession.binding().account);
        UUID root = target.root();
        UUID draft = target.edition();

        Class<?> api = Class.forName("com.baseielts.platform.content.publication.PublicationStaffApi");
        Class<?> security = Class.forName("com.baseielts.platform.content.publication.PublicationStaffSecurity");
        Class<?> fallback = Class.forName("com.baseielts.platform.config.SecurityConfiguration");
        try (var reader = pool(url, "content_staff_reader", "BASE_TEST_STAFF_READER_PASSWORD");
             var publisher = pool(url, "content_publisher_writer", "BASE_TEST_M24_PUBLISHER_PASSWORD");
             var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                 .connectTimeout(Duration.ofSeconds(3)).build()) {
            boolean timing = "true".equals(System.getenv("BASE_TEST_M24_PUBLICATION_TIMING"));
            var readerMeter = timing ? new PublicationPo22Benchmark.Meter(reader) : null;
            var publisherMeter = timing ? new PublicationPo22Benchmark.Meter(publisher) : null;
            var watchedReader = new WatchedReader(timing ? readerMeter : reader);
            var readerDb = new StaffAuthentication.Database(StaffAuthentication.Access.READ, watchedReader);
            var watchedPublisher = new WatchedPublisher(timing ? publisherMeter : publisher);
            var publisherDb = new StaffAuthentication.Database(StaffAuthentication.Access.PUBLISH, watchedPublisher);
            var databases = Class.forName(api.getName() + "$Databases")
                .getConstructor(StaffAuthentication.Database.class, StaffAuthentication.Database.class,
                    int.class, int.class, int.class, int.class)
                .newInstance(readerDb, publisherDb, 4, 99, reader.getMaximumPoolSize(), publisher.getMaximumPoolSize());
            try (var app = new SpringApplicationBuilder(HttpFixture.class, api, security, fallback)
                .initializers(context -> {
                    var beans = ((GenericApplicationContext) context).getBeanFactory();
                    beans.registerSingleton("staffAuthentication", auth);
                    beans.registerSingleton("publicationDatabases", databases);
                }).run("--base.publication.enabled=true", "--server.address=127.0.0.1", "--server.port=0",
                    "--spring.main.banner-mode=off")) {
                int port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
                String resource = "http://127.0.0.1:" + port + COLLECTION + root;
                String publish = resource + "/drafts/" + draft + "/publish";
                UUID operation = UUID.randomUUID();
                assertEquals(401, request(client, publish, "POST", null, false, operation, 1, "{}").statusCode());
                assertEquals(403, request(client, publish, "POST", publisherSession, false, operation, 1, "{}").statusCode());
                assertEquals(403, request(client, publish, "POST", unprivileged, true, operation, 1, "{}").statusCode());
                assertEquals(404, request(client, resource + "/drafts/" + UUID.randomUUID() + "/publish", "POST",
                    publisherSession, true, operation, null, "{}").statusCode());
                assertEquals(428, request(client, publish, "POST", publisherSession, true, operation, null, "{}").statusCode());
                assertEquals(412, request(client, publish, "POST", publisherSession, true, operation, 2, "{}").statusCode());
                var overLimit = JSON.createObjectNode();
                var bundle = overLimit.putArray("bundle");
                for (int index = 0; index < 5; index++) {
                    bundle.addObject().put("stableId", UUID.randomUUID().toString())
                        .put("editionId", UUID.randomUUID().toString()).put("expectedRevision", 1);
                }
                assertEquals(400, request(client, publish, "POST", publisherSession, true, operation, 1,
                    overLimit.toString()).statusCode());
                assertEquals(0, successfulAudits(owner, root));
                assertEquals(0, receiptCount(owner, operation));

                var first = request(client, publish, "POST", publisherSession, true, operation, 1, "{}");
                assertEquals(200, first.statusCode(), first.body());
                assertEquals("no-store", first.headers().firstValue("cache-control").orElseThrow());
                JsonNode original = JSON.readTree(first.body());
                assertEquals(operation.toString(), original.at("/data/operationId").asText());
                assertEquals(draft.toString(), original.at("/data/editionId").asText());
                assertFalse(original.at("/data").has("marking"));
                assertEquals(original, JSON.readTree(request(client, publish, "POST", publisherSession,
                    true, operation, 1, "{}").body()));
                assertEquals(409, request(client, publish, "POST", publisherSession, true, operation, 2, "{}").statusCode());

                var inaccessible = request(client, resource + "/publications?operationId=" + operation,
                    "GET", otherSession, false, null, null, null);
                var missing = request(client, resource + "/publications?operationId=" + UUID.randomUUID(),
                    "GET", publisherSession, false, null, null, null);
                assertConcealed(inaccessible, missing);
                var otherRoot = createDraft(owner, publisherSession.binding().account).root();
                for (UUID concealedRoot : List.of(otherRoot, UUID.randomUUID())) {
                    assertConcealed(request(client, "http://127.0.0.1:" + port + COLLECTION + concealedRoot
                        + "/publications?operationId=" + operation, "GET", publisherSession, false, null, null, null), missing);
                }
                assertEquals(401, request(client, resource + "/publications?operationId=" + operation,
                    "GET", null, false, null, null, null).statusCode());
                String withdraw = resource + "/withdraw";
                assertEquals(409, request(client, withdraw, "POST", publisherSession, true, null, null,
                    pointer(null)).statusCode());
                assertEquals(204, request(client, withdraw, "POST", publisherSession, true, null, null,
                    pointer(draft)).statusCode());
                assertEquals(204, request(client, withdraw, "POST", publisherSession, true, null, null,
                    pointer(null)).statusCode());
                var lookup = request(client, resource + "/publications?operationId=" + operation,
                    "GET", publisherSession, false, null, null, null);
                assertEquals(200, lookup.statusCode(), lookup.body());
                assertEquals("COMMITTED", JSON.readTree(lookup.body()).at("/data/outcome").asText());
                assertEquals(original.at("/data"), JSON.readTree(lookup.body()).at("/data/result"));
                var history = request(client, resource + "/publications", "GET", publisherSession, false, null, null, null);
                assertEquals(200, history.statusCode(), history.body());
                assertEquals(draft.toString(), JSON.readTree(history.body()).at("/data/0/editionId").asText());
                assertFalse(JSON.readTree(history.body()).at("/data/0/isCurrent").asBoolean());
                assertEquals("FROZEN", owner.queryForObject(
                    "select state::text from content_reading.passage_versions where id=?", String.class, draft));
                assertEquals(1, owner.queryForObject("""
                    select count(*)::int from content_catalog.content_audit_events
                    where publication_operation_id=? and passage_id=? and operation='PUBLISH'
                    """, Integer.class, operation, root));
                assertEquals(1, owner.queryForObject("""
                    select count(*)::int from content_catalog.content_audit_events
                    where passage_id=? and operation='WITHDRAW'
                    """, Integer.class, root));
                verifyRaces(client, owner, "http://127.0.0.1:" + port, publisherSession, otherSession);
                for (boolean receipt : List.of(false, true)) {
                    verifyReadAndRevoke(client, owner, sessions, grantor, watchedReader, port, receipt, true);
                    verifyReadAndRevoke(client, owner, sessions, grantor, watchedReader, port, receipt, false);
                }
                assertMissingFenceGrantFailsClosed(client, owner, watchedReader, resource + "/publications",
                    publisherSession, draft);
                String base = "http://127.0.0.1:" + port;
                verifyAdmission(client, owner, base, publisher, watchedPublisher, watchedReader, publisherSession,
                    otherSession, true);
                verifyAdmission(client, owner, base, reader, watchedPublisher, watchedReader, publisherSession,
                    otherSession, false);
                verifyExerciseModePins(client, owner, base, publisherSession);
                verifyResponseLoss(client, owner, port, watchedPublisher, publisherSession, true);
                verifyResponseLoss(client, owner, port, watchedPublisher, publisherSession, false);
                verifyMatchingRetry(client, owner, "http://127.0.0.1:" + port, watchedPublisher, publisherSession);
                if (timing) {
                    PublicationPo22Benchmark.run(client, owner, base, publisherSession, otherSession, readerMeter,
                        publisherMeter);
                }
            }
        }
    }




    private record ExerciseMode(String postgresArray, Integer duration) {}

    private static void verifyExerciseModePins(HttpClient client, JdbcTemplate owner, String base,
            AuthSessions.Prepared publisher) throws Exception {
        var passage = createDraft(owner, publisher.binding().account);
        String exercises = "/api/v1/teacher/exercises/";
        var modeFixtures = new java.util.LinkedHashMap<Draft, ExerciseMode>();
        for (var mode : List.of(new ExerciseMode("{LEARNING}", null), new ExerciseMode("{EXAM}", 1),
                new ExerciseMode("{EXAM}", 86400), new ExerciseMode("{LEARNING,EXAM}", 900))) {
            var draft = largeExercise(owner, publisher.binding().account, passage);
            assertEquals(1, owner.update("""
                update content_reading.exercise_versions
                    set available_modes=?::content_reading.exercise_mode[], exam_duration_seconds=? where id=?
                """, mode.postgresArray(), mode.duration(), draft.edition()));
            modeFixtures.put(draft, mode);
        }
        var first = modeFixtures.keySet().iterator().next();
        UUID delayedOperation = UUID.randomUUID();
        var pending = request(client, publishUrl(base, exercises, first), "POST", publisher, true,
            delayedOperation, 1, "{}");
        assertEquals(409, pending.statusCode(), pending.body());
        assertEquals("PASSAGE_EDITION_NOT_FROZEN", JSON.readTree(pending.body()).at("/error/code").asText());
        assertEquals(0, receiptCount(owner, delayedOperation));
        assertEquals("DRAFT", owner.queryForObject(
            "select state::text from content_reading.exercise_versions where id=?", String.class, first.edition()));

        var frozenPassage = request(client, publishUrl(base, COLLECTION, passage), "POST", publisher, true,
            UUID.randomUUID(), 1, "{}");
        assertEquals(200, frozenPassage.statusCode(), frozenPassage.body());
        for (var entry : modeFixtures.entrySet()) {
            var draft = entry.getKey();
            UUID operation = draft.equals(first) ? delayedOperation : UUID.randomUUID();
            var published = request(client, publishUrl(base, exercises, draft), "POST", publisher, true,
                operation, 1, "{}");
            assertEquals(200, published.statusCode(), published.body());
            assertPublicationProjection(JSON.readTree(published.body()).path("data"), draft, operation);
            var lookup = request(client, base + exercises + draft.root() + "/publications?operationId=" + operation,
                "GET", publisher, false, null, null, null);
            assertEquals(ClientOutcome.COMMITTED, clientOutcome(lookup, operation));
            assertPublicationProjection(JSON.readTree(lookup.body()).at("/data/result"), draft, operation);
            var history = request(client, base + exercises + draft.root() + "/publications",
                "GET", publisher, false, null, null, null);
            assertEquals(200, history.statusCode(), history.body());
            var item = JSON.readTree(history.body()).at("/data/0");
            assertEquals(draft.edition().toString(), item.path("editionId").asText());
            assertTrue(item.path("isCurrent").asBoolean());
            assertEquals(Set.of("editionId", "frozenAt", "isCurrent"), fieldNames(item));
            assertEquals(1, owner.queryForObject("""
                select count(*)::int from content_catalog.content_audit_events
                    where exercise_id=? and publication_operation_id=? and operation='PUBLISH'
                """, Integer.class, draft.root(), operation));
        }

        UUID successor = owner.queryForObject("""
            insert into content_reading.passage_versions(passage_id,version_no,title,visibility,base_version_id)
                values (?,2,'Publication successor','PRIVATE',?) returning id
            """, UUID.class, passage.root(), passage.edition());
        owner.update("insert into content_reading.paragraphs(passage_version_id,position,body) values (?,1,'Successor text')",
            successor);
        var advanced = request(client, publishUrl(base, COLLECTION, new Draft(passage.root(), successor)), "POST",
            publisher, true, UUID.randomUUID(), 1, "{}");
        assertEquals(200, advanced.statusCode(), advanced.body());
        assertEquals(successor, owner.queryForObject("select current_version_id from content_reading.passages where id=?",
            UUID.class, passage.root()));
        for (var entry : modeFixtures.entrySet()) {
            var draft = entry.getKey();
            var mode = entry.getValue();
            assertEquals(draft.edition(), owner.queryForObject(
                "select current_version_id from content_reading.exercises where id=?", UUID.class, draft.root()));
            assertEquals(mode, owner.queryForObject("""
                select available_modes::text,exam_duration_seconds from content_reading.exercise_versions
                    where id=? and state='FROZEN' and passage_id=? and passage_version_id=?
                """, (row, index) -> new ExerciseMode(row.getString(1), row.getObject(2, Integer.class)),
                draft.edition(), passage.root(), passage.edition()));
            assertEquals(100, owner.queryForObject("""
                select count(*)::int from content_reading.evidence
                    where exercise_version_id=? and passage_version_id=?
                """, Integer.class, draft.edition(), passage.edition()));
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> owner.update(
                "update content_reading.exercise_versions set title='Must remain frozen' where id=?", draft.edition()));
        }
    }

    private static void assertPublicationProjection(JsonNode result, Draft draft, UUID operation) {
        assertEquals(Set.of("operationId", "stableId", "editionId", "frozenAt", "revision"), fieldNames(result));
        assertEquals(operation.toString(), result.path("operationId").asText());
        assertEquals(draft.root().toString(), result.path("stableId").asText());
        assertEquals(draft.edition().toString(), result.path("editionId").asText());
    }

    private static Set<String> fieldNames(JsonNode node) {
        var fields = new java.util.HashSet<String>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private static void verifyAdmission(HttpClient client, JdbcTemplate owner, String base, HikariDataSource pool,
            WatchedPublisher publisher, WatchedReader reader, AuthSessions.Prepared first,
            AuthSessions.Prepared second, boolean writing) throws Exception {
        var left = createDraft(owner, first.binding().account);
        var right = createDraft(owner, second.binding().account);
        var extra = createDraft(owner, first.binding().account);
        UUID extraOperation = UUID.randomUUID();
        Callable<HttpResponse<String>> leftCall = admissionCall(client, base, left, first, UUID.randomUUID(), writing);
        Callable<HttpResponse<String>> rightCall = admissionCall(client, base, right, second, UUID.randomUUID(), writing);
        Callable<HttpResponse<String>> extraCall = admissionCall(client, base, extra, first, extraOperation, writing);
        var pressure = new PoolPressure();
        if (writing) publisher.pressure = pressure;
        else reader.pressure = pressure;

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var acceptedA = workers.submit(leftCall);
                var acceptedB = workers.submit(rightCall);
                assertTrue(pressure.held.await(3, TimeUnit.SECONDS));
                assertEquals(2, pressure.checkouts.get());
                assertEquals(2, pool.getHikariPoolMXBean().getActiveConnections());
                int protectedStatements = pressure.statements.get();
                var rejected = workers.submit(extraCall).get(650, TimeUnit.MILLISECONDS);
                assertEquals(503, rejected.statusCode(), rejected.body());
                assertEquals("no-store", rejected.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("SERVICE_UNAVAILABLE", JSON.readTree(rejected.body()).at("/error/code").asText());
                assertEquals(2, pressure.checkouts.get());
                assertEquals(protectedStatements, pressure.statements.get());
                assertEquals(0, pool.getHikariPoolMXBean().getThreadsAwaitingConnection());
                assertDurableState(owner, extra, extraOperation, false);
                pressure.release.countDown();
                var admittedA = acceptedA.get(4, TimeUnit.SECONDS);
                var admittedB = acceptedB.get(4, TimeUnit.SECONDS);
                assertEquals(200, admittedA.statusCode(), admittedA.body());
                assertEquals(200, admittedB.statusCode(), admittedB.body());
                var recovered = extraCall.call();
                assertEquals(200, recovered.statusCode(), recovered.body());
                assertEquals(3, pressure.checkouts.get());
                assertDurableState(owner, extra, extraOperation, writing);
            } finally {
                pressure.release.countDown();
            }
        } finally {
            if (writing) publisher.pressure = null;
            else reader.pressure = null;
        }
    }

    private static Callable<HttpResponse<String>> admissionCall(HttpClient client, String base, Draft draft,
            AuthSessions.Prepared actor, UUID operation, boolean writing) {
        if (writing) {
            return () -> request(client, publishUrl(base, COLLECTION, draft), "POST", actor, true, operation, 1, "{}");
        }
        return () -> request(client, base + COLLECTION + draft.root() + "/publications",
            "GET", actor, false, null, null, null);
    }

    private static final class PoolPressure {
        private final AtomicInteger checkouts = new AtomicInteger();
        private final AtomicInteger statements = new AtomicInteger();
        private final CountDownLatch held = new CountDownLatch(2);
        private final CountDownLatch release = new CountDownLatch(1);

        private Connection watch(DataSource source) throws SQLException {
            checkouts.incrementAndGet();
            var connection = source.getConnection();
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "prepareStatement", "createStatement" -> statements.incrementAndGet();
                        case "commit" -> {
                            held.countDown();
                            if (!release.await(2, TimeUnit.SECONDS)) throw new SQLException("Pool pressure was not released");
                        }
                        default -> { }
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        }
    }

    private static void verifyResponseLoss(HttpClient client, JdbcTemplate owner, int port,
            WatchedPublisher publisher, AuthSessions.Prepared actor, boolean afterCommit) throws Exception {
        var draft = createDraft(owner, actor.binding().account);
        UUID operation = UUID.randomUUID();
        String base = "http://127.0.0.1:" + port;
        String publish = publishUrl(base, COLLECTION, draft);
        String lookup = base + COLLECTION + draft.root() + "/publications?operationId=";
        var probe = new CommitProbe(afterCommit ? CommitFault.AFTER_COMMIT : CommitFault.ROLLBACK_BEFORE_COMMIT);
        publisher.probe = probe;
        try {
            try (var dropped = sendRawPublication(port, URI.create(publish), actor, operation)) {
                probe.entered.get(3, TimeUnit.SECONDS);
                assertDurableState(owner, draft, operation, afterCommit);
                dropped.setSoTimeout(50);
                assertThrows(SocketTimeoutException.class, () -> dropped.getInputStream().read());
            }
            if (!afterCommit) {
                var unsettled = request(client, lookup + operation, "GET", actor, false, null, null, null);
                assertEquals(503, unsettled.statusCode(), unsettled.body());
                assertFalse(unsettled.body().contains(operation.toString()));
                assertEquals(ClientOutcome.UNKNOWN, clientOutcome(unsettled, operation));
                assertDurableState(owner, draft, operation, false);
            }
        } finally {
            probe.release.countDown();
            publisher.probe = null;
        }
        probe.finished.get(3, TimeUnit.SECONDS);

        var recovered = request(client, lookup + operation, "GET", actor, false, null, null, null);
        if (!afterCommit) {
            assertConcealed(recovered, request(client, lookup + UUID.randomUUID(), "GET", actor, false, null, null, null));
            assertEquals(ClientOutcome.UNKNOWN, clientOutcome(recovered, operation));
            assertDurableState(owner, draft, operation, false);
            // A reloaded test client can query the original ID without a body or retry.
            try (var reloaded = HttpClient.newHttpClient()) {
                var recheck = request(reloaded, lookup + operation, "GET", actor, false, null, null, null);
                assertEquals(ClientOutcome.UNKNOWN, clientOutcome(recheck, operation));
                assertDurableState(owner, draft, operation, false);
            }
        } else {
            assertEquals(ClientOutcome.COMMITTED, clientOutcome(recovered, operation));
            assertEquals(draft.edition().toString(), JSON.readTree(recovered.body()).at("/data/result/editionId").asText());
        }

        var replay = request(client, publish, "POST", actor, true, operation, 1, "{}");
        assertEquals(200, replay.statusCode(), replay.body());
        var durable = request(client, lookup + operation, "GET", actor, false, null, null, null);
        assertEquals(ClientOutcome.COMMITTED, clientOutcome(durable, operation));
        var result = JSON.readTree(durable.body()).at("/data/result");
        assertEquals(result, JSON.readTree(replay.body()).at("/data"));
        assertEquals(draft.edition().toString(), result.path("editionId").asText());
        assertEquals("no-store", durable.headers().firstValue("Cache-Control").orElseThrow());
        assertDurableState(owner, draft, operation, true);
    }

    private static void verifyMatchingRetry(HttpClient client, JdbcTemplate owner, String base,
            WatchedPublisher publisher, AuthSessions.Prepared actor) throws Exception {
        var draft = createDraft(owner, actor.binding().account);
        UUID operation = UUID.randomUUID();
        String publish = publishUrl(base, COLLECTION, draft);
        var probe = new CommitProbe(CommitFault.BEFORE_COMMIT);
        publisher.probe = probe;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Callable<HttpResponse<String>> submit = () ->
                    request(client, publish, "POST", actor, true, operation, 1, "{}");
                var first = workers.submit(submit);
                int holder = probe.entered.get(3, TimeUnit.SECONDS);
                var retry = workers.submit(submit);
                awaitRetryBlocked(owner, holder);
                probe.release.countDown();
                var original = first.get(4, TimeUnit.SECONDS);
                var matching = retry.get(4, TimeUnit.SECONDS);
                assertEquals(200, original.statusCode(), original.body());
                assertEquals(200, matching.statusCode(), matching.body());
                assertEquals(JSON.readTree(original.body()), JSON.readTree(matching.body()));
                assertDurableState(owner, draft, operation, true);
            } finally {
                probe.release.countDown();
            }
        } finally {
            publisher.probe = null;
        }
    }

    private static void awaitRetryBlocked(JdbcTemplate owner, int holder) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(185);
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(owner.queryForObject("""
                select exists(select 1 from pg_stat_activity
                    where usename='content_publisher_writer' and ? = any(pg_blocking_pids(pid)))
                """, Boolean.class, holder))) return;
            Thread.sleep(2);
        }
        throw new AssertionError("Matching retry did not wait on the original PostgreSQL transaction");
    }

    private static Socket sendRawPublication(int port, URI target, AuthSessions.Prepared actor, UUID operation)
            throws IOException {
        var socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            socket.setSoLinger(true, 0);
            String request = "POST " + target.getRawPath() + " HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + port + "\r\n"
                + "Cookie: " + AuthSessions.COOKIE + "=" + actor.token() + "\r\n"
                + PreauthStore.HEADER + ": " + actor.binding().csrf + "\r\n"
                + "Publication-Operation-Id: " + operation + "\r\n"
                + "If-Match: \"1\"\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return socket;
        } catch (IOException failure) {
            socket.close();
            throw failure;
        }
    }

    private static void assertDurableState(JdbcTemplate owner, Draft draft, UUID operation, boolean committed) {
        assertEquals(committed ? draft.edition() : null, owner.queryForObject(
            "select current_version_id from content_reading.passages where id=?", UUID.class, draft.root()));
        assertEquals(committed ? "FROZEN" : "DRAFT", owner.queryForObject(
            "select state::text from content_reading.passage_versions where id=?", String.class, draft.edition()));
        assertEquals(committed ? 1 : 0, successfulAudits(owner, draft.root()));
        assertEquals(committed ? 1 : 0, owner.queryForObject("""
            select count(*)::int from content_catalog.content_audit_events
                where publication_operation_id=? and passage_id=? and operation='PUBLISH'
            """, Integer.class, operation, draft.root()));
        assertEquals(committed ? 1 : 0, receiptCount(owner, operation));
    }

    private static int receiptCount(JdbcTemplate owner, UUID operation) {
        boolean installed = Boolean.TRUE.equals(owner.queryForObject(
            "select to_regclass('content_publication.receipts') is not null", Boolean.class));
        String table = installed ? "content_publication.receipts" : "publication_fixture.receipts";
        return owner.queryForObject("select count(*)::int from " + table + " where operation_id=?",
            Integer.class, operation);
    }

    private enum ClientOutcome { UNKNOWN, COMMITTED }

    // Test client interpretation of F03. The server never represents UNKNOWN as a successful response.
    private static ClientOutcome clientOutcome(HttpResponse<String> lookup, UUID operation) throws IOException {
        if (lookup.statusCode() == 200) {
            var data = JSON.readTree(lookup.body()).path("data");
            assertEquals("COMMITTED", data.path("outcome").asText());
            assertEquals(operation.toString(), data.path("operationId").asText());
            assertEquals(operation.toString(), data.path("result").path("operationId").asText());
            return ClientOutcome.COMMITTED;
        }
        assertTrue(lookup.statusCode() == 404 || lookup.statusCode() == 503, lookup.body());
        assertFalse(JSON.readTree(lookup.body()).has("data"));
        return ClientOutcome.UNKNOWN;
    }

    private enum CommitFault { BEFORE_COMMIT, AFTER_COMMIT, ROLLBACK_BEFORE_COMMIT }

    private static final class CommitProbe {
        private final CommitFault fault;
        private final AtomicBoolean taken = new AtomicBoolean();
        private final CompletableFuture<Integer> entered = new CompletableFuture<>();
        private final CompletableFuture<Void> finished = new CompletableFuture<>();
        private final CountDownLatch release = new CountDownLatch(1);

        private CommitProbe(CommitFault fault) {
            this.fault = fault;
        }

        private void commit(Connection connection) throws SQLException, InterruptedException {
            try {
                if (fault == CommitFault.AFTER_COMMIT) connection.commit();
                entered.complete(connection.unwrap(org.postgresql.PGConnection.class).getBackendPID());
                if (!release.await(2, TimeUnit.SECONDS)) throw new SQLException("Test commit probe was not released");
                if (fault == CommitFault.ROLLBACK_BEFORE_COMMIT) {
                    connection.rollback();
                    throw new SQLException("Test interrupted the publication before commit", "08006");
                }
                if (fault == CommitFault.BEFORE_COMMIT) connection.commit();
            } finally {
                finished.complete(null);
            }
        }
    }

    private static final class WatchedPublisher extends DelegatingDataSource {
        private volatile CommitProbe probe;
        private volatile PoolPressure pressure;

        private WatchedPublisher(DataSource pool) {
            super(pool);
        }

        @Override
        public Connection getConnection() throws SQLException {
            var load = pressure;
            if (load != null) return load.watch(obtainTargetDataSource());
            var connection = super.getConnection();
            var observation = probe;
            if (observation == null) return connection;
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if ("commit".equals(method.getName()) && observation.taken.compareAndSet(false, true)) {
                        observation.commit(connection);
                        return null;
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        }
    }

    private static void verifyReadAndRevoke(HttpClient client, JdbcTemplate owner, AuthSessions sessions, UUID grantor,
                                            WatchedReader reader, int port, boolean receipt, boolean readerFirst)
                                            throws Exception {
        var account = actor(owner, sessions, grantor, true);
        var draft = createDraft(owner, account.binding().account);
        var operation = UUID.randomUUID();
        String resource = "http://127.0.0.1:" + port + COLLECTION + draft.root();
        assertEquals(200, request(client, resource + "/drafts/" + draft.edition() + "/publish",
            "POST", account, true, operation, 1, "{}").statusCode());
        String read = resource + "/publications" + (receipt ? "?operationId=" + operation : "");
        String projection = receipt ? "publication_staff.publication_outcome(" : "publication_staff.history(";
        assertTrue(reader.probe == null);
        var probe = new ReadProbe(projection, readerFirst);
        reader.probe = probe;
        try (var jobs = Executors.newVirtualThreadPerTaskExecutor();
             var revoke = owner.getDataSource().getConnection()) {
            revoke.setAutoCommit(false);
            int revoker = revoke.unwrap(org.postgresql.PGConnection.class).getBackendPID();
            try {
                if (!readerFirst) changeSecurityRevision(revoke, account.binding().account);
                var response = jobs.submit(() -> request(client, read, "GET", account, false, null, null, null));
                if (readerFirst) {
                    var projected = probe.projection().get(2, TimeUnit.SECONDS);
                    assertEquals(probe.fence().get(2, TimeUnit.SECONDS), projected);
                    var mutation = jobs.submit(() -> {
                        changeSecurityRevision(revoke, account.binding().account);
                        revoke.commit();
                        return null;
                    });
                    awaitBlock(owner, revoker, projected.backend());
                    probe.release().countDown();
                    var success = response.get(4, TimeUnit.SECONDS);
                    assertEquals(200, success.statusCode(), success.body());
                    assertTrue(success.body().contains(draft.edition().toString()));
                    mutation.get(4, TimeUnit.SECONDS);
                } else {
                    awaitBlock(owner, probe.fence().get(2, TimeUnit.SECONDS).backend(), revoker);
                    revoke.commit();
                    var denied = response.get(4, TimeUnit.SECONDS);
                    assertEquals(401, denied.statusCode(), denied.body());
                    assertFalse(denied.body().contains(draft.edition().toString()));
                    assertFalse(probe.projection().isDone());
                }
                assertEquals(1, successfulAudits(owner, draft.root()));
            } finally {
                probe.release().countDown();
            }
        } finally {
            reader.probe = null;
        }
    }

    private static void assertMissingFenceGrantFailsClosed(HttpClient client, JdbcTemplate owner,
            WatchedReader reader, String historyUrl, AuthSessions.Prepared publisher, UUID edition) throws Exception {
        String fence = "account_fence_routines.\"lockAndCheckActor\"(uuid,bigint)";
        var probe = new ReadProbe("publication_staff.history(", false);
        owner.execute("revoke execute on function " + fence + " from content_staff_reader");
        reader.probe = probe;
        try {
            var response = request(client, historyUrl, "GET", publisher, false, null, null, null);
            assertEquals(503, response.statusCode(), response.body());
            assertFalse(response.body().contains(edition.toString()));
            assertTrue(probe.fence().isDone());
            assertFalse(probe.projection().isDone());
        } finally {
            reader.probe = null;
            owner.execute("grant execute on function " + fence + " to content_staff_reader");
        }
    }

    private static void changeSecurityRevision(Connection connection, UUID account) throws Exception {
        try (var change = connection.prepareStatement(
            "update identity.users set security_revision=security_revision+1 where id=?")) {
            change.setObject(1, account);
            assertEquals(1, change.executeUpdate());
        }
    }

    private static void awaitBlock(JdbcTemplate owner, int waiting, int holder) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(185);
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(owner.queryForObject("select ? = any(pg_blocking_pids(?))",
                Boolean.class, holder, waiting))) return;
            Thread.sleep(2);
        }
        throw new AssertionError("Expected PostgreSQL blocking relationship was not observed");
    }

    private record TransactionIdentity(int backend, String transaction) {}

    private record ReadProbe(String routine, boolean pause, CompletableFuture<TransactionIdentity> fence,
                             CompletableFuture<TransactionIdentity> projection, CountDownLatch release) {
        private ReadProbe(String routine, boolean pause) {
            this(routine, pause, new CompletableFuture<>(), new CompletableFuture<>(), new CountDownLatch(1));
        }
    }

    private static final class WatchedReader extends DelegatingDataSource {
        private volatile ReadProbe probe;
        private volatile PoolPressure pressure;

        private WatchedReader(DataSource pool) {
            super(pool);
        }

        @Override
        public Connection getConnection() throws java.sql.SQLException {
            var load = pressure;
            if (load != null) return load.watch(obtainTargetDataSource());
            var connection = super.getConnection();
            var observation = probe;
            if (observation == null) return connection;
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, arguments) -> {
                    if ("prepareStatement".equals(method.getName()) && arguments[0] instanceof String sql) {
                        if (sql.contains("lockAndCheckActor")) {
                            observation.fence().complete(identify(connection));
                        } else if (sql.contains(observation.routine())) {
                            observation.projection().complete(identify(connection));
                            if (observation.pause() && !observation.release().await(1, TimeUnit.SECONDS)) {
                                throw new java.sql.SQLException("Reader probe was not released");
                            }
                        }
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        }

        private static TransactionIdentity identify(Connection connection) throws java.sql.SQLException {
            try (var statement = connection.createStatement();
                 var row = statement.executeQuery("select pg_backend_pid(), pg_current_xact_id()::text")) {
                assertTrue(row.next());
                return new TransactionIdentity(row.getInt(1), row.getString(2));
            }
        }
    }

    static String publishUrl(String base, String collection, Draft draft) {
        return base + collection + draft.root() + "/drafts/" + draft.edition() + "/publish";
    }

    static Draft largePassage(JdbcTemplate owner, UUID author) {
        var passage = createDraft(owner, author);
        owner.update("""
            insert into content_reading.paragraphs(passage_version_id, position, body)
            select ?, n, 'Publication paragraph ' || n from generate_series(2,32) n
            """, passage.edition());
        owner.update("""
            insert into content_reading.translations(paragraph_id, language, text)
            select id, lang, 'Translation ' || position from content_reading.paragraphs
            cross join (values ('en'), ('vi')) as languages(lang) where passage_version_id=?
            """, passage.edition());
        return passage;
    }

    static Draft largeExercise(JdbcTemplate owner, UUID author, Draft passage) {
        UUID root = owner.queryForObject("""
            insert into content_reading.exercises(slug, passage_id, author_id) values (?,?,?) returning id
            """, UUID.class, "m24-exercise-" + UUID.randomUUID(), passage.root(), author);
        UUID edition = owner.queryForObject("""
            insert into content_reading.exercise_versions
                (exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes)
            values (?,?,?,1,'Exercise fixture','PRIVATE','{LEARNING}') returning id
            """, UUID.class, root, passage.root(), passage.edition());
        owner.update("""
            insert into content_reading.question_groups(exercise_version_id,position)
            select ?, n from generate_series(1,20) n
            """, edition);
        owner.update("""
            insert into content_reading.questions(exercise_version_id,group_id,position,type,prompt,points)
            select g.exercise_version_id,g.id,n,'TRUE_FALSE_NOT_GIVEN','Publication question ' || n,1
            from content_reading.question_groups g cross join generate_series(1,5) n
            where g.exercise_version_id=?
            """, edition);
        owner.update("""
            insert into content_reading.marking(question_id,type,enum_value)
            select id,type,'TRUE' from content_reading.questions where exercise_version_id=?
            """, edition);
        owner.update("""
            insert into content_reading.explanations(question_id,explanation)
            select id,'Private explanation' from content_reading.questions where exercise_version_id=?
            """, edition);
        owner.update("""
            insert into content_reading.evidence(exercise_version_id,question_id,passage_version_id,paragraph_id)
            select q.exercise_version_id,q.id,p.passage_version_id,p.id
            from content_reading.questions q cross join content_reading.paragraphs p
            where q.exercise_version_id=? and p.passage_version_id=? and p.position=1
            """, edition, passage.edition());
        return new Draft(root, edition);
    }

    private static void verifyRaces(HttpClient client, JdbcTemplate owner, String base, AuthSessions.Prepared first,
                                    AuthSessions.Prepared second) throws Exception {
        var shared = createDraft(owner, first.binding().account);
        String sharedUrl = base + COLLECTION + shared.root() + "/drafts/" + shared.edition() + "/publish";
        var sameRoot = race(
            () -> request(client, sharedUrl, "POST", first, true, UUID.randomUUID(), 1, "{}"),
            () -> request(client, sharedUrl, "POST", second, true, UUID.randomUUID(), 1, "{}"));
        assertEquals(List.of(200, 409), sameRoot.stream().map(HttpResponse::statusCode).sorted().toList(),
            () -> sameRoot.stream().map(HttpResponse::body).toList().toString());
        assertEquals(1, successfulAudits(owner, shared.root()));

        var left = createDraft(owner, first.binding().account);
        var right = createDraft(owner, second.binding().account);
        UUID sharedOperation = UUID.randomUUID();
        var collision = race(
            () -> request(client, base + COLLECTION + left.root() + "/drafts/" + left.edition() + "/publish", "POST",
                first, true, sharedOperation, 1, "{}"),
            () -> request(client, base + COLLECTION + right.root() + "/drafts/" + right.edition() + "/publish", "POST",
                second, true, sharedOperation, 1, "{}"));
        assertEquals(List.of(200, 404), collision.stream().map(HttpResponse::statusCode).sorted().toList(),
            () -> collision.stream().map(HttpResponse::body).toList().toString());
        var losing = collision.getFirst().statusCode() == 404 ? left : right;
        assertEquals("DRAFT", owner.queryForObject(
            "select state::text from content_reading.passage_versions where id=?", String.class, losing.edition()));
        assertEquals(0, successfulAudits(owner, losing.root()));
        assertEquals(1, receiptCount(owner, sharedOperation));
    }

    private static List<HttpResponse<String>> race(Callable<HttpResponse<String>> first,
                                                    Callable<HttpResponse<String>> second) throws Exception {
        var ready = new CountDownLatch(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstResponse = executor.submit(() -> callTogether(first, ready));
            var secondResponse = executor.submit(() -> callTogether(second, ready));
            return List.of(firstResponse.get(8, TimeUnit.SECONDS), secondResponse.get(8, TimeUnit.SECONDS));
        }
    }

    private static HttpResponse<String> callTogether(Callable<HttpResponse<String>> request, CountDownLatch ready)
            throws Exception {
        ready.countDown();
        assertTrue(ready.await(3, TimeUnit.SECONDS));
        return request.call();
    }

    private static int successfulAudits(JdbcTemplate owner, UUID root) {
        return owner.queryForObject("""
            select count(*)::int from content_catalog.content_audit_events where passage_id=? and operation='PUBLISH'
            """, Integer.class, root);
    }

    record Draft(UUID root, UUID edition) {}

    static Draft createDraft(JdbcTemplate owner, UUID author) {
        UUID root = owner.queryForObject("insert into content_reading.passages(slug, author_id) values (?,?) returning id",
            UUID.class, "m24-http-" + UUID.randomUUID(), author);
        UUID draft = owner.queryForObject("""
            insert into content_reading.passage_versions(passage_id,version_no,title,visibility)
            values (?,1,'Publication fixture','PRIVATE') returning id
            """, UUID.class, root);
        owner.update("insert into content_reading.paragraphs(passage_version_id,position,body) values (?,1,'Stored text')", draft);
        return new Draft(root, draft);
    }

    private static UUID createAccount(JdbcTemplate owner) {
        return owner.queryForObject("""
            insert into identity.users(canonical_email,display_name,status,password_hash,verified_at,verification_method)
            values (?,'Publication fixture','ACTIVE','fixture',now(),'MAILBOX_TOKEN') returning id
            """, UUID.class, UUID.randomUUID() + "@m24-fixture.invalid");
    }

    private static AuthSessions.Prepared actor(JdbcTemplate owner, AuthSessions sessions, UUID grantor, boolean canPublish) {
        UUID account = createAccount(owner);
        owner.update("insert into identity.user_roles(user_id,role_id) select ?,id from identity.roles where code='ADMIN'", account);
        if (canPublish) {
            owner.update("""
                insert into content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
                values (?,?,'CONTENT_PUBLISH')
                """, account, grantor);
        }
        var session = sessions.prepare(account, 0);
        sessions.publish(session);
        return session;
    }

    private static HikariDataSource pool(String url, String principal, String passwordVariable) {
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(principal);
        config.setPassword(System.getenv(passwordVariable));
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(0);
        return new HikariDataSource(config);
    }

    static HttpResponse<String> request(HttpClient client, String url, String method, AuthSessions.Prepared actor,
            boolean csrf, UUID operation, Integer revision, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5));
        if (actor != null) request.header("Cookie", AuthSessions.COOKIE + "=" + actor.token());
        if (csrf) request.header(PreauthStore.HEADER, actor.binding().csrf);
        if (operation != null) request.header("Publication-Operation-Id", operation.toString());
        if (revision != null) request.header("If-Match", "\"" + revision + "\"");
        if (body != null) request.header("Content-Type", "application/json");
        return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    static String pointer(UUID edition) {
        var body = JSON.createObjectNode();
        if (edition == null) body.putNull("expectedCurrentVersionId");
        else body.put("expectedCurrentVersionId", edition.toString());
        return body.toString();
    }

    static void assertConcealed(HttpResponse<String> actual, HttpResponse<String> absent) throws Exception {
        assertEquals(404, actual.statusCode(), actual.body());
        assertEquals(404, absent.statusCode(), absent.body());
        for (String header : List.of("etag", "last-modified", "location")) {
            assertTrue(actual.headers().firstValue(header).isEmpty());
            assertTrue(absent.headers().firstValue(header).isEmpty());
        }
        for (String header : List.of("cache-control", "content-type")) {
            assertEquals(absent.headers().firstValue(header), actual.headers().firstValue(header));
        }
        assertEquals("no-store", actual.headers().firstValue("cache-control").orElseThrow());
        var actualError = (ObjectNode) JSON.readTree(actual.body()).path("error");
        var absentError = (ObjectNode) JSON.readTree(absent.body()).path("error");
        for (var error : List.of(actualError, absentError)) {
            assertEquals("NOT_FOUND", error.path("code").asText());
            assertTrue(error.path("details").isObject() && error.path("details").isEmpty());
            assertEquals(36, error.path("traceId").asText().length());
            assertEquals(error.path("traceId").asText(), UUID.fromString(error.path("traceId").asText()).toString());
        }
        actualError.remove("traceId");
        absentError.remove("traceId");
        assertEquals(absentError, actualError);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        FlywayAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
    static class HttpFixture {}
}

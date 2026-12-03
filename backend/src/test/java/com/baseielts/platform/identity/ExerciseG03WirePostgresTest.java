package com.baseielts.platform.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.IMetricsTracker;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_EXERCISE_WIRE", matches = "true")
class ExerciseG03WirePostgresTest {
    private static final String COLLECTION = "/api/v1/teacher/exercises";
    private static final int GRAPH_BYTES = 512 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void measuresAuthorizedExerciseGraphOnLoopbackAtApprovedBounds() throws Exception {
        var fixture = new Fixture();
        var reads = new PoolEvidence();
        var writes = new PoolEvidence();
        var api = Class.forName("com.baseielts.platform.content.exercise.ExerciseStaffApi");
        var config = Class.forName("com.baseielts.platform.content.exercise.ExerciseStaffSecurity");
        var fallback = Class.forName("com.baseielts.platform.config.SecurityConfiguration");
        try (var readPool = fixture.pool(StaffAuthentication.Access.READ, reads);
             var writePool = fixture.pool(StaffAuthentication.Access.WRITE, writes);
             var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                 .connectTimeout(Duration.ofSeconds(2)).build()) {
            var reader = new StaffAuthentication.Database(StaffAuthentication.Access.READ,
                new ObservedDatabase(readPool, reads));
            var writer = new StaffAuthentication.Database(StaffAuthentication.Access.WRITE,
                new ObservedDatabase(writePool, writes));
            var databases = Class.forName(api.getName() + "$Databases")
                .getConstructor(StaffAuthentication.Database.class, StaffAuthentication.Database.class)
                .newInstance(reader, writer);
            try (var app = new SpringApplicationBuilder(HttpFixture.class, api, config, fallback)
                    .initializers(context -> {
                        var beans = ((org.springframework.context.support.GenericApplicationContext) context).getBeanFactory();
                        beans.registerSingleton("staffAuthentication", fixture.auth);
                        beans.registerSingleton("exerciseDatabases", databases);
                    }).run("--base.exercise.enabled=true", "--server.address=127.0.0.1", "--server.port=0",
                        "--spring.main.banner-mode=off")) {
                String base = "http://127.0.0.1:" + ((ServletWebServerApplicationContext) app).getWebServer().getPort();
                assertEquals(401, http(client, base, COLLECTION, "GET", null, null, null, false).statusCode());
                List<Target> targets = new ArrayList<>();
                for (int slot = 0; slot < 2; slot++) {
                    var actor = fixture.actor(slot);
                    var passage = fixture.passage(actor.binding().account);
                    var create = JSON.createObjectNode().put("slug", "benchmark-" + UUID.randomUUID())
                        .put("title", "Exercise benchmark").put("passageId", passage.root().toString())
                        .put("passageVersionId", passage.edition().toString());
                    create.putArray("availableModes").add("LEARNING");
                    assertEquals(403, http(client, base, COLLECTION, "POST", actor, create, null, false).statusCode());
                    var response = http(client, base, COLLECTION, "POST", actor, create, null, true);
                    assertEquals(201, response.statusCode(), response.body());
                    UUID exercise = UUID.fromString(data(response).path("stableId").asText());
                    targets.add(new Target(actor, passage, exercise, response.headers().firstValue("Location").orElseThrow()));
                }
                var target = targets.getFirst();
                var normal = graph(target.passage(), 4, 5, 1, 40);
                var maximum = graph(target.passage(), 20, 5, 2, 240);
                fillTo(maximum, GRAPH_BYTES);
                assertEquals(GRAPH_BYTES, JSON.writeValueAsBytes(maximum).length);

                var capped = http(client, base, target.route(), "PUT", target.actor(), maximum, "\"1\"", true);
                assertEquals(200, capped.statusCode(), capped.body());
                assertEquals(20, data(capped).path("groups").size());
                assertEquals(100, countQuestions(data(capped)));
                assertEquals(200, countEvidence(data(capped)));
                String revision = capped.headers().firstValue("ETag").orElseThrow();
                int audits = fixture.auditCount(target.exercise());
                var groupsOver = graph(target.passage(), 21, 1, 0, 0);
                var questionsOver = graph(target.passage(), 20, 5, 0, 0);
                ((ArrayNode) questionsOver.at("/groups/0/questions"))
                    .addObject().put("type", "TRUE_FALSE_NOT_GIVEN").put("prompt", "Extra").put("points", 1);
                // Keep points within budget, isolating the question-count check.
                for (var group : questionsOver.path("groups")) {
                    for (var question : group.path("questions")) {
                        ((ObjectNode) question).put("points", new BigDecimal("0.98"));
                    }
                }
                var pointsOver = graph(target.passage(), 20, 5, 0, 0);
                ((ObjectNode) pointsOver.at("/groups/0/questions/0")).put("points", new BigDecimal("1.01"));
                var bytesOver = maximum.deepCopy();
                ((ObjectNode) bytesOver.at("/groups/0/questions/0")).put("prompt",
                    bytesOver.at("/groups/0/questions/0/prompt").asText() + "x");
                assertEquals(GRAPH_BYTES + 1, JSON.writeValueAsBytes(bytesOver).length);
                var rejectedLimits = List.of("groups", "questions", "points", "canonical-bytes");
                int rejectedIndex = 0;
                for (var rejected : List.of(groupsOver, questionsOver, pointsOver, bytesOver)) {
                    long started = System.nanoTime();
                    var response = http(client, base, target.route(), "PUT", target.actor(), rejected, revision, true);
                    String limit = rejectedLimits.get(rejectedIndex++);
                    System.out.printf(Locale.ROOT, "Exercise cap-plus-one %s status=%d elapsed=%.3fms%n",
                        limit, response.statusCode(), (System.nanoTime() - started) / 1_000_000.0);
                    assertEquals(400, response.statusCode(), "cap-plus-one shape " + limit);
                    assertEquals(revision, http(client, base, target.route(), "GET", target.actor(), null, null, false)
                        .headers().firstValue("ETag").orElseThrow());
                    assertEquals(audits, fixture.auditCount(target.exercise()));
                }
                var same = http(client, base, target.route(), "GET", target.actor(), null, null, false);
                assertEquals(data(capped), data(same));
                var preview = http(client, base, target.route() + "/preview", "GET", target.actor(), null, null, false);
                assertEquals(200, preview.statusCode());
                assertEquals("no-store", preview.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals(revision, preview.headers().firstValue("ETag").orElseThrow());
                assertEquals("TRUE", data(capped).at("/groups/0/questions/0/marking/value").asText());
                assertTrue(data(preview).path("draft").asBoolean());
                assertFalse(preview.body().matches("(?is).*\"(?:evidence|points|marking|explanation)\".*"));

                // Evidence cardinalities are measured here. They are separate from the approved graph limits.
                for (var sample : List.of(new int[]{10, 5, 4, 0}, new int[]{7, 7, 4, 1}, new int[]{20, 5, 2, 1})) {
                    var candidate = graph(target.passage(), sample[0], sample[1], sample[2], 240);
                    if (sample[3] == 1) {
                        ((ArrayNode) candidate.at("/groups/0/questions/0/evidence")).addObject()
                            .put("paragraphId", target.passage().paragraph().toString()).put("locator", "Extra locator");
                    }
                    long start = System.nanoTime();
                    var observation = http(client, base, target.route(), "PUT", target.actor(), candidate, revision, true);
                    assertEquals(200, observation.statusCode(), observation.body());
                    revision = observation.headers().firstValue("ETag").orElseThrow();
                    System.out.printf(Locale.ROOT, "Exercise Evidence diagnostic references=%d status=%d elapsed=%.3fms%n",
                        countEvidence(data(observation)), observation.statusCode(), (System.nanoTime() - start) / 1_000_000.0);
                }
                System.out.printf("Exercise graph workload normalBytes=%d maxBytes=%d normalQuestions=%d maxQuestions=%d%n",
                    JSON.writeValueAsBytes(normal).length, GRAPH_BYTES, countQuestions(normal), countQuestions(maximum));

                List<String> missedBudgets = new ArrayList<>();
                for (boolean atLimit : List.of(false, true)) {
                    List<ObjectNode> graphs = new ArrayList<>();
                    List<Long> revisions = new ArrayList<>();
                    for (Target item : targets) {
                        var body = atLimit ? graph(item.passage(), 20, 5, 2, 240) : graph(item.passage(), 4, 5, 1, 40);
                        if (atLimit) fillTo(body, GRAPH_BYTES);
                        graphs.add(body);
                        var current = http(client, base, item.route(), "GET", item.actor(), null, null, false);
                        assertEquals(200, current.statusCode());
                        revisions.add(data(current).path("revision").asLong());
                    }
                    String label = atLimit ? "maximum" : "normal";
                    measure(label + " PUT", atLimit ? 220 : 100, atLimit ? 300 : 200,
                        missedBudgets, writes, (slot, iteration) -> {
                        Target item = targets.get(slot);
                        return http(client, base, item.route(), "PUT", item.actor(), graphs.get(slot),
                            "\"" + (revisions.get(slot) + iteration) + "\"", true);
                    });
                    measure(label + " GET", 100, 200, missedBudgets, reads, (slot, iteration) -> {
                        Target item = targets.get(slot);
                        return http(client, base, item.route(), "GET", item.actor(), null, null, false);
                    });
                    measure(label + " preview GET", 100, 200, missedBudgets, reads, (slot, iteration) -> {
                        Target item = targets.get(slot);
                        return http(client, base, item.route() + "/preview", "GET", item.actor(), null, null, false);
                    });
                }
                fixture.reportEvidenceLookups(target.passage(), target.actor().binding().account);
                measureAccountLockWait(fixture, client, base, target);
                assertTrue(missedBudgets.isEmpty(), "Exercise latency budget exceeded for " + missedBudgets);
            }
        }
    }

    private static ObjectNode graph(Passage passage, int groupCount, int questionsPerGroup, int fanout, int locatorLength) {
        var draft = JSON.createObjectNode().put("title", "Exercise benchmark").put("visibility", "PRIVATE")
            .put("passageVersionId", passage.edition().toString());
        draft.putArray("availableModes").add("LEARNING").add("EXAM");
        draft.put("examDurationSeconds", 60);
        var groups = draft.putArray("groups");
        for (int group = 0; group < groupCount; group++) {
            var questions = groups.addObject().putArray("questions");
            for (int question = 0; question < questionsPerGroup; question++) {
                var questionNode = questions.addObject().put("type", "TRUE_FALSE_NOT_GIVEN")
                    .put("prompt", "Read the passage").put("points", 1);
                questionNode.putObject("marking").put("value", "TRUE");
                var evidence = questionNode.putArray("evidence");
                for (int ref = 0; ref < fanout; ref++) {
                    String locator = "Reference " + ref;
                    evidence.addObject().put("paragraphId", passage.paragraph().toString())
                        .put("locator", locator + "x".repeat(locatorLength - locator.length()));
                }
            }
        }
        return draft;
    }

    private static void fillTo(ObjectNode graph, int targetBytes) throws Exception {
        // Preinsert empty fields so a one-byte text increment is a one-byte compact JSON increment.
        List<ObjectNode> questions = new ArrayList<>();
        for (var group : graph.path("groups")) {
            for (var question : group.path("questions")) {
                var node = (ObjectNode) question;
                questions.add(node.put("explanation", "a").put("instructions", "b"));
            }
        }
        int remaining = targetBytes - JSON.writeValueAsBytes(graph).length;
        for (var question : questions) {
            int explanation = Math.min(3999, remaining);
            question.put("explanation", "a".repeat(explanation + 1));
            remaining -= explanation;
            int instructions = Math.min(1999, remaining);
            question.put("instructions", "b".repeat(instructions + 1));
            remaining -= instructions;
        }
        assertEquals(0, remaining);
        assertEquals(targetBytes, JSON.writeValueAsBytes(graph).length);
    }

    private static int countQuestions(JsonNode graph) {
        int count = 0;
        for (var group : graph.path("groups")) count += group.path("questions").size();
        return count;
    }

    private static int countEvidence(JsonNode graph) {
        int count = 0;
        for (var group : graph.path("groups")) {
            for (var question : group.path("questions")) count += question.path("evidence").size();
        }
        return count;
    }

    private static JsonNode data(HttpResponse<String> response) throws Exception {
        return JSON.readTree(response.body()).path("data");
    }

    private static HttpResponse<String> http(HttpClient client, String base, String route, String method,
            AuthSessions.Prepared auth, JsonNode body, String etag, boolean csrf) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + route)).timeout(Duration.ofSeconds(4));
        if (auth != null) {
            request.header("Cookie", AuthSessions.COOKIE + "=" + auth.token());
            if (csrf) request.header(PreauthStore.HEADER, auth.binding().csrf);
        }
        if (body != null) request.header("Content-Type", "application/json");
        if (etag != null) request.header("If-Match", etag);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void measure(String operation, double p95Budget, double p99Budget,
            List<String> missedBudgets, PoolEvidence metrics, HttpSample sample) throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var warmups = new ArrayList<Future<?>>();
            for (int i = 0; i < 2; i++) {
                final int slot = i;
                warmups.add(workers.submit(() -> {
                    for (int j = 0; j < 5; j++) assertEquals(200, sample.request(slot, j).statusCode());
                    return null;
                }));
            }
            for (var warmup : warmups) warmup.get(30, TimeUnit.SECONDS);
            metrics.clear();
            var runs = new ArrayList<Future<WireRun>>();
            for (int i = 0; i < 2; i++) {
                final int slot = i;
                runs.add(workers.submit(() -> {
                    var elapsed = new ArrayList<Long>();
                    for (int j = 5; j < 65; j++) {
                        long start = System.nanoTime();
                        int status;
                        try {
                            status = sample.request(slot, j).statusCode();
                        } catch (java.io.IOException transportFailure) {
                            elapsed.add(System.nanoTime() - start);
                            System.out.printf(Locale.ROOT, "Exercise HTTP %s failed sample slot=%d attempt=%d transport=%s%n",
                                operation, slot, j - 4, transportFailure.getClass().getSimpleName());
                            return new WireRun(elapsed, false);
                        }
                        long duration = System.nanoTime() - start;
                        elapsed.add(duration);
                        if (status != 200) {
                            System.out.printf(Locale.ROOT, "Exercise HTTP %s failed sample slot=%d attempt=%d status=%d elapsed=%.3fms%n",
                                operation, slot, j - 4, status, duration / 1e6);
                            // The next expected revision cannot safely be inferred after a failed mutation.
                            return new WireRun(elapsed, false);
                        }
                    }
                    return new WireRun(elapsed, true);
                }));
            }
            var times = new ArrayList<Long>();
            int failed = 0;
            for (var run : runs) {
                var result = run.get(60, TimeUnit.SECONDS);
                times.addAll(result.attempts());
                if (!result.complete()) failed++;
            }
            if (failed != 0) {
                System.out.printf(Locale.ROOT, "Exercise HTTP %s incomplete measured-attempts=%d failed=%d not-run=%d%n",
                    operation, times.size(), failed, 120 - times.size());
            }
            assertEquals(0, failed, operation + " failed before the full sample set");
            assertEquals(120, times.size(), operation + " must have a full sample set");
            times.sort(null);
            double p95 = percentile(times, 0.95), p99 = percentile(times, 0.99);
            System.out.printf(Locale.ROOT, "Exercise HTTP %s n=%d concurrency=2 p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms errors=0%n",
                operation, times.size(), percentile(times, 0.50), p95, p99, percentile(times, 1));
            metrics.report();
            if (p95 > p95Budget || p99 > p99Budget) missedBudgets.add(operation);
        }
    }

    private record WireRun(List<Long> attempts, boolean complete) {}

    private static void measureAccountLockWait(Fixture fixture, HttpClient client, String base, Target target)
            throws Exception {
        // Run after latency sampling. Only this diagnostic polls locks, using an independent observer.
        try (var connection = fixture.owner.getDataSource().getConnection();
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            int holder = connection.unwrap(PGConnection.class).getBackendPID();
            try {
                try (var lock = connection.prepareStatement("select id from identity.users where id=? for update")) {
                    lock.setObject(1, target.actor().binding().account);
                    try (var row = lock.executeQuery()) {
                        assertTrue(row.next());
                    }
                }
                long started = System.nanoTime();
                var request = workers.submit(() ->
                    http(client, base, target.route(), "GET", target.actor(), null, null, false));
                double elapsedWait = -1;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (!request.isDone() && System.nanoTime() < deadline) {
                    Double sample = fixture.owner.queryForObject("""
                        select max(extract(epoch from clock_timestamp()-l.waitstart)*1000)::double precision
                        from pg_catalog.pg_locks l join pg_catalog.pg_stat_activity a on a.pid = l.pid
                        where not l.granted and l.waitstart is not null and a.usename = 'content_staff_reader'
                          and ? = any(pg_catalog.pg_blocking_pids(l.pid))
                        """, Double.class, holder);
                    if (sample != null) {
                        elapsedWait = sample;
                        break;
                    }
                    Thread.sleep(5);
                }
                connection.rollback();
                var response = request.get(4, TimeUnit.SECONDS);
                double httpElapsed = (System.nanoTime() - started) / 1_000_000.0;
                System.out.printf(Locale.ROOT,
                    "Exercise separate account-lock diagnostic observedWaitMs=%.3f totalHttpMs=%.3f status=%d%n",
                    elapsedWait, httpElapsed, response.statusCode());
                assertTrue(elapsedWait >= 0, "Independent observer did not identify blocked staff reader");
                assertEquals(200, response.statusCode());
            } finally {
                connection.rollback();
            }
        }
    }

    private static double percentile(List<Long> sorted, double quantile) {
        return sorted.get((int) Math.ceil(sorted.size() * quantile) - 1) / 1_000_000.0;
    }

    @FunctionalInterface
    private interface HttpSample {
        HttpResponse<String> request(int slot, int iteration) throws Exception;
    }

    private record Passage(UUID root, UUID edition, UUID paragraph) {}
    private record Target(AuthSessions.Prepared actor, Passage passage, UUID exercise, String route) {}

    private static final class Fixture {
        final String url = Objects.requireNonNullElseGet(System.getenv("BASE_TEST_EXERCISE_WIRE_DB"),
            () -> System.getenv("BASE_TEST_STAFF_DB"));
        final JdbcTemplate owner;
        final AuthSessions sessions = new AuthSessions(System::nanoTime);
        final StaffAuthentication auth = new StaffAuthentication(sessions,
            new AuthenticationService(null, null, null, sessions));

        Fixture() {
            assertTrue(url != null && url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/(exercise_wire_[a-f0-9]{12}|staff_exercise_(fresh|upgrade)_[a-f0-9]{32})"));
            owner = new JdbcTemplate(new DriverManagerDataSource(url, "postgres",
                System.getenv("BASE_TEST_STAFF_OWNER_PASSWORD")));
            assertEquals("170012", owner.queryForObject("select current_setting('server_version_num')", String.class));
            String schemaVersion = System.getenv("BASE_TEST_M24_PUBLICATION_INSTALLED") == null ? "22" : "23";
            assertEquals(schemaVersion, owner.queryForObject("""
                select version from identity.flyway_schema_history where success and version is not null
                order by installed_rank desc limit 1
                """, String.class));
        }

        HikariDataSource pool(StaffAuthentication.Access access, PoolEvidence metric) {
            var config = new HikariConfig();
            var password = System.getenv(access == StaffAuthentication.Access.READ
                ? "BASE_TEST_STAFF_READER_PASSWORD" : "BASE_TEST_STAFF_WRITER_PASSWORD");
            config.setDataSource(new DriverManagerDataSource(url, access.principal(), password));
            config.setMaximumPoolSize(2);
            config.setMinimumIdle(2);
            config.setMetricsTrackerFactory((name, stats) -> metric.tracker(stats));
            return new HikariDataSource(config);
        }

        AuthSessions.Prepared actor(int slot) {
            // Distinct low hash bits avoid sharing the M1 account lock stripe.
            UUID id = new UUID(UUID.randomUUID().getMostSignificantBits() & 0xffff_ffc0_ffff_ffc0L, slot + 1);
            UUID admin = account(id);
            owner.update("insert into identity.user_roles(user_id,role_id) select ?,id from identity.roles where code='ADMIN'", admin);
            owner.update("""
                insert into content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
                values (?,?,'CONTENT_EDIT')
                """, admin, account(UUID.randomUUID()));
            var binding = sessions.prepare(admin, 0);
            sessions.publish(binding);
            return binding;
        }

        UUID account(UUID id) {
            return owner.queryForObject("""
                insert into identity.users(id,canonical_email,display_name,status,password_hash,verified_at,verification_method)
                values (?,?,'Exercise benchmark','ACTIVE','fixture',clock_timestamp(),'MAILBOX_TOKEN') returning id
                """, UUID.class, id, "fixture-" + id + "@test.invalid");
        }

        Passage passage(UUID author) {
            UUID root = owner.queryForObject("""
                insert into content_reading.passages(slug,author_id) values (?,?) returning id
                """, UUID.class, "fixture-" + UUID.randomUUID(), author);
            UUID edition = owner.queryForObject("""
                insert into content_reading.passage_versions(passage_id,version_no,title,visibility)
                values (?,1,'Fixture Passage','PRIVATE') returning id
                """, UUID.class, root);
            UUID paragraph = owner.queryForObject("""
                insert into content_reading.paragraphs(passage_version_id,position,body)
                values (?,1,'Synthetic paragraph') returning id
                """, UUID.class, edition);
            owner.update("update content_reading.passage_versions set state='FROZEN',frozen_at=now() where id=?", edition);
            return new Passage(root, edition, paragraph);
        }

        void reportEvidenceLookups(Passage target, UUID author) {
            // Keep unrelated cardinality and ANALYZE out of the timed HTTP windows.
            Passage elsewhere = passage(author);
            assertEquals(10_000, owner.update("""
                with roots as (
                    insert into content_reading.exercises(slug,passage_id,author_id)
                    select 'diagnostic-'||gen_random_uuid(),?,? from generate_series(1,50)
                    returning id,passage_id
                ), editions as (
                    insert into content_reading.exercise_versions(exercise_id,passage_id,passage_version_id,
                        version_no,visibility,title,available_modes)
                    select id,passage_id,?,1,'PRIVATE','Evidence corpus','{LEARNING}' from roots
                    returning id,passage_version_id
                ), groups as (
                    insert into content_reading.question_groups(exercise_version_id,position)
                    select id,1 from editions returning exercise_version_id,id
                ), questions as (
                    insert into content_reading.questions(exercise_version_id,group_id,position,type,prompt,points)
                    select exercise_version_id,id,n,'TRUE_FALSE_NOT_GIVEN','Synthetic statement',1
                    from groups cross join generate_series(1,50) n
                    returning exercise_version_id,id
                )
                insert into content_reading.evidence(exercise_version_id,question_id,passage_version_id,paragraph_id,locator)
                select exercise_version_id,id,?,?,'Synthetic reference '||n from questions
                    cross join generate_series(1,4) n
                """, elsewhere.root(), author, elsewhere.edition(), elsewhere.edition(), elsewhere.paragraph()));
            owner.execute("analyze content_reading.evidence");
            int corpus = owner.queryForObject("select count(*) from content_reading.evidence", Integer.class);
            String reverseKey = """
                select 1 from content_reading.evidence where passage_version_id=? and paragraph_id=?
                """;
            assertEquals(200, owner.queryForObject("select count(*) from (" + reverseKey + ") t", Integer.class,
                target.edition(), target.paragraph()));
            System.out.println("Exercise reverse Evidence lookup diagnostic totalRows=" + corpus + " matchingRows=200");
            for (var query : List.of("select exists(" + reverseKey + ")", reverseKey)) {
                System.out.println(String.join("\n", owner.queryForList(
                    "explain (analyze, buffers, timing off) " + query, String.class, target.edition(), target.paragraph())));
            }
        }

        int auditCount(UUID exercise) {
            return owner.queryForObject("select count(*) from content_catalog.content_audit_events where exercise_id=?",
                Integer.class, exercise);
        }
    }

    private static final class PoolEvidence {
        private final ConcurrentLinkedQueue<Long> acquired = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Long> used = new ConcurrentLinkedQueue<>();
        private final AtomicLong timeouts = new AtomicLong();
        private final AtomicLong peak = new AtomicLong();
        private final ConcurrentLinkedQueue<Long> transaction = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Long> sql = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Long> fence = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Long> residual = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Integer> counts = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Integer> backendPids = new ConcurrentLinkedQueue<>();

        IMetricsTracker tracker(com.zaxxer.hikari.metrics.PoolStats stats) {
            return new IMetricsTracker() {
                @Override public void recordConnectionAcquiredNanos(long nanos) {
                    acquired.add(nanos);
                    peak.accumulateAndGet(stats.getActiveConnections(), Math::max);
                }
                @Override public void recordConnectionUsageMillis(long millis) { used.add(millis * 1_000_000); }
                @Override public void recordConnectionTimeout() { timeouts.incrementAndGet(); }
            };
        }

        void clear() {
            acquired.clear();
            used.clear();
            peak.set(0);
            timeouts.set(0);
            transaction.clear();
            sql.clear();
            fence.clear();
            residual.clear();
            counts.clear();
            backendPids.clear();
        }

        void report() {
            assertFalse(backendPids.isEmpty());
            assertTrue(backendPids.stream().allMatch(pid -> pid > 0));
            assertTrue(backendPids.stream().distinct().count() <= 2);
            System.out.printf(Locale.ROOT, "Exercise pool n=%d acquisition-p95=%.3fms checkout-to-return-p95=%.3fms "
                    + "peak-sampled=%d/2 timeouts=%d%n", acquired.size(), percentile(acquired.stream().sorted().toList(), 0.95),
                    percentile(used.stream().sorted().toList(), 0.95), peak.get(), timeouts.get());
            System.out.printf(Locale.ROOT,
                "Exercise JDBC n=%d transaction-through-commit-p95=%.3fms SQL-round-trips-p95=%.3fms "
                    + "outer-fence-p95=%.3fms statement-count-min/max=%d/%d distinct-backend-pids=%d%n",
                transaction.size(), percentile(transaction.stream().sorted().toList(), 0.95),
                percentile(sql.stream().sorted().toList(), 0.95), percentile(fence.stream().sorted().toList(), 0.95),
                counts.stream().mapToInt(Integer::intValue).min().orElseThrow(),
                counts.stream().mapToInt(Integer::intValue).max().orElseThrow(),
                backendPids.stream().distinct().count());
            var remaining = residual.stream().sorted().toList();
            System.out.printf(Locale.ROOT,
                "Exercise transaction residual (wall minus observed synchronous JDBC connection/statement calls) "
                    + "p50=%.3fms p95=%.3fms p99=%.3fms; includes application, scheduling and unobserved JDBC work%n",
                percentile(remaining, 0.50), percentile(remaining, 0.95), percentile(remaining, 0.99));
        }
    }

    private static final class ObservedDatabase extends DelegatingDataSource {
        private final PoolEvidence evidence;

        ObservedDatabase(HikariDataSource pool, PoolEvidence evidence) {
            super(pool);
            this.evidence = evidence;
        }

        @Override public Connection getConnection() throws SQLException {
            Connection actual = super.getConnection();
            var observation = new TransactionObservation(actual, evidence);
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                    observation::invoke);
        }
    }

    private static final class TransactionObservation {
        private final Connection actual;
        private final PoolEvidence evidence;
        private long started;
        private long sqlNanos;
        private long jdbcNanos;
        private long fenceNanos;
        private int count;
        private int backendPid;

        TransactionObservation(Connection actual, PoolEvidence evidence) {
            this.actual = actual;
            this.evidence = evidence;
        }

        Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getName().equals("setAutoCommit") && Boolean.FALSE.equals(args[0])) {
                backendPid = actual.unwrap(PGConnection.class).getBackendPID();
                started = System.nanoTime();
            }
            long before = System.nanoTime();
            Object result = invokeOn(actual, method, args);
            long after = System.nanoTime();
            if (started != 0) jdbcNanos += after - before;
            if (method.getName().equals("commit") && started != 0) {
                long elapsed = after - started;
                evidence.transaction.add(elapsed);
                evidence.residual.add(elapsed - jdbcNanos);
                evidence.sql.add(sqlNanos);
                evidence.fence.add(fenceNanos);
                evidence.counts.add(count);
                assertEquals(backendPid, actual.unwrap(PGConnection.class).getBackendPID());
                evidence.backendPids.add(backendPid);
                started = 0;
            }
            if (result instanceof Statement statement && started != 0) {
                String query = args != null && args.length > 0 && args[0] instanceof String text ? text : "";
                Class<?> type = statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type},
                    (ignored, statementMethod, statementArgs) -> observe(statement, statementMethod, statementArgs, query));
            }
            return result;
        }

        private Object observe(Statement statement, Method method, Object[] args, String query) throws Throwable {
            long before = System.nanoTime();
            try {
                return invokeOn(statement, method, args);
            } finally {
                long duration = System.nanoTime() - before;
                jdbcNanos += duration;
                if (method.getName().startsWith("execute")) {
                    sqlNanos += duration;
                    count++;
                    if (query.contains("lockAndCheckActor")) fenceNanos += duration;
                }
            }
        }

        private static Object invokeOn(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException failed) {
                throw failed.getCause();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
    static class HttpFixture {}

}

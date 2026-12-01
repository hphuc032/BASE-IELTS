package com.baseielts.platform.content.publicprojection;

import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.baseielts.platform.content.publicprojection.PublicProjectionContractTest.*;
import org.assertj.core.api.SoftAssertions;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_PUBLIC_MODE", matches = "fresh|upgrade")
class PublicProjectionPostgresHttpTest {
    private static final String COOKIES = "__Secure-BASEIELTS-AUTH=private-auth-sentinel; "
            + "__Secure-BASEIELTS-PREAUTH=private-preauth-sentinel; JSESSIONID=ignored";
    private static final int SAMPLES = 120;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1).build();
    @TempDir private Path directory;
    private String url;
    private String history;

    @BeforeEach
    void verifyDedicatedFixture() throws Exception {
        history = System.getenv("BASE_TEST_M25_PUBLIC_MODE");
        url = System.getenv("BASE_TEST_M25_PUBLIC_URL");
        assertThat(url).matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/m25_public_" + history + "_[0-9a-f]{32}");
        try (var owner = owner(); var query = owner.createStatement();
             var rows = query.executeQuery("select current_setting('server_version_num'), exists (select 1 "
                     + "from identity.flyway_schema_history where version='24' and success)")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isEqualTo("170012");
            assertThat(rows.getBoolean(2)).isTrue();
        }
    }

    @Test
    void projectsEligibleRowsThroughAllElevenPathsAndConcealsHiddenRows() throws Exception {
        try (var reader = reader(); var fixture = new PublicProjectionFixtureHttp(directory, new PublicProjection(reader.pool()))) {
            String courseId = id("course", "m25-active");
            String levelId = id("level", "m25-level");
            String lessonId = id("lesson", "m25-lesson");
            String passageId = id("passage", "m25-passage");
            String exerciseId = id("exercise", "m25-exercise");

            var courses = ok(fixture, "/public/courses?q=vi%E1%BB%87t+%25_");
            assertThat(courses.at("/data/0/slug").textValue()).isEqualTo("m25-active");
            assertThat(courses.at("/page/totalElements").asInt()).isEqualTo(1);
            assertThat(ok(fixture, "/public/courses?q=%25q-not-present").at("/data").size()).isZero();
            assertThat(ok(fixture, "/public/courses?page=99&size=1&q=m25-active").at("/data").size()).isZero();
            assertThat(ok(fixture, "/public/courses/" + courseId + "/levels").at("/data").size()).isEqualTo(2);
            assertThat(ok(fixture, "/public/levels/" + levelId + "/lessons").at("/data").size()).isEqualTo(2);

            var lesson = ok(fixture, "/public/lessons/" + lessonId);
            assertThat(lesson.at("/data/passages/0/slug").textValue()).isEqualTo("m25-placed");
            assertThat(lesson.at("/data/passages/1/slug").textValue()).isEqualTo("m25-passage");
            assertThat(lesson.at("/data/passages/0/paragraphs").isMissingNode()).isTrue();
            assertThat(ok(fixture, "/public/lessons/" + id("lesson", "m25-empty-lesson"))
                    .at("/page/totalElements").asInt()).isZero();
            assertThat(ok(fixture, "/reading?q=m25-independent").at("/page/totalElements").asInt()).isEqualTo(1);
            var passage = ok(fixture, "/reading/" + passageId);
            assertThat(ok(fixture, "/reading/slug/m25-passage")).isEqualTo(passage);
            assertThat(passage.at("/data/paragraphs/0/body").textValue()).isEqualTo("m25-passage paragraph 1");
            assertThat(passage.at("/data/paragraphs/1/body").textValue()).isEqualTo("m25-passage paragraph 2");
            assertThat(passage.at("/data/topic/name").textValue()).isEqualTo("A topic");
            var exercise = ok(fixture, "/exercises/" + exerciseId);
            assertThat(ok(fixture, "/exercises/slug/m25-exercise")).isEqualTo(exercise);
            assertThat(exercise.at("/data/examDurationSeconds").asInt()).isEqualTo(120);
            assertThat(exercise.at("/data/modes/0").textValue()).isEqualTo("LEARNING");
            assertThat(exercise.at("/data/modes/1").textValue()).isEqualTo("EXAM");
            assertThat(ok(fixture, "/exercises?q=m25-exercise").at("/page/totalElements").asInt()).isEqualTo(1);
            assertThat(ok(fixture, "/reading/" + passageId + "/exercises").at("/page/totalElements").asInt()).isEqualTo(1);

            var missing = response(fixture, "/reading/slug/m25-absent", null, 404);
            for (String path : List.of("/reading/slug/m25-private", "/reading/slug/m25-draft",
                    "/reading/slug/m25-withdrawn", "/reading/slug/m25-archived-passage",
                    "/exercises/slug/m25-exercise-stale", "/exercises/slug/m25-exercise-private",
                    "/exercises/slug/m25-exercise-draft", "/exercises/slug/m25-exercise-withdrawn",
                    "/exercises/slug/m25-exercise-archived", "/reading/" + id("passage", "m25-private") + "/exercises",
                    "/public/courses/" + id("course", "m25-inactive") + "/levels",
                    "/public/lessons/" + id("lesson", "m25-hidden-lesson"))) {
                assertThat(withoutTrace(response(fixture, path, COOKIES, 404).body()))
                        .isEqualTo(withoutTrace(missing.body()));
            }
            var withCookies = response(fixture, "/reading/" + passageId, COOKIES, 200);
            assertThat(JSON.readTree(withCookies.body())).isEqualTo(passage);
        }
    }

    @Test
    void exactPublicLoginHasNoStaffIdentityOrDirectDataAccess() throws Exception {
        try (var reader = reader()) {
            Connection lease = reader.pool().tryBorrow();
            assertThat(lease).isNotNull();
            try (var query = lease.createStatement(); var row = query.executeQuery("""
                    select session_user, current_user,
                      has_schema_privilege(current_user, 'identity', 'USAGE'),
                      has_schema_privilege(current_user, 'reading_staff', 'USAGE'),
                      has_schema_privilege(current_user, 'exercise_staff', 'USAGE'),
                      has_schema_privilege(current_user, 'publication_staff', 'USAGE'),
                      has_table_privilege(current_user,
                          (select c.oid from pg_catalog.pg_class c join pg_catalog.pg_namespace n
                           on n.oid = c.relnamespace where n.nspname = 'content_reading' and c.relname = 'marking'), 'SELECT'),
                      has_table_privilege(current_user,
                          (select c.oid from pg_catalog.pg_class c join pg_catalog.pg_namespace n
                           on n.oid = c.relnamespace where n.nspname = 'content_catalog' and c.relname = 'course'), 'INSERT')
                    """)) {
                assertThat(row.next()).isTrue();
                assertThat(row.getString(1)).isEqualTo(PublicReaderPool.LOGIN);
                assertThat(row.getString(2)).isEqualTo(PublicReaderPool.LOGIN);
                for (int column = 3; column <= 8; column++) {
                    assertThat(row.getBoolean(column)).as("effective privilege column %s", column).isFalse();
                    assertThat(row.wasNull()).as("fixture privilege target column %s exists", column).isFalse();
                }
            } finally {
                reader.pool().release(lease, true);
            }
        }
    }

    @Test
    void statementTimeoutRollsBackAndReturnsTheLeaseForSuccessfulRecovery() throws Exception {
        try (var reader = reader()) {
            var pool = reader.pool();
            var application = new PublicProjection(pool);
            try (var fixture = new PublicProjectionFixtureHttp(directory, application); var owner = owner()) {
                ok(fixture, "/public/courses");
                owner.setAutoCommit(false);
                try {
                    try (var lock = owner.createStatement()) {
                        lock.execute("lock table content_catalog.course in access exclusive mode");
                    }
                    long start = System.nanoTime();
                    response(fixture, "/public/courses", null, 503);
                    assertThat(milliseconds(System.nanoTime() - start)).isBetween(350.0, 2_000.0);
                    assertThat(application.metrics().pool().idle()).isEqualTo(8);
                } finally {
                    owner.rollback();
                }
                ok(fixture, "/public/courses");
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_PUBLIC_TIMING", matches = "true")
    void measuresPublicWireWorkloadsAndOverloadRecovery() throws Exception {
        assertThat(workload()).matches("all|normal-(?:[1-9]|10)|large|bundle|mix|saturation|recovery");
        assertThat(concurrency()).matches("all|2|8");
        assertThat(!concurrency().equals("2") || !List.of("saturation", "recovery").contains(workload()))
                .as("overload and recovery are concurrency-eight workloads").isTrue();
        try (var reader = reader()) {
            var pool = reader.pool();
            var application = new PublicProjection(pool, true);
            try (var fixture = new PublicProjectionFixtureHttp(directory, application, true)) {

                String course = "7d05bae7-eeeb-a2a4-da36-d523730e264c";
                String level = "02a4a7f4-28c3-fca2-2a3f-1f6b9136d8f7";
                String lesson = "84546a4e-cf15-1060-4baa-651b742f70e2";
                String large = "/reading/slug/m25-timing-large-passage";
                String bundle = "/reading/5e44e3c8-d264-2a76-0b7c-3b14239def62/exercises";
                var thresholds = new SoftAssertions();
                if (selected("bundle", 2) || selected("bundle", 8) || selected("mix", 2) || selected("mix", 8)) {
                    verifySeedShape(fixture, bundle, "/data", 4, thresholds);
                }
                if (selected("large", 2) || selected("large", 8)) {
                    verifySeedShape(fixture, large, "/data/paragraphs", 32, thresholds);
                }
                List<String> normal = List.of("/public/courses?q=m25-timing-course&page=99&size=50",
                        "/public/courses/" + course + "/levels", "/public/levels/" + level + "/lessons",
                        "/public/lessons/" + lesson + "?page=99&size=50", "/reading?q=m25-timing&page=99&size=50",
                        "/reading/" + id("passage", "m25-passage"), "/reading/slug/m25-passage",
                        "/exercises?q=m25-timing&page=99&size=50",
                        "/exercises/63077f74-a783-6d74-f490-9ea18fde5736", "/exercises/slug/m25-timing-exercise-00001-1");
                for (int workers : new int[] {2, 8}) {
                    for (int index = 0; index < normal.size(); index++) {
                        benchmark(fixture, application, "normal-" + (index + 1), workers, 100, 200,
                                List.of(normal.get(index)), 200, thresholds);
                    }
                    benchmark(fixture, application, "large", workers, 150, 250, List.of(large), 200, thresholds);
                    benchmark(fixture, application, "bundle", workers, 150, 250, List.of(bundle), 200, thresholds);
                    benchmark(fixture, application, "mix", workers, 150, 250,
                            List.of(normal.get(0), normal.get(4), normal.get(6), bundle, normal.get(7)), 200, thresholds);
                }

                if (selected("saturation", 8) || selected("recovery", 8)) {
                    measureSaturation(reader, fixture, application, thresholds);
                    benchmark(fixture, application, "recovery", 8, 100, 200, List.of("/public/courses"), 200, thresholds);
                    thresholds.assertThat(application.metrics().pool().idle()).as("recovery idle leases").isEqualTo(8);
                }
                thresholds.assertAll();
            }
        }
    }

    private void measureSaturation(ReaderFixture reader, PublicProjectionFixtureHttp fixture,
                                   PublicProjection application, SoftAssertions thresholds) throws Exception {
        var pool = reader.pool();
        var held = new ArrayList<Connection>();
        try {
            for (int slot = 0; slot < 8; slot++) {
                Connection connection = pool.tryBorrow();
                if (connection == null) {
                    thresholds.fail("Could not hold eight leases for overload diagnosis");
                    return;
                }
                held.add(connection);
            }
            var meters = reader.backing().getHikariPoolMXBean();
            thresholds.assertThat(meters.getActiveConnections()).as("active Hikari leases").isEqualTo(8);
            var maxWaiters = new AtomicInteger(meters.getThreadsAwaitingConnection());
            var before = application.metrics();
            try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
                var observation = sampler.scheduleAtFixedRate(() -> maxWaiters.accumulateAndGet(
                        meters.getThreadsAwaitingConnection(), Math::max), 0, 1, TimeUnit.MILLISECONDS);
                try {
                    benchmark(fixture, application, "saturation", 8, 50, Double.MAX_VALUE,
                            List.of("/public/courses"), 503, thresholds);
                } finally {
                    observation.cancel(false);
                }
            }
            maxWaiters.accumulateAndGet(meters.getThreadsAwaitingConnection(), Math::max);
            System.out.printf("M2.5 HTTP %s saturation hikariActive=%d hikariMaxWaiters=%d%n",
                    history, meters.getActiveConnections(), maxWaiters.get());
            thresholds.assertThat(maxWaiters.get()).as("Hikari waiters").isZero();
            var after = application.metrics();
            thresholds.assertThat(after.pool().checkouts()).as("saturation checkouts")
                    .isEqualTo(before.pool().checkouts());
            thresholds.assertThat(after.projectorCalls()).as("saturation SQL calls")
                    .isEqualTo(before.projectorCalls());
            if (selected("saturation", 8)) {
                thresholds.assertThat(after.pool().rejections() - before.pool().rejections())
                        .as("saturation admission rejections").isEqualTo(20 + SAMPLES);
            }
            thresholds.assertThat(after.pool().idle()).as("saturation idle leases").isZero();
        } finally {
            held.forEach(connection -> pool.release(connection, true));
        }
    }

    private void verifySeedShape(PublicProjectionFixtureHttp fixture, String path, String field,
                                 int expected, SoftAssertions thresholds) throws InterruptedException {
        try {
            var response = request(client, fixture, path, null);
            thresholds.assertThat(response.statusCode()).as("fixture seed status").isEqualTo(200);
            if (response.statusCode() == 200) {
                thresholds.assertThat(JSON.readTree(response.body()).at(field).size())
                        .as("fixture seed shape").isEqualTo(expected);
            }
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (Exception failure) {
            thresholds.fail("Unable to verify fixture seed shape");
        }
    }

    private static String workload() {
        return System.getenv().getOrDefault("BASE_TEST_M25_PUBLIC_WORKLOAD", "all");
    }

    private static String concurrency() {
        return System.getenv().getOrDefault("BASE_TEST_M25_PUBLIC_CONCURRENCY", "all");
    }

    private static boolean selected(String label, int workers) {
        return (workload().equals("all") || workload().equals(label))
                && (concurrency().equals("all") || concurrency().equals(Integer.toString(workers)));
    }

    private void benchmark(PublicProjectionFixtureHttp fixture, PublicProjection application, String label, int workers,
                           double p95Budget, double p99Budget, List<String> paths, int expected, SoftAssertions thresholds)
            throws Exception {
        if (!selected(label, workers)) return;
        var warmups = new ArrayList<Sample>();
        for (int i = 0; i < 20; i++) warmups.add(attempt(fixture, paths.get(i % paths.size()), null, expected));
        reportAttempts("warmup", label, workers, expected, warmups, application, thresholds);
        var before = application.metrics();
        var diagnosticBefore = application.diagnostics();
        var wireBefore = fixture.wireMetrics();
        var samples = new ArrayList<Sample>();
        try (var executor = Executors.newFixedThreadPool(workers)) {
            var tasks = new ArrayList<java.util.concurrent.Callable<List<Sample>>>();
            for (int worker = 0; worker < workers; worker++) {
                int startIndex = worker;
                tasks.add(() -> {
                    var shard = new ArrayList<Sample>();
                    for (int i = startIndex; i < SAMPLES; i += workers) {
                        shard.add(attempt(fixture, paths.get(i % paths.size()), i % 2 == 0 ? COOKIES : null, expected));
                    }
                    return shard;
                });
            }
            for (var future : executor.invokeAll(tasks)) samples.addAll(future.get());
        }
        thresholds.assertThat(samples).as("%s c=%s measured attempts", label, workers).hasSize(SAMPLES);
        reportAttempts("measured", label, workers, expected, samples, application, thresholds);
        var diagnosticAfter = application.diagnostics();
        var wireAfter = fixture.wireMetrics();
        var after = application.metrics();
        System.out.printf(java.util.Locale.ROOT, "M2.5 diagnostic %s %s c=%d stageTotalMs=%s "
                        + "failureCategories=%s writeAttempts=%d writeFailures=%d writeTotalMs=%.3f "
                        + "replacementsOpened=%d replacementFailures=%d%n",
                history, label, workers, millisDelta(diagnosticBefore.stageNanos(), diagnosticAfter.stageNanos()),
                delta(diagnosticBefore.failures(), diagnosticAfter.failures()), wireAfter.writes() - wireBefore.writes(),
                wireAfter.failures() - wireBefore.failures(), milliseconds(wireAfter.nanos() - wireBefore.nanos()),
                after.pool().replacementsOpened() - before.pool().replacementsOpened(),
                after.pool().replacementFailures() - before.pool().replacementFailures());
        var latency = samples.stream().filter(sample -> sample.status() != 0)
                .map(Sample::milliseconds).sorted().toList();
        if (latency.isEmpty()) return;
        int maxBytes = samples.stream().mapToInt(Sample::bytes).max().orElseThrow();
        double p95 = percentile(latency, .95);
        double p99 = percentile(latency, .99);
        System.out.printf(java.util.Locale.ROOT, "M2.5 HTTP %s %s n=%d c=%d p50=%.3f p95=%.3f p99=%.3f "
                        + "max=%.3f maxBytes=%d dbMean=%.3f serializeMean=%.3f checkoutMean=%.3f checkouts=%d calls=%d%n",
                history, label, latency.size(), workers, percentile(latency, .50), p95, p99, latency.getLast(), maxBytes,
                milliseconds(after.databaseNanos() - before.databaseNanos()) / SAMPLES,
                milliseconds(after.serializationNanos() - before.serializationNanos()) / SAMPLES,
                milliseconds(after.checkoutNanos() - before.checkoutNanos()) / SAMPLES,
                after.pool().checkouts() - before.pool().checkouts(), after.projectorCalls() - before.projectorCalls());
        thresholds.assertThat(p95).as("%s c=%s p95", label, workers).isLessThanOrEqualTo(p95Budget);
        thresholds.assertThat(p99).as("%s c=%s p99", label, workers).isLessThanOrEqualTo(p99Budget);
    }

    private Sample attempt(PublicProjectionFixtureHttp fixture, String path, String cookies, int expected)
            throws InterruptedException {
        long start = System.nanoTime();
        try {
            var result = request(client, fixture, path, cookies);
            double elapsed = milliseconds(System.nanoTime() - start);
            ClientError error = ClientError.NONE;
            try {
                checkResponse(path, result, result.statusCode());
            } catch (AssertionError invalidResponse) {
                error = ClientError.RESPONSE_CONTRACT;
            }
            UUID trace = result.statusCode() == expected && error == ClientError.NONE ? null : errorTrace(result);
            return new Sample(elapsed, result.body().length, result.statusCode(), error, trace);
        } catch (HttpTimeoutException timeout) {
            return new Sample(milliseconds(System.nanoTime() - start), 0, 0, ClientError.TIMEOUT, null);
        } catch (IOException unavailable) {
            return new Sample(milliseconds(System.nanoTime() - start), 0, 0, ClientError.TRANSPORT, null);
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (Exception unexpected) {
            return new Sample(milliseconds(System.nanoTime() - start), 0, 0, ClientError.CLIENT, null);
        }
    }

    private static UUID errorTrace(java.net.http.HttpResponse<byte[]> response) {
        if (response.statusCode() < 400 || response.body().length == 0 || response.body().length > 512) return null;
        try {
            JsonNode error = JSON.readTree(response.body());
            if (error == null) return null;
            String value = error.path("error").path("traceId").asText();
            UUID trace = UUID.fromString(value);
            return trace.toString().equals(value) ? trace : null;
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private void reportAttempts(String phase, String label, int workers, int expected, List<Sample> samples,
                                PublicProjection application, SoftAssertions thresholds) {
        var statuses = samples.stream().filter(sample -> sample.status() != 0)
                .collect(Collectors.groupingBy(Sample::status, TreeMap::new, Collectors.counting()));
        var errors = samples.stream().filter(sample -> sample.error() != ClientError.NONE)
                .collect(Collectors.groupingBy(Sample::error, TreeMap::new, Collectors.counting()));
        long unexpected = samples.stream().filter(sample -> sample.status() != expected
                || sample.error() != ClientError.NONE).count();
        System.out.printf("M2.5 attempts %s %s %s c=%d attempted=%d completed=%d statusCounts=%s errors=%s unexpected=%d%n",
                history, label, phase, workers, samples.size(), statuses.values().stream().mapToLong(Long::longValue).sum(),
                statuses, errors, unexpected);
        if (unexpected != 0) {
            var traceIds = samples.stream().map(Sample::trace).filter(java.util.Objects::nonNull)
                    .collect(Collectors.toSet());
            var matched = application.recentFailureTraces().stream()
                    .filter(trace -> traceIds.contains(trace.traceId())).limit(8).toList();
            if (!matched.isEmpty()) {
                System.out.printf("M2.5 unexpected failure traces %s %s %s c=%d %s%n",
                        history, label, phase, workers, matched);
            }
        }
        thresholds.assertThat(unexpected).as("%s %s c=%s unexpected attempts", label, phase, workers).isZero();
    }

    private static <K extends Comparable<K>> Map<K, Long> delta(Map<K, Long> before, Map<K, Long> after) {
        var result = new TreeMap<K, Long>();
        after.forEach((key, value) -> {
            long change = value - before.getOrDefault(key, 0L);
            if (change != 0) result.put(key, change);
        });
        return result;
    }

    private static <K extends Enum<K>> Map<K, Double> millisDelta(Map<K, Long> before, Map<K, Long> after) {
        var result = new TreeMap<K, Double>();
        delta(before, after).forEach((key, value) -> result.put(key, milliseconds(value)));
        return result;
    }

    private static double percentile(List<Double> sorted, double p) {
        return sorted.get((int) Math.ceil(sorted.size() * p) - 1);
    }

    private static double milliseconds(long nanoseconds) { return nanoseconds / 1_000_000.0; }
    private enum ClientError { NONE, TIMEOUT, TRANSPORT, RESPONSE_CONTRACT, CLIENT }
    private record Sample(double milliseconds, int bytes, int status, ClientError error, UUID trace) {}

    private JsonNode ok(PublicProjectionFixtureHttp fixture, String path) throws Exception {
        return JSON.readTree(response(fixture, path, null, 200).body());
    }

    private java.net.http.HttpResponse<byte[]> response(PublicProjectionFixtureHttp fixture, String path, String cookies,
                                                      int expected) throws Exception {
        var result = request(client, fixture, path, cookies);
        checkResponse(path, result, expected);
        return result;
    }

    private static void checkResponse(String path, java.net.http.HttpResponse<byte[]> result, int expected) {
        assertThat(result.statusCode()).as(path).isEqualTo(expected);
        assertThat(result.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(result.headers().firstValue("ETag")).isEmpty();
        assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(result.body().length).isLessThanOrEqualTo(PublicProjectionJson.MAX_BYTES);
        assertThat(new String(result.body(), StandardCharsets.UTF_8)).doesNotContain("PRIVATE_", "private-auth-sentinel",
                "private-preauth-sentinel", "currentVersionId", "acceptedAnswers", "correctOptionId", "sampleQuestions",
                "estimatedReadingMinutes");
    }

    private ReaderFixture reader() throws Exception {
        var config = new HikariConfig();
        config.setDataSource(source(PublicReaderPool.LOGIN, "BASE_TEST_M25_PUBLIC_PASSWORD"));
        config.setPoolName("m25-public-fixture");
        config.setMaximumPoolSize(PublicReaderPool.CAPACITY);
        config.setMinimumIdle(PublicReaderPool.CAPACITY);
        config.setConnectionTimeout(2_000);
        config.setReadOnly(true);
        var backing = new HikariDataSource(config);
        try {
            return new ReaderFixture(backing, new PublicReaderPool(backing));
        } catch (Exception failure) {
            backing.close();
            throw failure;
        }
    }

    private record ReaderFixture(HikariDataSource backing, PublicReaderPool pool) implements AutoCloseable {
        @Override
        public void close() {
            try {
                pool.close();
            } finally {
                backing.close();
            }
        }
    }

    private Connection owner() throws Exception {
        return source("postgres", "BASE_TEST_M25_OWNER_PASSWORD").getConnection();
    }

    private PGSimpleDataSource source(String login, String passwordEnvironment) {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(login);
        source.setPassword(System.getenv(passwordEnvironment));
        source.setConnectTimeout(2);
        source.setSocketTimeout(2);
        return source;
    }

    private static String id(String kind, String slug) throws Exception {
        String hex = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                .digest(bytes("m25:" + kind + ":" + slug)));
        return hex.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5");
    }
}

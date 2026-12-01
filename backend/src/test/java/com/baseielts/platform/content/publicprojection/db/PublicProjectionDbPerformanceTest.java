package com.baseielts.platform.content.publicprojection.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_PUBLIC_TIMING", matches = "true")
class PublicProjectionDbPerformanceTest {
    private static final String COURSE = "7d05bae7-eeeb-a2a4-da36-d523730e264c";
    private static final String LEVEL = "02a4a7f4-28c3-fca2-2a3f-1f6b9136d8f7";
    private static final String LESSON = "84546a4e-cf15-1060-4baa-651b742f70e2";
    private static final String PASSAGE = "5e44e3c8-d264-2a76-0b7c-3b14239def62";
    private static final int M = 120;
    private static final int WARM_UP = 20;
    private static final int MAX_BYTES = 768 * 1024;
    private static final List<Workload> WORKLOADS = List.of(
        one("course-list", "catalog_courses(0,20,null)"),
        one("course-search-deep", "catalog_courses(99,50,'timing')"),
        one("level-list", "catalog_levels('" + COURSE + "'::uuid,0,20,null)"),
        one("lesson-list", "catalog_lessons('" + LEVEL + "'::uuid,0,20,null)"),
        one("lesson-detail", "lesson_reading('" + LESSON + "'::uuid,0,20)"),
        one("lesson-detail-deep", "lesson_reading('" + LESSON + "'::uuid,99,50)"),
        one("passage-list", "passage_list(0,20,null,null)"),
        one("passage-search-deep", "passage_list(99,50,'timing',null)"),
        one("passage-detail", "passage_detail_by_slug('m25-timing-passage-00002')"),
        one("large-passage", "passage_detail_by_id('" + PASSAGE + "'::uuid)"),
        one("exercise-list", "exercise_list(null,0,20,null)"),
        one("exercise-detail", "exercise_detail_by_slug('m25-timing-exercise-00001-1')"),
        one("four-exercise-visibility", "exercise_list('" + PASSAGE + "'::uuid,0,20,null)"),
        new Workload("anonymous-mix", List.of("catalog_courses(0,20,null)", "passage_list(0,20,null,null)",
            "passage_detail_by_slug('m25-timing-passage-00002')", "exercise_list(null,0,20,null)",
            "lesson_reading('" + LESSON + "'::uuid,0,20)")));

    @Test
    void recordsJdbcAndTransactionQuantilesByHistoryAndConcurrency() throws Exception {
        String mode = System.getenv("BASE_TEST_M25_PUBLIC_MODE");
        for (int concurrency : List.of(2, 8)) {
            for (Workload work : WORKLOADS) {
                List<Sample> samples = run(work, concurrency);
                assertEquals(M, samples.size());
                var sql = samples.stream().map(Sample::jdbc).sorted().toList();
                var tx = samples.stream().map(Sample::transaction).sorted().toList();
                System.out.printf(Locale.ROOT,
                    "M25 JDBC fixture=%s workload=%s c=%d n=%d failures=0 jdbc_ms=%s tx_ms=%s max_payload_bytes=%d%n",
                    mode, work.name(), concurrency, samples.size(), distribution(sql), distribution(tx),
                    samples.stream().mapToInt(Sample::bytes).max().orElseThrow());
            }
        }
    }

    @Test
    void capturesProjectorAndNestedPostgresPlansSeparately() throws Exception {
        try (var database = connect(true); var statement = database.createStatement()) {
            statement.execute("load 'auto_explain'");
            statement.execute("""
                set auto_explain.log_min_duration=0;
                set auto_explain.log_nested_statements=on;
                set auto_explain.log_analyze=on;
                set auto_explain.log_timing=off;
                set auto_explain.log_buffers=on;
                set auto_explain.log_parameter_max_length=0;
                set auto_explain.log_level=notice;
                set role content_public_reader
                """);
            for (Workload work : WORKLOADS) {
                if (work.calls().size() != 1) continue;  // Each mixed member already has its own plan.
                statement.clearWarnings();
                try (var rows = statement.executeQuery(
                    "explain (analyze,buffers,format text) select public_projection." + work.calls().getFirst())) {
                    System.out.println("M25 PLAN " + System.getenv("BASE_TEST_M25_PUBLIC_MODE") + " " + work.name());
                    while (rows.next()) System.out.println(rows.getString(1));
                }
                var notice = statement.getWarnings();
                assertNotNull(notice, "Expected nested PostgreSQL plan");
                for (; notice != null; notice = notice.getNextWarning()) System.out.println(notice.getMessage());
            }
        }
    }


    private static final String EXACT_TRANSACTION = """
        SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY;
        SET LOCAL statement_timeout = '500ms';
        SET LOCAL transaction_timeout = '1s'
        """;
    private static final List<ExactWorkload> EXACT_WORKLOADS = List.of(
        new ExactWorkload("large-passage-slug", "passage_detail_by_slug(?::text)",
            new Object[]{"m25-timing-large-passage"}),
        new ExactWorkload("passage-search-page-99", "passage_list(?::integer,?::integer,?::text,?::uuid)",
            new Object[]{99, 50, "m25-timing", null}));

    @Test
    void capturesExactHttpProjectionDatabaseForensics() throws Exception {
        String history = System.getenv("BASE_TEST_M25_PUBLIC_MODE");
        assertTrue("fresh".equals(history) || "upgrade".equals(history));
        boolean allSucceeded = true;
        for (var workload : EXACT_WORKLOADS) {
            for (int concurrency : List.of(2, 8)) {
                allSucceeded &= runExactSeries(history, workload, concurrency);
            }
        }
        captureExactPlans(history);
        assertTrue(allSucceeded, "See phase and SQLSTATE evidence for failed samples");
    }

    private static boolean runExactSeries(String history, ExactWorkload workload, int concurrency) throws Exception {
        var warmed = new CountDownLatch(concurrency);
        var start = new CountDownLatch(1);
        try (var observer = connect(true); var executor = Executors.newFixedThreadPool(concurrency)) {
            List<Future<List<ExactSample>>> futures = new ArrayList<>();
            for (int worker = 0; worker < concurrency; worker++) {
                int slot = worker;
                futures.add(executor.submit(() -> {
                    try (var connection = connect(false)) {
                        connection.setReadOnly(true);
                        List<ExactSample> samples = new ArrayList<>();
                        try {
                            for (int i = slot; i < WARM_UP; i += concurrency) {
                                samples.add(exactCall(connection, workload, true));
                            }
                        } finally {
                            warmed.countDown();
                        }
                        assertTrue(start.await(30, TimeUnit.SECONDS));
                        for (int i = slot; i < M; i += concurrency) {
                            samples.add(exactCall(connection, workload, false));
                        }
                        return samples;
                    }
                }));
            }
            long[] before;
            try {
                assertTrue(warmed.await(30, TimeUnit.SECONDS), "Exact projection warmups did not complete");
                before = databaseCounters(observer);
            } finally {
                start.countDown();
            }
            List<ExactSample> samples = new ArrayList<>();
            for (var future : futures) samples.addAll(future.get(60, TimeUnit.SECONDS));
            long[] after = databaseCounters(observer);
            assertEquals(WARM_UP, samples.stream().filter(ExactSample::warmup).count());
            List<ExactSample> measured = samples.stream().filter(s -> !s.warmup()).toList();
            assertEquals(M, measured.size());
            List<ExactSample> successful = measured.stream().filter(s -> s.failure() == null).toList();
            long warmFailures = samples.stream().filter(s -> s.warmup() && s.failure() != null).count();
            String label = history + " " + workload.name() + " c=" + concurrency;
            System.out.printf(Locale.ROOT, "M25 EXACT %s n=%d successful=%d warmFailures=%d payloadMin=%d payloadMax=%d%n",
                label, measured.size(), successful.size(), warmFailures,
                successful.stream().mapToInt(ExactSample::bytes).min().orElse(0),
                successful.stream().mapToInt(ExactSample::bytes).max().orElse(0));
            for (Phase phase : Phase.values()) {
                var times = successful.stream().map(s -> s.nanos()[phase.ordinal()]).sorted().toList();
                if (!times.isEmpty()) System.out.printf(Locale.ROOT, "M25 EXACT PHASE %s %s p50/p95/p99/max=%s%n",
                    label, phase, distribution(times));
            }
            samples.stream().filter(s -> s.failure() != null)
                .collect(Collectors.groupingBy(s -> (s.warmup() ? "warmup " : "measured ") + s.failure(),
                    TreeMap::new, Collectors.counting()))
                .forEach((failure, count) -> System.out.printf(Locale.ROOT,
                    "M25 EXACT FAILURE %s %s count=%d%n", label, failure, count));
            System.out.printf(Locale.ROOT,
                "M25 EXACT DB DELTA %s commits=%d rollbacks=%d blksRead=%d blksHit=%d tempFiles=%d tempBytes=%d%n",
                label, after[0] - before[0], after[1] - before[1], after[2] - before[2], after[3] - before[3],
                after[4] - before[4], after[5] - before[5]);
            return successful.size() == M && warmFailures == 0;
        }
    }

    private static ExactSample exactCall(Connection db, ExactWorkload work, boolean warmup) {
        long[] durations = new long[Phase.values().length];
        long began = System.nanoTime();
        Phase phase = Phase.SETUP;
        int bytes = 0;
        try {
            db.setAutoCommit(false);
            try (var settings = db.createStatement()) {
                settings.execute(EXACT_TRANSACTION);
            }
            durations[Phase.SETUP.ordinal()] = System.nanoTime() - began;

            phase = Phase.PREPARE;
            long started = System.nanoTime();
            try (var statement = db.prepareStatement(work.sql())) {
                bindExact(statement, work);
                durations[Phase.PREPARE.ordinal()] = System.nanoTime() - started;

                phase = Phase.EXECUTE;
                started = System.nanoTime();
                try (var rows = statement.executeQuery()) {
                    durations[Phase.EXECUTE.ordinal()] = System.nanoTime() - started;
                    phase = Phase.ROW;
                    started = System.nanoTime();
                    byte[] payload = rows.next() ? rows.getBytes(1) : null;
                    if (payload == null || payload.length <= 1 || payload.length > MAX_BYTES || rows.next()) {
                        throw new IllegalStateException("Unexpected fixture projection shape");
                    }
                    bytes = payload.length;
                    durations[Phase.ROW.ordinal()] = System.nanoTime() - started;
                    phase = Phase.CLOSE;
                    started = System.nanoTime();
                }
            }
            durations[Phase.CLOSE.ordinal()] = System.nanoTime() - started;

            phase = Phase.COMMIT;
            started = System.nanoTime();
            db.commit();
            durations[Phase.COMMIT.ordinal()] = System.nanoTime() - started;
            phase = Phase.RESET;
            started = System.nanoTime();
            db.setAutoCommit(true);
            durations[Phase.RESET.ordinal()] = System.nanoTime() - started;
            durations[Phase.TOTAL.ordinal()] = System.nanoTime() - began;
            return new ExactSample(warmup, durations, bytes, null);
        } catch (SQLException | IllegalStateException failure) {
            String code = failure instanceof SQLException sql ? sqlState(sql) : "FIXTURE_OUTPUT";
            if (phase != Phase.RESET) {
                try {
                    db.rollback();
                    db.setAutoCommit(true);
                } catch (SQLException cleanup) {
                    code += "/cleanup=" + sqlState(cleanup);
                }
            }
            return new ExactSample(warmup, durations, bytes, phase + "/" + code);
        }
    }

    private static String sqlState(SQLException failure) {
        String state = failure.getSQLState();
        return state != null && state.matches("[0-9A-Z]{5}") ? state : "UNAVAILABLE";
    }

    private static void bindExact(PreparedStatement statement, ExactWorkload work) throws SQLException {
        for (int index = 0; index < work.arguments().length; index++) {
            statement.setObject(index + 1, work.arguments()[index]);
        }
    }

    private static long[] databaseCounters(Connection observer) throws SQLException {
        try (var statement = observer.createStatement();
             var counters = statement.executeQuery("""
                 select xact_commit, xact_rollback, blks_read, blks_hit, temp_files, temp_bytes
                 from pg_catalog.pg_stat_database where datname=pg_catalog.current_database()
                 """)) {
            assertTrue(counters.next());
            long[] result = new long[6];
            for (int index = 0; index < result.length; index++) result[index] = counters.getLong(index + 1);
            return result;
        }
    }

    private static void captureExactPlans(String history) throws SQLException {
        try (var database = connect(true); var config = database.createStatement()) {
            config.execute("load 'auto_explain'");
            config.execute("""
                set auto_explain.log_min_duration=0;
                set auto_explain.log_nested_statements=on;
                set auto_explain.log_analyze=on;
                set auto_explain.log_timing=off;
                set auto_explain.log_buffers=on;
                set auto_explain.log_parameter_max_length=0;
                set auto_explain.log_level=notice;
                set role content_public_reader
                """);
            for (var workload : EXACT_WORKLOADS) {
                database.setAutoCommit(false);
                config.execute(EXACT_TRANSACTION);
                try (var statement = database.prepareStatement("""
                    explain (analyze,buffers,settings,timing off,summary on,format text)
                    """ + workload.sql())) {
                    bindExact(statement, workload);
                    try (var rows = statement.executeQuery()) {
                        System.out.println("M25 EXACT PLAN " + history + " " + workload.name());
                        while (rows.next()) System.out.println(rows.getString(1));
                    }
                    var notice = statement.getWarnings();
                    assertNotNull(notice, "Expected nested PostgreSQL plan");
                    for (; notice != null; notice = notice.getNextWarning()) System.out.println(notice.getMessage());
                }
                database.commit();
                database.setAutoCommit(true);
            }
        }
    }

    private enum Phase { SETUP, PREPARE, EXECUTE, ROW, CLOSE, COMMIT, RESET, TOTAL }

    private record ExactSample(boolean warmup, long[] nanos, int bytes, String failure) {}

    private record ExactWorkload(String name, String call, Object[] arguments) {
        String sql() {
            return "with projected as materialized (select public_projection." + call + "::text as payload) "
                + "select case when payload is null then null when octet_length(payload) <= "
                + MAX_BYTES + " then payload else '!' end from projected";
        }
    }

    private static List<Sample> run(Workload work, int concurrency) throws Exception {
        var ready = new CyclicBarrier(concurrency);
        try (var executor = Executors.newFixedThreadPool(concurrency)) {
            List<Future<List<Sample>>> futures = new ArrayList<>();
            for (int worker = 0; worker < concurrency; worker++) {
                int slot = worker;
                futures.add(executor.submit(() -> {
                    try (var database = connect(false); var setup = database.createStatement()) {
                        setup.execute("set statement_timeout='500ms'; set transaction_timeout='1s'");
                        database.setReadOnly(true);
                        database.setAutoCommit(false);
                        for (int i = slot; i < WARM_UP; i += concurrency) call(database, work, i);
                        ready.await(30, TimeUnit.SECONDS);
                        List<Sample> samples = new ArrayList<>();
                        for (int i = slot; i < M; i += concurrency) samples.add(call(database, work, i));
                        return samples;
                    }
                }));
            }
            List<Sample> all = new ArrayList<>();
            for (var future : futures) all.addAll(future.get(60, TimeUnit.SECONDS));
            return all;
        }
    }

    private static Sample call(Connection database, Workload work, int ordinal) throws SQLException {
        String call = work.calls().get(ordinal % work.calls().size());
        long started = System.nanoTime();
        String payload;
        try (PreparedStatement statement = database.prepareStatement("select public_projection." + call);
             var rows = statement.executeQuery()) {
            assertTrue(rows.next());
            payload = rows.getString(1);
            assertNotNull(payload, work.name());
        }
        long beforeCommit = System.nanoTime();
        database.commit();
        long afterCommit = System.nanoTime();
        int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(bytes <= MAX_BYTES, work.name());
        return new Sample(beforeCommit - started, afterCommit - started, bytes);
    }

    private static Connection connect(boolean owner) throws SQLException {
        String url = System.getenv("BASE_TEST_M25_PUBLIC_URL");
        assertTrue(url != null && url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/m25_public_(fresh|upgrade)_[a-f0-9]{32}"));
        return DriverManager.getConnection(url, owner ? "postgres" : "content_public_reader",
            System.getenv(owner ? "BASE_TEST_M25_OWNER_PASSWORD" : "BASE_TEST_M25_PUBLIC_PASSWORD"));
    }

    private static String distribution(List<Long> samples) {
        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f/%.3f",
            percentile(samples, .50), percentile(samples, .95), percentile(samples, .99), percentile(samples, 1));
    }

    private static double percentile(List<Long> values, double p) {
        return values.get((int) Math.ceil(p * values.size()) - 1) / 1_000_000d;
    }

    private static Workload one(String name, String call) {
        return new Workload(name, List.of(call));
    }

    private record Workload(String name, List<String> calls) {}
    private record Sample(long jdbc, long transaction, int bytes) {}
}

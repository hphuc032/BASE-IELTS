package com.baseielts.platform.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;

import static com.baseielts.platform.identity.PublicationStaffApiPostgresTest.largeExercise;
import static com.baseielts.platform.identity.PublicationStaffApiPostgresTest.largePassage;
import static com.baseielts.platform.identity.PublicationStaffApiPostgresTest.pointer;
import static com.baseielts.platform.identity.PublicationStaffApiPostgresTest.publishUrl;
import static com.baseielts.platform.identity.PublicationStaffApiPostgresTest.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PublicationPo22Benchmark {
    private static final String PASSAGES = "/api/v1/teacher/reading/";
    private static final String EXERCISES = "/api/v1/teacher/exercises/";
    private static final int MAX_EXERCISE_BYTES = 512 * 1024;
    private static final int MAX_BUNDLE_BYTES = 2 * 1024 * 1024;
    private static final int WARM_UP_PAIRS = 5;
    private static final int MEASURED_PAIRS = 60;
    private static final ObjectMapper JSON = new ObjectMapper();

    private PublicationPo22Benchmark() {}

    static void run(HttpClient client, JdbcTemplate fixtureOwner, String base, AuthSessions.Prepared first,
                    AuthSessions.Prepared second, Meter readerMeter, Meter publisherMeter) throws Exception {
        var workloads = new LinkedHashMap<String, Samples>();
        var actors = List.of(first, second);
        var failures = new ArrayList<String>();
        var setupConfig = new HikariConfig();
        setupConfig.setPoolName("PublicationFixtureSetup");
        setupConfig.setDataSource(Objects.requireNonNull(fixtureOwner.getDataSource()));
        setupConfig.setMaximumPoolSize(1);
        setupConfig.setMinimumIdle(1);
        try (var setupPool = new HikariDataSource(setupConfig);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var owner = new JdbcTemplate(setupPool);
            for (int round = 0; round < WARM_UP_PAIRS + MEASURED_PAIRS; round++) {
                Map<String, Samples> series = round < WARM_UP_PAIRS ? new LinkedHashMap<>() : workloads;
                var passages = actors.stream().map(actor -> largePassage(owner, actor.binding().account)).toList();
                pair(executor, series, "passage-publish", 200, publisherMeter,
                    slot -> request(client, publishUrl(base, PASSAGES, passages.get(slot)),
                        "POST", actors.get(slot), true, UUID.randomUUID(), 1, "{}"));

                var exercises = new ArrayList<PublicationStaffApiPostgresTest.Draft>();
                var bundles = new ArrayList<PublicationStaffApiPostgresTest.Draft>();
                var bodies = new ArrayList<String>();
                var bundleOperations = List.of(UUID.randomUUID(), UUID.randomUUID());
                for (int slot = 0; slot < 2; slot++) {
                    UUID account = actors.get(slot).binding().account;
                    var exercise = largeExercise(owner, account, passages.get(slot));
                    sizeGraph(owner, exercise.edition(), MAX_EXERCISE_BYTES);
                    exercises.add(exercise);
                    var passage = largePassage(owner, account);
                    bundles.add(passage);
                    int passageBytes = owner.queryForObject("select content_publisher.validate_passage(?)",
                        Integer.class, passage.edition());
                    var body = JSON.createObjectNode();
                    var members = body.putArray("bundle");
                    for (int member = 0; member < 4; member++) {
                        var included = largeExercise(owner, account, passage);
                        int required = member == 3 ? MAX_BUNDLE_BYTES - 3 * MAX_EXERCISE_BYTES - passageBytes
                            : MAX_EXERCISE_BYTES;
                        sizeGraph(owner, included.edition(), required);
                        members.addObject().put("stableId", included.root().toString())
                            .put("editionId", included.edition().toString()).put("expectedRevision", 1);
                    }
                    bodies.add(body.toString());
                }

                pair(executor, series, "exercise-publish", 200, publisherMeter,
                    slot -> request(client, publishUrl(base, EXERCISES, exercises.get(slot)),
                        "POST", actors.get(slot), true, UUID.randomUUID(), 1, "{}"));
                pair(executor, series, "bundle-publish", 200, publisherMeter,
                    slot -> request(client, publishUrl(base, PASSAGES, bundles.get(slot)),
                        "POST", actors.get(slot), true, bundleOperations.get(slot), 1, bodies.get(slot)));
                pair(executor, series, "reconciliation", 200, readerMeter,
                    slot -> request(client, base + PASSAGES + bundles.get(slot).root()
                        + "/publications?operationId=" + bundleOperations.get(slot),
                        "GET", actors.get(slot), false, null, null, null));
                pair(executor, series, "history", 200, readerMeter,
                    slot -> request(client, base + PASSAGES + bundles.get(slot).root() + "/publications",
                        "GET", actors.get(slot), false, null, null, null));
                pair(executor, series, "withdraw", 204, publisherMeter,
                    slot -> request(client, base + EXERCISES + exercises.get(slot).root() + "/withdraw",
                        "POST", actors.get(slot), true, null, null, pointer(exercises.get(slot).edition())));
                pair(executor, series, "archive", 204, publisherMeter,
                    slot -> request(client, base + PASSAGES + bundles.get(slot).root() + "/archive",
                        "POST", actors.get(slot), true, null, null, pointer(bundles.get(slot).edition())));
                int measured = round + 1 - WARM_UP_PAIRS;
                if (measured == 0 || measured > 0 && measured % 10 == 0) {
                    System.out.printf("PO-22 fixture progress: %d/%d measured pairs after warm-up%n",
                        measured, MEASURED_PAIRS);
                }
            }
        }

        System.out.println("PO-22 maximum-size independent-root series: 32 Passage paragraphs, two translations each, "
            + "20 Exercise groups, 100 questions, 100 Evidence rows, 524288 standalone bytes, "
            + "four Exercise members and 2097152 aggregate bytes.");
        workloads.forEach((name, samples) -> {
            samples.report(name);
            switch (name) {
                case "exercise-publish" -> samples.check(name, 150, 250, failures);
                case "bundle-publish" -> samples.check(name, 250, 400, failures);
                case "reconciliation" -> samples.check(name, 100, 200, failures);
                case "archive", "withdraw" -> samples.check(name, 200, 350, failures);
                default -> { }
            }
        });
        assertTrue(failures.isEmpty(), () -> String.join("; ", failures));
    }

    private static void pair(java.util.concurrent.ExecutorService executor, Map<String, Samples> results,
                             String name, int expected, Meter meter, ProfileRequest action) throws Exception {
        var samples = results.computeIfAbsent(name, key -> new Samples());
        var ready = new CountDownLatch(2);
        meter.active = samples;
        try {
            List<Future<Long>> tasks = new ArrayList<>();
            for (int slot = 0; slot < 2; slot++) {
                int index = slot;
                tasks.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(3, TimeUnit.SECONDS));
                    long start = System.nanoTime();
                    var response = action.request(index);
                    long elapsed = System.nanoTime() - start;
                    assertEquals(expected, response.statusCode(), () -> name + " " + response.body());
                    return elapsed;
                }));
            }
            for (var task : tasks) {
                samples.http.add(task.get(8, TimeUnit.SECONDS));
            }
        } finally {
            meter.active = null;
        }
    }

    private static void sizeGraph(JdbcTemplate owner, UUID edition, int target) {
        var size = """
            select exercise_staff.compact_size(jsonb_strip_nulls(jsonb_build_object(
                'title', title, 'summary', summary, 'visibility', visibility,
                'passageVersionId', passage_version_id, 'availableModes', available_modes,
                'examDurationSeconds', exam_duration_seconds,
                'groups', exercise_staff.draft_graph(id, false))))
            from content_reading.exercise_versions where id=?
            """;
        int remaining = target - owner.queryForObject(size, Integer.class, edition);
        assertTrue(remaining > 0);
        owner.update("""
            with slots as (
                select id,row_number() over (order by id) as rn
                from content_reading.questions where exercise_version_id=?
            )
            update content_reading.explanations x
            set explanation = x.explanation || repeat('e',
                greatest(0, least(4000-length(x.explanation), ? - (rn - 1) * (4000-length(x.explanation))))::int)
            from slots where x.question_id=slots.id
            """, edition, remaining);
        remaining = target - owner.queryForObject(size, Integer.class, edition);
        owner.update("""
            with slots as (
                select id,row_number() over (order by id) as rn
                from content_reading.questions where exercise_version_id=?
            )
            update content_reading.questions q
            set prompt = q.prompt || repeat('p', greatest(0, least(1900, ? - (rn - 1) * 1900))::int)
            from slots where q.id=slots.id
            """, edition, remaining);
        assertEquals(target, owner.queryForObject(size, Integer.class, edition));
    }

    private static double percentile(List<Long> values, double fraction) {
        var sorted = values.stream().sorted().toList();
        return sorted.get((int) Math.ceil(sorted.size() * fraction) - 1) / 1_000_000d;
    }

    @FunctionalInterface
    private interface ProfileRequest {
        HttpResponse<String> request(int slot) throws Exception;
    }

    private static final class Samples {
        private final List<Long> http = new ArrayList<>();
        private final ConcurrentLinkedQueue<Observation> jdbc = new ConcurrentLinkedQueue<>();

        private void report(String name) {
            assertEquals(120, http.size());
            assertEquals(http.size(), jdbc.size());
            int low = jdbc.stream().mapToInt(Observation::statements).min().orElseThrow();
            int high = jdbc.stream().mapToInt(Observation::statements).max().orElseThrow();
            System.out.printf(Locale.ROOT,
                "PO-22 HTTP %s n=%d c=2 p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms failures=0%n",
                name, http.size(), percentile(http, .50), percentile(http, .95), percentile(http, .99),
                percentile(http, 1));
            System.out.printf(Locale.ROOT,
                "PO-22 JDBC %s checkout-p95=%.3fms transaction-through-commit-p95=%.3fms "
                    + "statement-time-p95=%.3fms scoped-routine-p95=%.3fms non-JDBC-residual-p95=%.3fms statements=%d..%d%n",
                name, jdbcP95(Observation::checkout), jdbcP95(Observation::transaction), jdbcP95(Observation::sql),
                jdbcP95(Observation::scopedRoutine), jdbcP95(Observation::residual), low, high);
            var observed = jdbc.stream().map(sample -> List.of(sample.checkout(), sample.transaction(), sample.sql(),
                sample.scopedRoutine(), sample.residual(), sample.statements())).toList();
            System.out.printf("PO-22 RAW %s unit=ns http=%s "
                + "jdbcColumns=[checkout,transaction,statementsTime,scopedRoutine,nonJdbcResidual,statementCount] jdbc=%s%n",
                name, http, observed);
        }

        private double jdbcP95(ToLongFunction<Observation> field) {
            return percentile(jdbc.stream().mapToLong(field).boxed().toList(), .95);
        }

        private void check(String name, double p95, double p99, List<String> failures) {
            double actual95 = percentile(http, .95);
            double actual99 = percentile(http, .99);
            if (actual95 > p95 || actual99 > p99) {
                failures.add(String.format(Locale.ROOT, "%s p95 %.3f > %.0f or p99 %.3f > %.0f",
                    name, actual95, p95, actual99, p99));
            }
        }
    }

    private record Observation(long checkout, long transaction, long sql, long scopedRoutine, long residual,
                               int statements) {}

    static final class Meter extends DelegatingDataSource {
        private volatile Samples active;

        Meter(HikariDataSource pool) {
            super(pool);
        }

        @Override
        public Connection getConnection() throws SQLException {
            var series = active;
            long before = System.nanoTime();
            var connection = super.getConnection();
            if (series == null) {
                return connection;
            }
            var observation = new Transaction(connection, series, System.nanoTime() - before);
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, observation::connectionCall);
        }
    }

    private static final class Transaction {
        private final Connection connection;
        private final Samples samples;
        private final long checkout;
        private long started;
        private long jdbc;
        private long sql;
        private long routine;
        private int statements;

        private Transaction(Connection connection, Samples samples, long checkout) {
            this.connection = connection;
            this.samples = samples;
            this.checkout = checkout;
        }

        private Object connectionCall(Object ignored, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("setAutoCommit".equals(name) && Boolean.FALSE.equals(args[0])) {
                started = System.nanoTime();
            }
            long before = System.nanoTime();
            var result = invoke(connection, method, args);
            if (started == 0) {
                return result;
            }
            long after = System.nanoTime();
            jdbc += after - before;
            if ("commit".equals(name)) {
                samples.jdbc.add(new Observation(checkout, after - started, sql, routine, after - started - jdbc,
                    statements));
                started = 0;
            } else if (result instanceof Statement statement) {
                String statementSql = args != null && args.length > 0 && args[0] instanceof String text ? text : "";
                Class<?> type = statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, called, arguments) -> statementCall(statement, statementSql, called, arguments));
            }
            return result;
        }

        private Object statementCall(Statement statement, String query, Method method, Object[] args) throws Throwable {
            long before = System.nanoTime();
            try {
                return invoke(statement, method, args);
            } finally {
                long elapsed = System.nanoTime() - before;
                jdbc += elapsed;
                if (method.getName().startsWith("execute")) {
                    sql += elapsed;
                    statements++;
                    if (query.contains("publication_staff.") || query.contains("content_publisher.")) {
                        routine += elapsed;
                    }
                }
            }
        }

        private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }
    }
}

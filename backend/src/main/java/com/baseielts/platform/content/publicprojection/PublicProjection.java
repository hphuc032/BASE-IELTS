package com.baseielts.platform.content.publicprojection;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

import static com.baseielts.platform.content.publicprojection.PublicDtos.*;

/** Fixture callers can exercise the application boundary explicitly. This class registers no handlers or beans. */
final class PublicProjection {
    private static final int MAX_FAILURE_TRACES = 64;
    private static final String TRANSACTION = """
            SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY;
            SET LOCAL statement_timeout = '500ms';
            SET LOCAL transaction_timeout = '1s'
            """;
    private final PublicReaderPool pool;
    private final LongAdder projectorCalls = new LongAdder();
    private final LongAdder databaseNanos = new LongAdder();
    private final LongAdder serializationNanos = new LongAdder();
    private final LongAdder checkoutNanos = new LongAdder();

    private final boolean diagnostic;
    private final EnumMap<Stage, LongAdder> stageNanos = new EnumMap<>(Stage.class);
    private final EnumMap<Stage, EnumMap<Failure, LongAdder>> failures = new EnumMap<>(Stage.class);
    private final ArrayDeque<FailureTrace> failureTraces = new ArrayDeque<>();

    PublicProjection(PublicReaderPool pool) {
        this(pool, false);
    }

    PublicProjection(PublicReaderPool pool, boolean diagnostic) {
        this.pool = pool;
        this.diagnostic = diagnostic;
        if (diagnostic) {
            for (Stage stage : Stage.values()) {
                stageNanos.put(stage, new LongAdder());
                var categories = new EnumMap<Failure, LongAdder>(Failure.class);
                for (Failure failure : Failure.values()) categories.put(failure, new LongAdder());
                failures.put(stage, categories);
            }
        }
    }

    ResponseEntity<byte[]> read(PublicQuery.Read read, String target, Map<String, String[]> parameters) {
        final PublicQuery query;
        long parseStarted = clock();
        try {
            query = PublicQuery.parse(read, target, parameters);
        } catch (IllegalArgumentException invalid) {
            recordRequestParse(parseStarted);
            return requestParseError();
        }
        recordRequestParse(parseStarted);

        long start = System.nanoTime();
        Connection connection = pool.tryBorrow();
        long elapsed = System.nanoTime() - start;
        checkoutNanos.add(elapsed);
        if (diagnostic) stageNanos.get(Stage.ACQUIRE).add(elapsed);
        if (connection == null) {
            return diagnosedError(503, Stage.ACQUIRE, Failure.ADMISSION);
        }
        boolean reusable = false;
        Stage stage = Stage.SETUP;
        long phaseStarted = clock();
        try {
            connection.setAutoCommit(false);
            try (var settings = connection.createStatement()) {
                settings.execute(TRANSACTION);
            }
            phaseStarted = advance(stage, phaseStarted);
            stage = Stage.PROJECT;
            byte[] raw = project(connection, query);
            phaseStarted = advance(stage, phaseStarted);
            final ResponseEntity<byte[]> result;
            if (raw == null) {
                stage = Stage.DECODE;
                result = query.read.allowsMissing() ? error(404)
                        : diagnosedError(503, stage, Failure.MISSING_PROJECTION);
            } else {
                stage = Stage.DECODE;
                Object decoded = PublicProjectionJson.decode(raw, query.read.projection);
                query.verify(decoded);
                phaseStarted = advance(stage, phaseStarted);
                stage = Stage.ENCODE;
                start = System.nanoTime();
                result = response(200, PublicProjectionJson.encode(decoded));
                serializationNanos.add(System.nanoTime() - start);
            }
            phaseStarted = advance(stage, phaseStarted);
            stage = Stage.COMMIT;
            connection.commit();
            phaseStarted = advance(stage, phaseStarted);
            stage = Stage.RESET;
            connection.setAutoCommit(true);
            advance(stage, phaseStarted);
            reusable = true;
            return result;
        } catch (SQLException sql) {
            advance(stage, phaseStarted);
            reusable = diagnosedRecovery(connection);
            return diagnosedError("PP001".equals(sql.getSQLState()) ? 400 : 503,
                    stage, Failure.sql(sql.getSQLState()));
        } catch (RuntimeException unexpected) {
            advance(stage, phaseStarted);
            reusable = diagnosedRecovery(connection);
            Failure failure = unexpected instanceof PublicProjectionJson.SizeLimit ? Failure.SIZE_LIMIT : switch (stage) {
                case DECODE -> Failure.PROJECTION_VALIDATION;
                case ENCODE -> Failure.SERIALIZATION;
                default -> Failure.APPLICATION;
            };
            return diagnosedError(503, stage, failure);
        } finally {
            long releaseStarted = clock();
            if (!reusable) recordFailure(Stage.RELEASE, Failure.LEASE_RETIRED);
            pool.release(connection, reusable);
            advance(Stage.RELEASE, releaseStarted);
        }
    }

    private boolean diagnosedRecovery(Connection connection) {
        long started = clock();
        boolean reusable = recover(connection);
        advance(Stage.ROLLBACK, started);
        return reusable;
    }

    long clock() { return diagnostic ? System.nanoTime() : 0; }

    void recordRequestParse(long started) { advance(Stage.PARSE, started); }

    ResponseEntity<byte[]> requestParseError() { return diagnosedError(400, Stage.PARSE, Failure.INPUT); }

    private long advance(Stage stage, long started) {
        if (!diagnostic) return 0;
        long now = System.nanoTime();
        stageNanos.get(stage).add(now - started);
        return now;
    }

    private void recordFailure(Stage stage, Failure failure) {
        if (diagnostic) failures.get(stage).get(failure).increment();
    }

    private ResponseEntity<byte[]> diagnosedError(int status, Stage stage, Failure failure) {
        UUID traceId = UUID.randomUUID();
        if (diagnostic) {
            recordFailure(stage, failure);
            synchronized (failureTraces) {
                if (failureTraces.size() == MAX_FAILURE_TRACES) failureTraces.removeFirst();
                failureTraces.addLast(new FailureTrace(traceId, stage, failure));
            }
        }
        return error(status, traceId);
    }

    List<FailureTrace> recentFailureTraces() {
        synchronized (failureTraces) {
            return List.copyOf(failureTraces);
        }
    }

    Diagnostics diagnostics() {
        var failureCounts = new java.util.LinkedHashMap<String, Long>();
        failures.forEach((stage, categories) -> categories.forEach((failure, count) -> {
            long observed = count.sum();
            if (observed != 0) failureCounts.put(stage.name() + "." + failure.name(), observed);
        }));
        return new Diagnostics(snapshot(stageNanos), Map.copyOf(failureCounts));
    }

    private static <E extends Enum<E>> Map<E, Long> snapshot(EnumMap<E, LongAdder> source) {
        var values = new java.util.LinkedHashMap<E, Long>();
        source.forEach((key, value) -> values.put(key, value.sum()));
        return Map.copyOf(values);
    }

    enum Stage { PARSE, ACQUIRE, SETUP, PROJECT, DECODE, ENCODE, COMMIT, RESET, ROLLBACK, RELEASE }

    enum Failure {
        ADMISSION, MISSING_PROJECTION, PROJECTION_VALIDATION, SERIALIZATION, SIZE_LIMIT, APPLICATION, LEASE_RETIRED,
        INPUT, QUERY_CANCELLED, TRANSACTION_TIMEOUT, LOCK_UNAVAILABLE, CONNECTION, OTHER_SQL;

        static Failure sql(String state) {
            if (state == null) return OTHER_SQL;
            return switch (state) {
                case "PP001" -> INPUT;
                case "57014" -> QUERY_CANCELLED;
                case "25P04" -> TRANSACTION_TIMEOUT;
                case "55P03" -> LOCK_UNAVAILABLE;
                default -> state.startsWith("08") || state.equals("57P01") ? CONNECTION : OTHER_SQL;
            };
        }
    }

    record Diagnostics(Map<Stage, Long> stageNanos, Map<String, Long> failures) {}

    record FailureTrace(UUID traceId, Stage stage, Failure failure) {}

    private byte[] project(Connection connection, PublicQuery query) throws SQLException {
        long started = System.nanoTime();
        try (var statement = connection.prepareStatement(query.read.sql)) {
            Object[] parameters = query.parameters();
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            projectorCalls.increment();
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw invalid();
                byte[] body = rows.getBytes(1);
                if (rows.next()) throw invalid();
                return body;
            }
        } finally {
            databaseNanos.add(System.nanoTime() - started);
        }
    }

    private static boolean recover(Connection connection) {
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
                connection.setAutoCommit(true);
            }
            return !connection.isClosed();
        } catch (SQLException failure) {
            return false;
        }
    }

    static ResponseEntity<byte[]> error(int status) {
        return error(status, UUID.randomUUID());
    }

    private static ResponseEntity<byte[]> error(int status, UUID traceId) {
        String code = switch (status) {
            case 400 -> "INVALID_INPUT";
            case 404 -> "NOT_FOUND";
            default -> "SERVICE_UNAVAILABLE";
        };
        String message = switch (status) {
            case 400 -> "Invalid request";
            case 404 -> "Resource not found";
            default -> "Service unavailable";
        };
        return response(status, PublicProjectionJson.encode(new ErrorEnvelope(
                new PublicError(code, message, List.of(), traceId))));
    }

    private static ResponseEntity<byte[]> response(int status, byte[] body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }

    Metrics metrics() {
        return new Metrics(pool.metrics(), projectorCalls.sum(), checkoutNanos.sum(), databaseNanos.sum(),
                serializationNanos.sum());
    }

    record Metrics(PublicReaderPool.PoolMetrics pool, long projectorCalls, long checkoutNanos, long databaseNanos,
                   long serializationNanos) {}
}

package com.baseielts.platform.content.publicprojection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** Dedicated, pre-opened PostgreSQL connections. Request threads never wait for a connection to be opened or returned. */
final class PublicReaderPool implements AutoCloseable {
    static final int CAPACITY = 8;
    static final String LOGIN = "content_public_reader";

    private final DataSource source;
    private final ArrayBlockingQueue<Connection> idle = new ArrayBlockingQueue<>(CAPACITY);
    private final AtomicInteger allocated = new AtomicInteger();
    private final LongAdder checkouts = new LongAdder();
    private final LongAdder rejections = new LongAdder();
    private final LongAdder replacementsOpened = new LongAdder();
    private final LongAdder replacementFailures = new LongAdder();
    private final ScheduledExecutorService replacement = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "public-reader-replacement");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean closed;

    PublicReaderPool(DataSource source) throws SQLException {
        this.source = source;
        try {
            for (int slot = 0; slot < CAPACITY; slot++) {
                idle.add(open());
                allocated.incrementAndGet();
            }
        } catch (SQLException | RuntimeException failure) {
            close();
            throw failure;
        }
        replacement.scheduleWithFixedDelay(this::replaceMissing, 100, 100, TimeUnit.MILLISECONDS);
    }

    Connection tryBorrow() {
        Connection connection = closed ? null : idle.poll();
        if (connection == null) {
            rejections.increment();
        } else {
            checkouts.increment();
        }
        return connection;
    }

    void release(Connection connection, boolean reusable) {
        synchronized (this) {
            if (!closed && reusable && idle.offer(connection)) return;
        }
        closeConnection(connection);
        allocated.decrementAndGet();
    }

    PoolMetrics metrics() {
        return new PoolMetrics(checkouts.sum(), rejections.sum(), idle.size(),
                replacementsOpened.sum(), replacementFailures.sum());
    }

    record PoolMetrics(long checkouts, long rejections, int idle, long replacementsOpened, long replacementFailures) {}

    private Connection open() throws SQLException {
        Connection connection = source.getConnection();
        boolean accepted = false;
        try {
            connection.setAutoCommit(true);
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(1);
                try (var rows = statement.executeQuery("select session_user = '" + LOGIN
                        + "' and current_user = session_user")) {
                    if (!rows.next() || !rows.getBoolean(1)) {
                        throw new SQLException("Unexpected public reader principal");
                    }
                }
            }
            connection.setReadOnly(true);
            accepted = true;
            return connection;
        } finally {
            if (!accepted) closeConnection(connection);
        }
    }

    private void replaceMissing() {
        while (!closed && allocated.get() < CAPACITY) {
            final Connection connection;
            try {
                connection = open();
            } catch (SQLException | RuntimeException unavailable) {
                replacementFailures.increment();
                return;
            }
            replacementsOpened.increment();
            allocated.incrementAndGet();
            release(connection, true);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        replacement.shutdownNow();
        Connection connection;
        while ((connection = idle.poll()) != null) {
            closeConnection(connection);
            allocated.decrementAndGet();
        }
    }

    private static void closeConnection(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // The connection is retired from the pool.
        }
    }
}

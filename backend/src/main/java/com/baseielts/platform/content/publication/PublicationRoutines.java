package com.baseielts.platform.content.publication;

import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.UUID;

import static com.baseielts.platform.content.publication.PublicationIntentV1.Kind;
import static com.baseielts.platform.identity.StaffAuthentication.Actor;

/** All routines use the connection already fenced by StaffAuthentication. */
final class PublicationRoutines {
    private static final String PUBLISH =
        "select content_publisher.publish(?,?,?,?,?,?::jsonb,?,?)::text";
    private static final String REPLAY =
        "select publication_staff.replay(?,?,?,?,?,?::jsonb,?,?)::text";

    private PublicationRoutines() {}

    static PublicationResult publish(JdbcTemplate connection, Actor actor, Kind kind,
                                     UUID root, UUID edition, PublicationInput.Publish input) {
        return writeResult(connection, PUBLISH, actor, kind, root, edition, input);
    }

    static PublicationResult replay(JdbcTemplate connection, Actor actor, Kind kind,
                                    UUID root, UUID edition, PublicationInput.Publish input) {
        return writeResult(connection, REPLAY, actor, kind, root, edition, input);
    }

    private static PublicationResult writeResult(JdbcTemplate connection, String sql, Actor actor, Kind kind,
                                                 UUID root, UUID edition, PublicationInput.Publish input) {
        String bundle = new String(PublicationResult.encode(input.bundle()), StandardCharsets.UTF_8);
        var result = read(connection, PublicationResult.class, sql,
            kind.name(), root, edition, input.expectedRevision(), input.operationId(), bundle,
            actor.id(), actor.securityRevision());
        return match(result, root, input.operationId(), edition);
    }

    static void withdraw(JdbcTemplate connection, Actor actor, Kind kind, UUID root,
                         UUID expectedCurrent, boolean archive) {
        String sql = archive ? "select content_publisher.archive(?,?,?,?,?)::text"
            : "select content_publisher.withdraw(?,?,?,?,?)::text";
        connection.queryForObject(sql, String.class, kind.name(), root, expectedCurrent,
            actor.id(), actor.securityRevision());
    }

    static PublicationResult.History history(JdbcTemplate connection, Actor actor, Kind kind,
                                              UUID root, int page, int size) {
        var result = read(connection, PublicationResult.History.class,
            "select publication_staff.history(?,?,?,?,?,?)::text", kind.name(), root, page, size,
            actor.id(), actor.securityRevision());
        if (result.page().number() != page || result.page().size() != size || result.data().size() > size) {
            throw new DataRetrievalFailureException("Invalid publication page");
        }
        return result;
    }

    static PublicationResult.Committed outcome(JdbcTemplate connection, Actor actor, Kind kind,
                                                UUID root, UUID operation) {
        var receipt = read(connection, PublicationResult.Committed.class,
            "select publication_staff.publication_outcome(?,?,?,?,?)::text", kind.name(), root,
            operation, actor.id(), actor.securityRevision());
        if (!operation.equals(receipt.operationId()) || !"COMMITTED".equals(receipt.outcome())) {
            throw new DataRetrievalFailureException("Invalid publication outcome");
        }
        match(receipt.result(), root, operation, null);
        return receipt;
    }

    static void checkAccess(JdbcTemplate connection, Actor actor, boolean writing) {
        String sql = writing ? "select content_publisher.check_writer(?,?)"
            : "select publication_staff.check_reader(?,?)";
        var permitted = connection.queryForObject(sql, Boolean.class, actor.id(), actor.securityRevision());
        if (!Boolean.TRUE.equals(permitted)) {
            throw new DataRetrievalFailureException("Missing publication authorization result");
        }
    }

    private static PublicationResult match(PublicationResult result, UUID root, UUID operation, UUID edition) {
        if (result == null || !root.equals(result.stableId()) || !operation.equals(result.operationId())
            || (edition != null && !edition.equals(result.editionId()))) {
            throw new DataRetrievalFailureException("Invalid publication result");
        }
        return result;
    }

    private static <T> T read(JdbcTemplate connection, Class<T> type, String sql, Object... arguments) {
        return PublicationResult.read(connection.queryForObject(sql, String.class, arguments), type);
    }

    static SQLException cause(RuntimeException failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql && sql.getSQLState() != null) return sql;
        }
        return null;
    }
}

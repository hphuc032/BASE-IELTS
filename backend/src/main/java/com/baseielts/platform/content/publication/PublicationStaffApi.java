package com.baseielts.platform.content.publication;

import com.baseielts.platform.identity.StaffAuthentication;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

import static com.baseielts.platform.content.publication.PublicationIntentV1.Kind;

/** Disabled by default. Integration supplies a reader, publisher and measured limits before enabling. */
@RestController
@ConditionalOnProperty(name = "base.publication.enabled", havingValue = "true")
@RequestMapping(PublicationStaffApi.ROOT)
public final class PublicationStaffApi {
    static final String ROOT = "/api/v1/teacher/{resource:reading|exercises}";
    static final String PUBLISH = "/{id}/drafts/{draftId}/publish";
    static final String WITHDRAW = "/{id}/withdraw";
    static final String ARCHIVE = "/{id}/archive";
    static final String HISTORY = "/{id}/publications";
    static final String OPERATION_HEADER = "Publication-Operation-Id";
    private static final int MAX_BODY_BYTES = 768 * 1024;
    private final StaffAuthentication auth;
    private final Databases databases;
    private final Semaphore readers;
    private final Semaphore publishers;

    public PublicationStaffApi(StaffAuthentication auth, Databases databases) {
        this.auth = auth;
        this.databases = databases;
        this.readers = new Semaphore(databases.readerConcurrency());
        this.publishers = new Semaphore(databases.publisherConcurrency());
    }

    @PostMapping(PUBLISH)
    ResponseEntity<byte[]> publish(HttpServletRequest request, @PathVariable String resource,
                                    @PathVariable String id, @PathVariable String draftId) {
        validateBodyHeaders(request, true);
        requirePermit(publishers);
        byte[] body;
        try {
            body = readBody(request);
            try {
                return auth.execute(request, databases.publisher(), (connection, actor) ->
                    checked(connection, actor, true, () -> publish(connection, actor, request, resource, id, draftId,
                        body, false)));
            } catch (DataAccessException | TransactionException failure) {
                var cause = PublicationRoutines.cause(failure);
                if (cause == null || !"RD015".equals(cause.getSQLState())) throw failure;
            }
        } finally {
            publishers.release();
        }
        // The writer has rolled back and released admission. Compare the durable intent on primary.
        return admitted(readers, () -> auth.reconcilePublication(request, databases.reader(), (connection, actor) ->
            checked(connection, actor, false, () -> publish(connection, actor, request, resource, id, draftId,
                body, true))));
    }

    private ResponseEntity<byte[]> publish(JdbcTemplate connection, StaffAuthentication.Actor actor,
                                            HttpServletRequest request, String resource, String id, String draftId,
                                            byte[] body, boolean replay) {
        Kind kind = kind(resource);
        var input = PublicationInput.publish(kind,
            header(request, OPERATION_HEADER, "INVALID_PUBLICATION_OPERATION"),
            header(request, HttpHeaders.IF_MATCH, "INVALID_PRECONDITION"), body, databases.maxBundleMembers());
        UUID root = PublicationInput.routeUuid(id);
        UUID edition = PublicationInput.routeUuid(draftId);
        var result = replay ? PublicationRoutines.replay(connection, actor, kind, root, edition, input)
            : PublicationRoutines.publish(connection, actor, kind, root, edition, input);
        return json(new PublicationResult.Envelope<>(result));
    }

    @PostMapping(WITHDRAW)
    ResponseEntity<Void> withdraw(HttpServletRequest request, @PathVariable String resource, @PathVariable String id) {
        return withdraw(request, resource, id, false);
    }

    @PostMapping(ARCHIVE)
    ResponseEntity<Void> archive(HttpServletRequest request, @PathVariable String resource, @PathVariable String id) {
        return withdraw(request, resource, id, true);
    }

    private ResponseEntity<Void> withdraw(HttpServletRequest request, String resource, String id, boolean archive) {
        validateBodyHeaders(request, false);
        return admitted(publishers, () -> {
            byte[] body = readBody(request);
            return auth.execute(request, databases.publisher(), (connection, actor) ->
                checked(connection, actor, true, () -> {
                    var expected = PublicationInput.expectedCurrent(body);
                    PublicationRoutines.withdraw(connection, actor, kind(resource), PublicationInput.routeUuid(id),
                        expected, archive);
                    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
                }));
        });
    }

    @GetMapping(HISTORY)
    ResponseEntity<byte[]> publications(HttpServletRequest request, @PathVariable String resource,
                                         @PathVariable String id) {
        return admitted(readers, () -> auth.execute(request, databases.reader(), (connection, actor) ->
            checked(connection, actor, false, () -> {
                var query = PublicationInput.publications(request.getParameterMap(), databases.maxPageIndex());
                UUID root = PublicationInput.routeUuid(id);
                if (query.operationId() != null) {
                    return json(new PublicationResult.Envelope<>(
                        PublicationRoutines.outcome(connection, actor, kind(resource), root, query.operationId())));
                }
                return json(PublicationRoutines.history(connection, actor, kind(resource), root,
                    query.page(), query.size()));
            })));
    }

    private static <T> T admitted(Semaphore capacity, Supplier<T> handler) {
        requirePermit(capacity);
        try {
            return handler.get();
        } finally {
            capacity.release();
        }
    }

    private static void requirePermit(Semaphore capacity) {
        if (!capacity.tryAcquire()) throw new PublicationInput.Invalid(503, "SERVICE_UNAVAILABLE");
    }

    private static Kind kind(String resource) {
        return "reading".equals(resource) ? Kind.PASSAGE : Kind.EXERCISE;
    }

    private static <T> T checked(JdbcTemplate connection, StaffAuthentication.Actor actor, boolean writing,
                                 Supplier<T> operation) {
        try {
            return operation.get();
        } catch (PublicationInput.Invalid invalid) {
            PublicationRoutines.checkAccess(connection, actor, writing);
            throw invalid;
        }
    }

    private static String header(HttpServletRequest request, String name, String invalidCode) {
        var values = request.getHeaders(name);
        String value = values.hasMoreElements() ? values.nextElement() : null;
        if (values.hasMoreElements()) throw new PublicationInput.Invalid(400, invalidCode);
        return value;
    }

    private static void validateBodyHeaders(HttpServletRequest request, boolean optional) {
        try {
            String contentType = request.getContentType();
            if (optional && contentType == null && request.getContentLengthLong() <= 0) return;
            if (contentType == null) throw new PublicationInput.Invalid(415, "UNSUPPORTED_MEDIA");
            MediaType media = MediaType.parseMediaType(contentType);
            if (!MediaType.APPLICATION_JSON.equalsTypeAndSubtype(media)
                || (media.getCharset() != null && !StandardCharsets.UTF_8.equals(media.getCharset()))) {
                throw new PublicationInput.Invalid(415, "UNSUPPORTED_MEDIA");
            }
            if (request.getContentLengthLong() > MAX_BODY_BYTES) {
                throw new PublicationInput.Invalid(413, "PAYLOAD_TOO_LARGE");
            }
        } catch (IllegalArgumentException invalidMedia) {
            throw new PublicationInput.Invalid(415, "UNSUPPORTED_MEDIA");
        }
    }

    private static byte[] readBody(HttpServletRequest request) {
        try {
            var input = request.getInputStream();
            if (request.getContentType() == null) {
                if (input.read() == -1) return new byte[0];
                throw new PublicationInput.Invalid(415, "UNSUPPORTED_MEDIA");
            }
            byte[] bytes = input.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) throw new PublicationInput.Invalid(413, "PAYLOAD_TOO_LARGE");
            return bytes;
        } catch (IOException incomplete) {
            throw new PublicationInput.Invalid(400, "INVALID_INPUT");
        }
    }

    private static ResponseEntity<byte[]> json(Object body) {
        byte[] encoded = PublicationResult.encode(body);
        if (encoded.length > MAX_BODY_BYTES) throw new DataRetrievalFailureException("Publication response is too large");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_JSON).body(encoded);
    }

    @ExceptionHandler(PublicationInput.Invalid.class)
    ResponseEntity<?> invalid(PublicationInput.Invalid invalid) {
        return error(invalid.status(), invalid.code());
    }

    @ExceptionHandler(StaffAuthentication.Denied.class)
    ResponseEntity<?> denied(StaffAuthentication.Denied denied) {
        return error(denied.error() == StaffAuthentication.Rejection.AUTH_REQUIRED ? 401 : 403,
            denied.error().name());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<?> databaseFailure(RuntimeException failure) {
        var sql = PublicationRoutines.cause(failure);
        if (sql == null) return error(503, "SERVICE_UNAVAILABLE");
        return switch (sql.getSQLState()) {
            case "RD001" -> error(400, "INVALID_INPUT");
            case "RD002" -> error(403, "FORBIDDEN");
            case "RD003" -> error(404, "NOT_FOUND");
            case "RD005" -> error(428, "PRECONDITION_REQUIRED");
            case "RD006" -> error(412, "REVISION_MISMATCH");
            case "RD007" -> error(400, "INVALID_PRECONDITION");
            case "RD008" -> error(401, "AUTH_REQUIRED");
            case "RD012" -> error(409, "OPERATION_CONFLICT");
            case "RD013" -> error(409, "CURRENT_VERSION_MISMATCH");
            case "RD014" -> error(409, "INVALID_PUBLISH_STATE");
            case "RD016" -> error(409, "INVALID_AVAILABLE_MODES");
            case "RD017" -> error(409, "INVALID_EXAM_DURATION");
            case "RD018" -> error(409, "INVALID_EVIDENCE");
            case "RD019" -> error(409, "EXPLANATION_REQUIRED");
            case "RD020" -> error(409, "PASSAGE_EDITION_NOT_FROZEN");
            case "RD021" -> error(409, "INVALID_GRAPH");

            default -> error(503, "SERVICE_UNAVAILABLE");
        };
    }

    private static ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("error", Map.of("code", code, "message", "Publication request rejected", "details", Map.of(),
                "traceId", UUID.randomUUID().toString())));
    }

    /** Connections must come from dedicated pools sized at or above their admission limits. */
    public record Databases(StaffAuthentication.Database reader, StaffAuthentication.Database publisher,
                            int maxBundleMembers, int maxPageIndex, int readerConcurrency, int publisherConcurrency) {
        public Databases {
            Objects.requireNonNull(reader);
            Objects.requireNonNull(publisher);
            if (maxBundleMembers < 0 || maxBundleMembers > 4 || maxPageIndex < 0
                || readerConcurrency < 1 || publisherConcurrency < 1) {
                throw new IllegalArgumentException("Invalid publication limits");
            }
        }
    }
}

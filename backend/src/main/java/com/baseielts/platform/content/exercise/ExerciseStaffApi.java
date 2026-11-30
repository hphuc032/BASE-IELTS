package com.baseielts.platform.content.exercise;

import com.baseielts.platform.identity.StaffAuthentication;
import com.fasterxml.jackson.core.JsonProcessingException;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;

/** Test and integration transport. Activation also requires explicitly provided staff databases. */
@RestController
@ConditionalOnProperty(name = "base.exercise.enabled", havingValue = "true")
@RequestMapping(ExerciseStaffApi.ROOT)
public final class ExerciseStaffApi {
    static final String ROOT = "/api/v1/teacher/exercises";
    static final String CLONES = "/{id}/drafts";
    static final String DRAFT = CLONES + "/{draftId}";
    static final String PREVIEW = DRAFT + "/preview";

    private final StaffAuthentication auth;
    private final Databases databases;

    public ExerciseStaffApi(StaffAuthentication auth, Databases databases) {
        this.auth = auth;
        this.databases = databases;
    }

    @GetMapping
    ResponseEntity<byte[]> list(HttpServletRequest request) {
        return auth.execute(request, databases.reader(), (jdbc, actor) -> checked(jdbc, actor, false, () -> {
            var parameters = request.getParameterMap();
            if (!Set.of("page", "size", "q", "status").containsAll(parameters.keySet())
                    || parameters.values().stream().anyMatch(values -> values.length != 1)) {
                throw new Invalid("INVALID_INPUT");
            }
            int page = pageParameter(request.getParameter("page"), 0, 0, 99);
            int size = pageParameter(request.getParameter("size"), 20, 1, 50);
            String query = request.getParameter("q");
            if (query != null && (query.isBlank() || query.codePointCount(0, query.length()) > 100
                    || query.codePoints().anyMatch(Character::isISOControl))) {
                throw new Invalid("INVALID_INPUT");
            }
            String state = request.getParameter("status");
            if (state != null && !Set.of("DRAFT", "FROZEN").contains(state)) {
                throw new Invalid("INVALID_INPUT");
            }
            var result = ExerciseRoutines.list(jdbc, actor, page, size, query, state);
            try {
                return json(ResponseEntity.ok(), ExerciseStaffProjection.encodePage(result));
            } catch (JsonProcessingException failure) {
                throw new DataRetrievalFailureException("Cannot encode Exercise list");
            }
        }));
    }

    @PostMapping
    ResponseEntity<byte[]> create(HttpServletRequest request) {
        byte[] bytes = body(request);
        return auth.execute(request, databases.writer(), (jdbc, actor) -> checked(jdbc, actor, true, () -> {
            var result = ExerciseRoutines.create(jdbc, actor, exerciseCreate(bytes));
            return item(created(result), result.revision(), result);
        }));
    }

    @PostMapping(CLONES)
    ResponseEntity<byte[]> cloneDraft(HttpServletRequest request, @PathVariable String id) {
        byte[] bytes = body(request);
        return auth.execute(request, databases.writer(), (jdbc, actor) -> checked(jdbc, actor, true, () -> {
            var input = cloneRequest(bytes);
            var result = ExerciseRoutines.cloneDraft(jdbc, actor, routeUuid(id), input);
            return item(created(result), result.revision(), result);
        }));
    }

    @GetMapping(DRAFT)
    ResponseEntity<byte[]> draft(HttpServletRequest request, @PathVariable String id, @PathVariable String draftId) {
        return auth.execute(request, databases.reader(), (jdbc, actor) -> checked(jdbc, actor, false, () -> {
            var result = ExerciseRoutines.draft(jdbc, actor, routeUuid(id), routeUuid(draftId));
            return item(ResponseEntity.ok(), result.revision(), result);
        }));
    }

    @GetMapping(PREVIEW)
    ResponseEntity<byte[]> preview(HttpServletRequest request, @PathVariable String id, @PathVariable String draftId) {
        return auth.execute(request, databases.reader(), (jdbc, actor) -> checked(jdbc, actor, false, () -> {
            var result = ExerciseRoutines.preview(jdbc, actor, routeUuid(id), routeUuid(draftId));
            return item(ResponseEntity.ok(), result.revision(), result.preview());
        }));
    }

    @PutMapping(DRAFT)
    ResponseEntity<byte[]> edit(HttpServletRequest request, @PathVariable String id, @PathVariable String draftId) {
        byte[] bytes = body(request);
        return auth.execute(request, databases.writer(), (jdbc, actor) -> checked(jdbc, actor, true, () -> {
            var input = normalizeEdit(bytes);
            var result = ExerciseRoutines.edit(jdbc, actor, routeUuid(id), routeUuid(draftId), input,
                    expectedRevision(request));
            return item(ResponseEntity.ok(), result.revision(), result);
        }));
    }

    private static <T> T checked(JdbcTemplate jdbc, StaffAuthentication.Actor actor, boolean editing,
                                 Supplier<T> action) {
        try {
            return action.get();
        } catch (Invalid invalid) {
            ExerciseRoutines.checkAccess(jdbc, actor, editing);
            throw invalid;
        }
    }

    private static ResponseEntity.BodyBuilder created(ExerciseStaffProjection.Admin draft) {
        URI location = URI.create(ROOT + "/" + draft.stableId() + "/drafts/" + draft.editionId());
        return ResponseEntity.created(location);
    }

    private static ResponseEntity<byte[]> item(ResponseEntity.BodyBuilder builder, long revision, Object data) {
        try {
            return json(builder.eTag("\"" + revision + "\""), ExerciseStaffProjection.encodeEnvelope(data));
        } catch (JsonProcessingException failure) {
            throw new DataRetrievalFailureException("Cannot encode Exercise draft result");
        }
    }

    private static ResponseEntity<byte[]> json(ResponseEntity.BodyBuilder builder, byte[] payload) {
        if (payload.length > MAX_BODY_BYTES) {
            throw new DataRetrievalFailureException("Exercise response exceeds the transport limit");
        }
        return builder.cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON).body(payload);
    }

    private static int pageParameter(String value, int fallback, int minimum, int maximum) {
        if (value == null) {
            return fallback;
        }
        if (!value.matches("[0-9]{1,2}")) {
            throw new Invalid("INVALID_INPUT");
        }
        int number = Integer.parseInt(value);
        if (number < minimum || number > maximum) {
            throw new Invalid("INVALID_INPUT");
        }
        return number;
    }

    // Pass missing/invalid preconditions to the SQL guard to retain scope and state error precedence.
    static Long expectedRevision(HttpServletRequest request) {
        var headers = request.getHeaders(HttpHeaders.IF_MATCH);
        if (!headers.hasMoreElements()) {
            return null;
        }
        String value = headers.nextElement();
        if (headers.hasMoreElements() || !value.matches("\"[1-9][0-9]{0,18}\"")) {
            return -1L;
        }
        try {
            return Long.parseLong(value.substring(1, value.length() - 1));
        } catch (NumberFormatException overflow) {
            return -1L;
        }
    }

    private static byte[] body(HttpServletRequest request) {
        try {
            MediaType type = MediaType.parseMediaType(request.getContentType());
            if (!MediaType.APPLICATION_JSON.equalsTypeAndSubtype(type)
                    || (type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset()))) {
                throw new Invalid("UNSUPPORTED_MEDIA");
            }
        } catch (IllegalArgumentException invalid) {
            throw new Invalid("UNSUPPORTED_MEDIA");
        }
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new Invalid("PAYLOAD_TOO_LARGE");
        }
        try {
            byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new Invalid("PAYLOAD_TOO_LARGE");
            }
            return bytes;
        } catch (IOException incomplete) {
            throw new Invalid("INVALID_INPUT");
        }
    }

    @ExceptionHandler(Invalid.class)
    ResponseEntity<?> invalid(Invalid invalid) {
        int status = switch (invalid.code()) {
            case "NOT_FOUND" -> 404;
            case "UNSUPPORTED_MEDIA" -> 415;
            case "PAYLOAD_TOO_LARGE" -> 413;
            default -> 400;
        };
        return error(status, invalid.code());
    }

    @ExceptionHandler(StaffAuthentication.Denied.class)
    ResponseEntity<?> denied(StaffAuthentication.Denied denied) {
        return error(denied.error() == StaffAuthentication.Rejection.AUTH_REQUIRED ? 401 : 403,
                denied.error().name());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<?> databaseFailure(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return switch (sql.getSQLState()) {
                    case "RD001" -> error(400, "INVALID_INPUT");
                    case "RD002" -> error(403, "FORBIDDEN");
                    case "RD003" -> error(404, "NOT_FOUND");
                    case "RD004" -> error(409, "INVALID_STATE");
                    case "RD005" -> error(428, "PRECONDITION_REQUIRED");
                    case "RD006" -> error(412, "REVISION_MISMATCH");
                    case "RD007" -> error(400, "INVALID_PRECONDITION");
                    case "RD008" -> error(401, "AUTH_REQUIRED");
                    case "RD009" -> error(409, "DUPLICATE_SLUG");
                    case "RD011" -> error(400, "INVALID_EVIDENCE");
                    default -> error(503, "SERVICE_UNAVAILABLE");
                };
            }
        }
        return error(503, "SERVICE_UNAVAILABLE");
    }

    private static ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("error", Map.of("code", code, "message", "Exercise request rejected",
                        "details", Map.of(), "traceId", UUID.randomUUID().toString())));
    }

    public record Databases(StaffAuthentication.Database reader, StaffAuthentication.Database writer) {
        public Databases {
            Objects.requireNonNull(reader);
            Objects.requireNonNull(writer);
        }
    }
}

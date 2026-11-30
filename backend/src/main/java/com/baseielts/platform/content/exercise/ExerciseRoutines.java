package com.baseielts.platform.content.exercise;

import com.baseielts.platform.identity.StaffAuthentication.Actor;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;
import static com.baseielts.platform.content.exercise.ExerciseStaffProjection.*;

/** Calls scoped routines through the JDBC template already participating in StaffAuthentication's transaction. */
final class ExerciseRoutines {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .addModule(new SimpleModule().addDeserializer(Marking.class, new MarkingReader()))
            .build();

    private ExerciseRoutines() {}

    static Admin create(JdbcTemplate jdbc, Actor actor, ExerciseCreate input) {
        var payload = JSON.createObjectNode().put("slug", input.slug()).put("title", input.title())
                .put("passageId", input.passageId().toString()).put("passageVersionId", input.passageVersionId().toString())
                .put("examDurationSeconds", input.modes().examDurationSeconds());
        var modes = payload.putArray("availableModes");
        input.modes().availableModes().forEach(mode -> modes.add(mode.name()));
        return mutate(jdbc, actor, "CREATE", null, null, payload, null);
    }

    static Admin cloneDraft(JdbcTemplate jdbc, Actor actor, UUID exercise, Clone input) {
        var payload = JSON.createObjectNode().put("baseVersionId", input.baseVersionId().toString());
        return mutate(jdbc, actor, "CLONE", exercise, null, payload, null);
    }

    static Admin edit(JdbcTemplate jdbc, Actor actor, UUID exercise, UUID draft, NormalizedEdit input,
                      Long expectedRevision) {
        return mutate(jdbc, actor, "EDIT", exercise, draft, input.payload(), expectedRevision);
    }

    static Admin draft(JdbcTemplate jdbc, Actor actor, UUID exercise, UUID draft) {
        Admin response = read(jdbc, Admin.class, "select exercise_staff.get_draft(?,?,?,?)::text",
                actor.id(), actor.securityRevision(), exercise, draft);
        return matchingDraft(response, exercise, draft);
    }

    static VersionedPreview preview(JdbcTemplate jdbc, Actor actor, UUID exercise, UUID draft) {
        var preview = read(jdbc, VersionedPreview.class, "select exercise_staff.get_preview(?,?,?,?)::text",
                actor.id(), actor.securityRevision(), exercise, draft);
        if (preview.revision() < 1 || preview.preview() == null || !preview.preview().draft()) {
            throw new DataRetrievalFailureException("Invalid Exercise preview result");
        }
        return preview;
    }

    static Page list(JdbcTemplate jdbc, Actor actor, int page, int size, String search, String state) {
        return read(jdbc, Page.class, "select exercise_staff.list_exercises(?,?,?,?,?,?)::text",
                actor.id(), actor.securityRevision(), page, size, search, state);
    }

    static void checkAccess(JdbcTemplate jdbc, Actor actor, boolean editing) {
        Boolean permitted = jdbc.queryForObject("select exercise_staff.check_access(?,?,?)", Boolean.class,
                actor.id(), actor.securityRevision(), editing);
        if (!Boolean.TRUE.equals(permitted)) {
            throw new DataRetrievalFailureException("Missing Exercise authorization result");
        }
    }

    private static Admin mutate(JdbcTemplate jdbc, Actor actor, String action, UUID exercise, UUID edition,
                                JsonNode payload, Long expectedRevision) {
        Admin response = read(jdbc, Admin.class, "select exercise_staff.mutate_exercise(?,?,?,?,?,?::jsonb,?,?)::text",
                action, actor.id(), actor.securityRevision(), exercise, edition, payload.toString(), expectedRevision,
                UUID.randomUUID());
        return matchingDraft(response, exercise, edition);
    }

    private static Admin matchingDraft(Admin response, UUID exercise, UUID edition) {
        if (response.stableId() == null || response.editionId() == null || response.revision() < 1
                || !"DRAFT".equals(response.state())
                || (exercise != null && !exercise.equals(response.stableId()))
                || (edition != null && !edition.equals(response.editionId()))) {
            throw new DataRetrievalFailureException("Exercise routine returned a mismatched draft");
        }
        return response;
    }

    private static <T> T read(JdbcTemplate jdbc, Class<T> type, String sql, Object... parameters) {
        String json = jdbc.queryForObject(sql, String.class, parameters);
        if (json != null && json.length() <= MAX_BODY_BYTES
                && json.getBytes(StandardCharsets.UTF_8).length <= MAX_BODY_BYTES) {
            try {
                T decoded = JSON.readValue(json, type);
                if (decoded != null) {
                    return decoded;
                }
            } catch (IOException malformed) {
                // The SQL result may contain private data. Do not retain the parsing exception in the reported error.
                throw new DataRetrievalFailureException("Invalid Exercise routine result");
            }
        }
        throw new DataRetrievalFailureException("Missing or oversized Exercise routine result");
    }

    private static final class MarkingReader extends StdDeserializer<Marking> {
        MarkingReader() {
            super(Marking.class);
        }

        @Override
        public Marking deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode node = context.readTree(parser);
            if (node.isObject()) {
                if (node.size() == 1 && node.path("correctOptionKey").isTextual()) {
                    return new Choice(node.get("correctOptionKey").textValue());
                }
                if (node.size() == 1 && node.path("value").isTextual()) {
                    return new Classification(node.get("value").textValue());
                }
                JsonNode answers = node.path("acceptedAnswers");
                JsonNode sensitive = node.path("caseSensitive");
                if (node.size() == 2 && answers.isArray() && sensitive.isBoolean()
                        && StreamSupport.stream(answers.spliterator(), false).allMatch(JsonNode::isTextual)) {
                    return new TextAnswers(StreamSupport.stream(answers.spliterator(), false)
                            .map(JsonNode::textValue).toList(), sensitive.booleanValue());
                }
            }
            return context.reportInputMismatch(Marking.class, "Invalid Exercise staff marking shape");
        }
    }
}

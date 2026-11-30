package com.baseielts.platform.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M23_BRIDGE", matches = "true")
class ExercisePassageBridgePostgresTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String EXERCISE_COMMAND =
        "select exercise_staff.mutate_exercise(?, ?, 0, ?, ?, ?::jsonb, ?, ?)";
    private static final String PASSAGE_COMMAND =
        "select reading_staff.mutate_passage(?, ?, 0, ?, ?, ?::jsonb, ?, ?)";
    private final String fixture = System.getenv("BASE_TEST_STAFF_DB");
    private JdbcTemplate owner;

    @BeforeEach
    void verifyFixture() {
        assertNotNull(fixture);
        assertTrue(fixture.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/staff_exercise_(fresh|upgrade)_[0-9a-f]{32}"));
        owner = new JdbcTemplate(dataSource("postgres", "BASE_TEST_STAFF_OWNER_PASSWORD"));
        assertEquals("170012", owner.queryForObject("show server_version_num", String.class));
        assertEquals(2, owner.queryForObject("""
            select count(*) from identity.flyway_schema_history where version in ('21','22') and success
            """, Integer.class));
    }

    @Test
    void storesTypedMarkingWithSeparatePrivacySafePreviewAndAtomicAudit() throws Exception {
        try (Connection writer = connectWriter(); Connection reader = connectReader()) {
            UUID editor = actor("CONTENT_EDIT");
            UUID publisher = actor("CONTENT_PUBLISH");
            UUID neither = actor(null);
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);

            assertEquals("true", sql(reader, "select exercise_staff.check_access(?, 0, false)::text", publisher));
            assertState("RD002", () -> sql(writer, "select exercise_staff.check_access(?, 0, true)", publisher));
            assertState("RD002", () -> sql(reader, "select exercise_staff.check_access(?, 0, false)", neither));
            assertState("42501", () -> sql(reader, "select accepted_answers::text from content_reading.marking"));
            assertState("42501", () -> sql(reader, "select exercise_staff.draft_graph(?, true)", exercise.edition()));

            String body = """
                {"title":"Typed question graph","visibility":"PRIVATE","passageVersionId":"%s",
                 "availableModes":["LEARNING","EXAM"],"examDurationSeconds":90,"groups":[{"questions":[
                    {"type":"MULTIPLE_CHOICE_SINGLE","prompt":"Choose one","points":1,
                     "options":[{"key":"a","content":"A"},{"key":"b","content":"B"}],
                     "marking":{"correctOptionKey":"b"},"explanation":"PRIVATE_EXPLANATION",
                     "evidence":[{"paragraphId":"%s","locator":"PRIVATE_LOCATOR"}]},
                    {"type":"TRUE_FALSE_NOT_GIVEN","prompt":"Classify","points":1,"marking":{"value":"TRUE"}},
                    {"type":"YES_NO_NOT_GIVEN","prompt":"Agree","points":1,"marking":{"value":"NO"}},
                    {"type":"SHORT_ANSWER","prompt":"Supply text","points":1,"maxWords":2,
                     "marking":{"acceptedAnswers":["PRIVATE_ANSWER"],"caseSensitive":false}},
                    {"type":"SENTENCE_COMPLETION","prompt":"Complete ___","points":1,"maxWords":2}] }]}
                """.formatted(passage.edition(), passage.paragraph());
            JsonNode saved = editExercise(writer, editor, exercise, body, 1, UUID.randomUUID());
            assertEquals(2, saved.path("revision").asInt());
            JsonNode questions = saved.path("groups").get(0).path("questions");
            assertEquals(5, questions.size());
            assertEquals("b", questions.get(0).path("marking").path("correctOptionKey").asText());
            assertEquals("NO", questions.get(2).path("marking").path("value").asText());
            assertEquals(passage.paragraph().toString(),
                questions.get(0).path("evidence").get(0).path("paragraphId").asText());

            JsonNode preview = JSON.readTree(sql(reader, "select exercise_staff.get_preview(?, 0, ?, ?)",
                publisher, exercise.root(), exercise.edition()));
            assertEquals(2, preview.path("revision").asInt());
            assertTrue(preview.path("preview").path("draft").asBoolean());
            JsonNode safeQuestion = preview.path("preview").path("groups").get(0).path("questions").get(0);
            assertEquals("B", safeQuestion.path("options").get(1).path("content").asText());
            for (String excluded : new String[] {"id", "points", "marking", "explanation", "evidence"}) {
                assertFalse(safeQuestion.has(excluded));
            }
            assertFalse(safeQuestion.path("options").get(1).has("key"));
            assertFalse(preview.toString().contains("PRIVATE_"));

            LiveState state = exerciseState(exercise);
            assertEquals(new LiveState(2, 2, 1), state);
            assertState("RD006", () -> editExercise(writer, editor, exercise, body, 1, UUID.randomUUID()));
            assertState("RD003", () -> sql(reader, "select exercise_staff.get_draft(?, 0, ?, ?)",
                publisher, UUID.randomUUID(), exercise.edition()));
            assertState("RD011", () -> editExercise(writer, editor, exercise,
                body.replace(passage.paragraph().toString(), UUID.randomUUID().toString()), 2, UUID.randomUUID()));
            assertEquals(state, exerciseState(exercise));

            UUID rejectedAudit = UUID.randomUUID();
            String suffix = rejectedAudit.toString().replace("-", "");
            owner.execute("""
                create function content_catalog.reject_exercise_audit_%s() returns trigger
                language plpgsql set search_path = pg_catalog, pg_temp as $$
                begin
                    if new.request_id = '%s'::uuid then
                        raise exception 'Fixture rejected Exercise audit' using errcode = 'P0001';
                    end if;
                    return new;
                end
                $$
                """.formatted(suffix, rejectedAudit));
            owner.execute("""
                create trigger reject_exercise_audit_%s before insert on content_catalog.content_audit_events
                for each row execute function content_catalog.reject_exercise_audit_%s()
                """.formatted(suffix, suffix));
            assertState("P0001", () -> editExercise(writer, editor, exercise,
                body.replace("Typed question graph", "Rolled back"), 2, rejectedAudit));
            assertEquals(state, exerciseState(exercise));
            assertEquals(saved, JSON.readTree(sql(reader, "select exercise_staff.get_draft(?, 0, ?, ?)",
                publisher, exercise.root(), exercise.edition())));
        }
    }

    @Test
    void directWriterEnforcesCanonicalGraphLimitAndNestedTypes() throws Exception {
        UUID editor = actor("CONTENT_EDIT");
        try (Connection writer = connectWriter()) {
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);
            var base = (ObjectNode) JSON.readTree(singleEvidence(passage));
            var question = (ObjectNode) base.path("groups").get(0).path("questions").get(0);
            question.put("type", "SHORT_ANSWER").put("maxWords", 2).put("prompt", "Canonical text")
                .putObject("marking").put("caseSensitive", false).putArray("acceptedAnswers").add("good answer");
            assertEquals(2, editExercise(writer, editor, exercise, base.toString(), 1, UUID.randomUUID()).path("revision").asInt());

            String[] malformed = {
                base.toString().replace("\"prompt\":\"Canonical text\"", "\"prompt\":123"),
                base.toString().replace("\"points\":1", "\"points\":\"1\""),
                base.toString().replace("\"caseSensitive\":false", "\"caseSensitive\":\"false\""),
                base.toString().replace("SHORT_ANSWER", "SENTENCE_COMPLETION"),
                base.toString().replace("good answer", "too many words"),
                base.toString().replace("good answer", "x".repeat(2001)),
                base.toString().replace("\"good answer\"", "\"Good answer\",\"GOOD\\u00a0ANSWER\""),
                base.toString().replace("\"good answer\"", "\"İ\",\"i\""),
                base.toString().replace("\"good answer\"", "\"ΟΣ\",\"οσ\""),
                base.toString().replace("Canonical text", "Cafe\\u0301")
            };
            for (String invalid : malformed) {
                assertState("RD001", () -> editExercise(writer, editor, exercise, invalid, 2, UUID.randomUUID()));
            }
            assertEquals(new LiveState(2, 2, 1), exerciseState(exercise));

            var large = (ObjectNode) JSON.readTree(singleEvidence(passage));
            var largeQuestions = ((ObjectNode) large.path("groups").get(0))
                .putArray("questions");
            for (int i = 0; i < 66; i++) {
                largeQuestions.addObject().put("type", "SHORT_ANSWER").put("maxWords", 1).put("points", 1)
                    .put("prompt", "p".repeat(1940) + " \" a, b: x")
                    .put("instructions", "i".repeat(1950)).put("explanation", "e".repeat(3900));
            }
            int remaining = 524288 - large.toString().length();
            assertTrue(remaining >= 0 && remaining <= 6600);
            for (JsonNode node : largeQuestions) {
                int extra = Math.min(remaining, 100);
                ((ObjectNode) node).put("explanation", "e".repeat(3900 + extra));
                remaining -= extra;
            }
            assertEquals(524288, large.toString().length());
            assertEquals(3, editExercise(writer, editor, exercise, large.toString(), 2, UUID.randomUUID()).path("revision").asInt());
            var first = (ObjectNode) largeQuestions.get(0);
            first.put("instructions", first.get("instructions").asText() + "i");
            assertEquals(524289, large.toString().length());
            assertState("RD001", () -> editExercise(writer, editor, exercise, large.toString(), 3, UUID.randomUUID()));
            assertEquals(new LiveState(3, 3, 0), exerciseState(exercise));
        }
    }

    @Test
    void directWriterCountsUtf8BytesAndPreservesUnicodeAtTheGraphLimit() throws Exception {
        UUID editor = actor("CONTENT_EDIT");
        try (Connection writer = connectWriter()) {
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);
            var graph = (ObjectNode) JSON.readTree(singleEvidence(passage));
            var questions = ((ObjectNode) graph.path("groups").get(0)).putArray("questions");
            String authoredText = "🧪".repeat(1940) + " \" a, b: x";
            for (int i = 0; i < 66; i++) {
                questions.addObject().put("type", "SHORT_ANSWER").put("maxWords", 1)
                    .put("points", 1).put("prompt", authoredText);
            }
            var first = (ObjectNode) questions.get(0);
            var last = (ObjectNode) questions.get(65);
            first.put("explanation", "x");
            last.put("explanation", "x");
            int remaining = 524288 - graph.toString().getBytes(StandardCharsets.UTF_8).length;
            int firstExtra = Math.min(remaining, 3999);
            int lastExtra = remaining - firstExtra;
            assertTrue(remaining >= 0 && lastExtra < 3999);
            first.put("explanation", "x".repeat(firstExtra + 1));
            last.put("explanation", "x".repeat(lastExtra + 1));

            String exact = graph.toString();
            assertEquals(524288, exact.getBytes(StandardCharsets.UTF_8).length);
            JsonNode saved = editExercise(writer, editor, exercise, exact, 1, UUID.randomUUID());
            assertEquals(2, saved.path("revision").asInt());
            assertEquals(authoredText, saved.path("groups").get(0).path("questions").get(0).path("prompt").asText());

            last.put("explanation", last.path("explanation").asText() + "x");
            String oversized = graph.toString();
            assertEquals(524289, oversized.getBytes(StandardCharsets.UTF_8).length);
            assertTrue(oversized.length() < 524288);
            assertState("RD001", () -> editExercise(writer, editor, exercise, oversized, 2, UUID.randomUUID()));
            assertEquals(new LiveState(2, 2, 0), exerciseState(exercise));
        }
    }


    @Test
    void clonesOnlyExactFrozenSourceAndRemapsPrivateGraph() throws Exception {
        UUID editor = actor("CONTENT_EDIT");
        UUID publisher = actor("CONTENT_PUBLISH");
        try (Connection writer = connectWriter(); Connection reader = connectReader();
             Connection fixtureAdmin = dataSource("postgres", "BASE_TEST_STAFF_OWNER_PASSWORD").getConnection()) {
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);
            Exercise otherRoot = exercise(writer, editor, passage);
            String body = """
                {"title":"Source graph","visibility":"PRIVATE","passageVersionId":"%s","availableModes":["LEARNING"],
                 "groups":[{"questions":[
                    {"type":"MULTIPLE_CHOICE_SINGLE","prompt":"Choose one","points":1,
                     "options":[{"key":"a","content":"A"},{"key":"b","content":"B"}],
                     "marking":{"correctOptionKey":"b"},
                     "evidence":[{"paragraphId":"%s"}]},
                    {"type":"YES_NO_NOT_GIVEN","prompt":"Pending marking","points":1}]}]}
                """.formatted(passage.edition(), passage.paragraph());
            JsonNode source = editExercise(writer, editor, exercise, body, 1, UUID.randomUUID());
            assertEquals(1, owner.update("""
                update content_reading.passage_versions set state = 'FROZEN', frozen_at = clock_timestamp() where id = ?
                """, passage.edition()));
            assertEquals(1, owner.update("""
                update content_reading.exercise_versions set state = 'FROZEN', frozen_at = clock_timestamp() where id = ?
                """, exercise.edition()));
            assertState("RD003", () -> cloneExercise(writer, editor, otherRoot.root(), exercise.edition()));
            JsonNode successor = cloneExercise(writer, editor, exercise.root(), exercise.edition());
            UUID successorId = id(successor, "editionId");
            assertNotEquals(exercise.edition(), successorId);
            assertEquals(exercise.root(), id(successor, "stableId"));
            assertEquals(passage.edition(), id(successor, "passageVersionId"));
            assertEquals(2, successor.path("versionNumber").asInt());
            assertEquals(1, successor.path("revision").asInt());
            JsonNode oldGroup = source.path("groups").get(0);
            JsonNode newGroup = successor.path("groups").get(0);
            assertNotEquals(id(oldGroup, "id"), id(newGroup, "id"));
            JsonNode oldQuestion = oldGroup.path("questions").get(0);
            JsonNode newQuestion = newGroup.path("questions").get(0);
            assertNotEquals(id(oldQuestion, "id"), id(newQuestion, "id"));
            assertNotEquals(id(oldQuestion.path("options").get(1), "id"), id(newQuestion.path("options").get(1), "id"));
            assertEquals("b", newQuestion.path("marking").path("correctOptionKey").asText());
            assertEquals(passage.paragraph(), id(newQuestion.path("evidence").get(0), "paragraphId"));
            assertFalse(newGroup.path("questions").get(1).has("marking"));

            assertEquals("FROZEN", owner.queryForObject("select state::text from content_reading.exercise_versions where id = ?",
                String.class, exercise.edition()));
            assertEquals(new LiveState(2, 2, 1), exerciseState(exercise));
            assertEquals(new LiveState(1, 1, 1), exerciseState(new Exercise(exercise.root(), successorId)));
            assertEquals(id(oldQuestion.path("options").get(1), "id"), owner.queryForObject("""
                select correct_option_id from content_reading.marking where question_id = ?
                """, UUID.class, id(oldQuestion, "id")));
            assertState("23503", () -> sql(fixtureAdmin, """
                insert into content_catalog.content_audit_events (actor_id, operation, entity_kind, exercise_id,
                    exercise_version_id, revision, request_id)
                values (?, 'EDIT', 'EXERCISE', ?, ?, 1, gen_random_uuid()) returning event_id
                """, editor, otherRoot.root(), successorId));
            assertState("23514", () -> sql(fixtureAdmin, """
                insert into content_catalog.content_audit_events (actor_id, operation, entity_kind, passage_id,
                    exercise_id, exercise_version_id, revision, request_id)
                values (?, 'EDIT', 'EXERCISE', ?, ?, ?, 1, gen_random_uuid()) returning event_id
                """, editor, passage.root(), exercise.root(), successorId));
            assertState("RD004", () -> cloneExercise(writer, editor, exercise.root(), exercise.edition()));

            // Existing exact staff draft reads remain scoped after archive, while lists and writes hide or reject it.
            String slug = successor.path("slug").asText();
            assertEquals(1, owner.update("update content_reading.exercises set archived_at = clock_timestamp() where id = ?",
                exercise.root()));
            JsonNode list = JSON.readTree(sql(reader, "select exercise_staff.list_exercises(?, 0, 0, 20, ?, null)",
                publisher, slug));
            assertTrue(list.path("data").isEmpty());
            assertEquals(successorId, id(JSON.readTree(sql(reader, "select exercise_staff.get_draft(?, 0, ?, ?)",
                publisher, exercise.root(), successorId)), "editionId"));
            assertState("RD004", () -> editExercise(writer, editor, new Exercise(exercise.root(), successorId),
                body, 1, UUID.randomUUID()));
        }
    }

    private static JsonNode cloneExercise(Connection connection, UUID actor, UUID root, UUID base) throws Exception {
        return JSON.readTree(sql(connection, EXERCISE_COMMAND, "CLONE", actor, root, null,
            "{\"baseVersionId\":\"" + base + "\"}", null, UUID.randomUUID()));
    }



    @Test
    void concurrentEditsToSameExerciseCommitOnlyOneRevision() throws Exception {
        exerciseEditRace(false);
    }

    @Test
    void concurrentRepinsRetainOnlyTheWinningExactPassageEdition() throws Exception {
        exerciseEditRace(true);
    }

    private void exerciseEditRace(boolean repin) throws Exception {
        UUID winnerActor = actor("CONTENT_EDIT");
        UUID loserActor = actor("CONTENT_EDIT");
        UUID winnerRequest = UUID.randomUUID();
        UUID loserRequest = UUID.randomUUID();
        try (Connection winner = connectWriter(); Connection loser = connectWriter()) {
            Passage original = passage(winner, winnerActor);
            Exercise exercise = exercise(winner, winnerActor, original);
            editExercise(winner, winnerActor, exercise, singleEvidence(original), 1, UUID.randomUUID());
            Passage winningPin = repin ? successor(winner, winnerActor, original) : original;
            Passage losingPin = repin ? successor(winner, winnerActor, winningPin) : original;
            if (repin) {
                String wrongEdition = singleEvidence(winningPin).replace(
                    winningPin.paragraph().toString(), original.paragraph().toString());
                assertState("RD011", () -> editExercise(winner, winnerActor, exercise, wrongEdition, 2, loserRequest));
                assertEquals(new LiveState(2, 2, 1), exerciseState(exercise));
                assertEquals(new EvidencePin(original.edition(), original.paragraph()), evidencePin(exercise));
            }
            winner.setAutoCommit(false);
            loser.setAutoCommit(false);
            sql(winner, "select set_config('statement_timeout', '10s', true)");
            sql(loser, "select set_config('statement_timeout', '10s', true)");
            int winnerPid = Integer.parseInt(sql(winner, "select pg_backend_pid()"));
            int loserPid = Integer.parseInt(sql(loser, "select pg_backend_pid()"));
            try (var worker = Executors.newSingleThreadExecutor()) {
                JsonNode winningDraft = editExercise(winner, winnerActor, exercise,
                    singleEvidence(winningPin).replace("Exact evidence", "Winning graph"), 2, winnerRequest);
                var stale = worker.submit(() -> assertThrows(SQLException.class, () ->
                    editExercise(loser, loserActor, exercise,
                        singleEvidence(losingPin).replace("Exact evidence", "Losing graph"), 2, loserRequest))
                    .getSQLState());
                try {
                    awaitBlocking(winnerPid, loserPid);
                    assertEquals(new LiveState(2, 2, 1), exerciseState(exercise));
                    winner.commit();
                } finally {
                    winner.rollback();
                }
                assertEquals("RD006", stale.get(5, TimeUnit.SECONDS));
                loser.rollback();

                assertEquals(3, winningDraft.path("revision").asInt());
                assertEquals(new LiveState(3, 3, 1), exerciseState(exercise));
                assertEquals(new EvidencePin(winningPin.edition(), winningPin.paragraph()), evidencePin(exercise));
                assertEquals(1, owner.queryForObject("""
                    select count(*) from content_reading.question_groups where exercise_version_id = ?
                    """, Integer.class, exercise.edition()));
                assertEquals(1, owner.queryForObject("""
                    select count(*) from content_reading.questions where exercise_version_id = ?
                    """, Integer.class, exercise.edition()));
                assertEquals(id(winningDraft.path("groups").get(0).path("questions").get(0), "id"),
                    owner.queryForObject("select id from content_reading.questions where exercise_version_id = ?",
                        UUID.class, exercise.edition()));
                assertEquals("Winning graph", owner.queryForObject(
                    "select title from content_reading.exercise_versions where id = ?", String.class, exercise.edition()));
                assertEquals(1, auditCount(winnerRequest));
                assertEquals(0, auditCount(loserRequest));
                if (repin) {
                    assertEquals("FROZEN", owner.queryForObject(
                        "select state::text from content_reading.passage_versions where id = ?", String.class, original.edition()));
                    assertEquals("Reference target", owner.queryForObject(
                        "select body from content_reading.paragraphs where id = ?", String.class, original.paragraph()));
                }
            }
        }
    }

    @Test
    void unrelatedExerciseEditsCommitWhileAnotherExerciseEditRemainsOpen() throws Exception {
        UUID firstActor = actor("CONTENT_EDIT");
        UUID secondActor = actor("CONTENT_EDIT");
        UUID firstRequest = UUID.randomUUID();
        UUID secondRequest = UUID.randomUUID();
        try (Connection first = connectWriter(); Connection second = connectWriter()) {
            Passage firstPassage = passage(first, firstActor);
            Passage secondPassage = passage(second, secondActor);
            Exercise firstExercise = exercise(first, firstActor, firstPassage);
            Exercise secondExercise = exercise(second, secondActor, secondPassage);
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            sql(second, "select set_config('lock_timeout', '2s', true)");
            try {
                editExercise(first, firstActor, firstExercise, singleEvidence(firstPassage), 1, firstRequest);
                JsonNode secondEdit = editExercise(second, secondActor, secondExercise,
                    singleEvidence(secondPassage), 1, secondRequest);
                assertEquals(2, secondEdit.path("revision").asInt());
                second.commit();
                assertEquals(new LiveState(1, 1, 0), exerciseState(firstExercise));
                assertEquals(new LiveState(2, 2, 1), exerciseState(secondExercise));
                assertEquals(0, auditCount(firstRequest));
                assertEquals(1, auditCount(secondRequest));
            } finally {
                first.rollback();
                second.rollback();
            }
            assertEquals(new LiveState(1, 1, 0), exerciseState(firstExercise));
            assertEquals(new LiveState(2, 2, 1), exerciseState(secondExercise));
        }
    }

    private Passage successor(Connection writer, UUID actor, Passage source) throws Exception {
        assertEquals(1, owner.update("""
            update content_reading.passage_versions set state = 'FROZEN', frozen_at = clock_timestamp() where id = ?
            """, source.edition()));
        JsonNode draft = JSON.readTree(sql(writer, PASSAGE_COMMAND, "CLONE", actor, source.root(), null,
            "{\"baseVersionId\":\"" + source.edition() + "\"}", null, UUID.randomUUID()));
        Passage successor = new Passage(source.root(), id(draft, "editionId"),
            id(draft.path("paragraphs").get(0), "paragraphId"));
        assertNotEquals(source.edition(), successor.edition());
        assertNotEquals(source.paragraph(), successor.paragraph());
        return successor;
    }

    private int auditCount(UUID request) {
        return owner.queryForObject("select count(*) from content_catalog.content_audit_events where request_id = ?",
            Integer.class, request);
    }

    private EvidencePin evidencePin(Exercise exercise) {
        return owner.queryForObject("""
            select passage_version_id, paragraph_id from content_reading.evidence where exercise_version_id = ?
            """, (row, index) -> new EvidencePin(row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
            exercise.edition());
    }

    private record EvidencePin(UUID edition, UUID paragraph) {}


    @Test
    void staleDisabledUnprivilegedAndDirectWritersCannotChangeExercise() throws Exception {
        UUID active = actor("CONTENT_EDIT");
        UUID stale = actor("CONTENT_EDIT");
        UUID disabled = actor("CONTENT_EDIT");
        UUID unprivileged = actor(null);
        assertEquals(1, owner.update("update identity.users set security_revision = 1 where id = ?", stale));
        assertEquals(1, owner.update("update identity.users set status = 'DISABLED' where id = ?", disabled));
        try (Connection writer = connectWriter()) {
            Passage passage = passage(writer, active);
            Exercise exercise = exercise(writer, active, passage);
            String payload = singleEvidence(passage);
            assertState("RD008", () -> editExercise(writer, stale, exercise, payload, 1, UUID.randomUUID()));
            assertState("RD008", () -> editExercise(writer, disabled, exercise, payload, 1, UUID.randomUUID()));
            assertState("RD002", () -> editExercise(writer, unprivileged, exercise, payload, 1, UUID.randomUUID()));
            assertState("42501", () -> sql(writer, """
                update content_reading.exercise_versions set revision = 2 where id = ? returning revision
                """, exercise.edition()));
            assertEquals(new LiveState(1, 1, 0), exerciseState(exercise));
        }
    }

    @Test
    void rejectsDuplicateAndNoncanonicalEvidenceWithoutChangingDraft() throws Exception {
        UUID editor = actor("CONTENT_EDIT");
        try (Connection writer = connectWriter()) {
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);
            var draft = (ObjectNode) JSON.readTree(singleEvidence(passage));
            var question = (ObjectNode) draft.path("groups").get(0).path("questions").get(0);
            var evidence = question.putArray("evidence");
            evidence.addObject().put("paragraphId", passage.paragraph().toString());
            evidence.addObject().put("paragraphId", passage.paragraph().toString());
            assertState("RD001", () -> editExercise(writer, editor, exercise, draft.toString(), 1, UUID.randomUUID()));
            evidence.remove(1);
            ((ObjectNode) evidence.get(0)).put("locator", " noncanonical ");
            assertState("RD001", () -> editExercise(writer, editor, exercise, draft.toString(), 1, UUID.randomUUID()));
            assertEquals(new LiveState(1, 1, 0), exerciseState(exercise));
        }
    }

    @Test
    void auditInsertPermissionLossRollsBackGraphAndRevision() throws Exception {
        UUID editor = actor("CONTENT_EDIT");
        UUID request = UUID.randomUUID();
        try (Connection writer = connectWriter(); Connection reader = connectReader()) {
            Passage passage = passage(writer, editor);
            Exercise exercise = exercise(writer, editor, passage);
            JsonNode saved = editExercise(writer, editor, exercise, singleEvidence(passage), 1, UUID.randomUUID());
            String auditPrivilege = "(actor_id, operation, entity_kind, exercise_id, exercise_version_id, revision, request_id)"
                + " on content_catalog.content_audit_events";
            owner.execute("revoke insert " + auditPrivilege + " from content_exercise_writer_owner");
            try {
                assertState("42501", () -> editExercise(writer, editor, exercise,
                    singleEvidence(passage).replace("Exact evidence", "Must roll back"), 2, request));
                assertEquals(new LiveState(2, 2, 1), exerciseState(exercise));
                assertEquals(new EvidencePin(passage.edition(), passage.paragraph()), evidencePin(exercise));
                assertEquals(0, auditCount(request));
                assertEquals(saved, JSON.readTree(sql(reader, "select exercise_staff.get_draft(?, 0, ?, ?)",
                    editor, exercise.root(), exercise.edition())));
            } finally {
                owner.execute("grant insert " + auditPrivilege + " to content_exercise_writer_owner");
            }
        }
    }

    @Test
    void evidenceCommitSerializesBeforeParagraphDeletion() throws Exception {
        runRace(true);
    }

    @Test
    void paragraphDeletionSerializesBeforeEvidenceCommit() throws Exception {
        runRace(false);
    }

    private void runRace(boolean evidenceFirst) throws Exception {
        UUID exerciseEditor = actor("CONTENT_EDIT");
        UUID passageEditor = actor("CONTENT_EDIT");
        try (Connection evidence = connectWriter(); Connection deletion = connectWriter()) {
            Passage passage = passage(deletion, passageEditor);
            Exercise exercise = exercise(evidence, exerciseEditor, passage);
            Connection winner = evidenceFirst ? evidence : deletion;
            Connection loser = evidenceFirst ? deletion : evidence;
            winner.setAutoCommit(false);
            loser.setAutoCommit(false);
            int winnerPid = Integer.parseInt(sql(winner, "select pg_backend_pid()"));
            int loserPid = Integer.parseInt(sql(loser, "select pg_backend_pid()"));
            try (var workers = Executors.newSingleThreadExecutor()) {
                if (evidenceFirst) {
                    editExercise(evidence, exerciseEditor, exercise, singleEvidence(passage), 1, UUID.randomUUID());
                } else {
                    deleteParagraph(deletion, passageEditor, passage);
                }
                var losingOperation = workers.submit(() -> assertThrows(SQLException.class, () -> {
                    if (evidenceFirst) {
                        deleteParagraph(deletion, passageEditor, passage);
                    } else {
                        editExercise(evidence, exerciseEditor, exercise, singleEvidence(passage), 1, UUID.randomUUID());
                    }
                }).getSQLState());
                try {
                    awaitBlocking(winnerPid, loserPid);
                    winner.commit();
                } finally {
                    winner.rollback();
                }
                assertEquals(evidenceFirst ? "RD010" : "RD011", losingOperation.get(5, TimeUnit.SECONDS));
                loser.rollback();
            }
            assertEquals(evidenceFirst ? new LiveState(2, 2, 1) : new LiveState(1, 1, 0), exerciseState(exercise));
            assertEquals(evidenceFirst ? 1 : 0, owner.queryForObject("""
                select count(*) from content_reading.paragraphs where passage_version_id = ? and id = ?
                """, Integer.class, passage.edition(), passage.paragraph()));
            assertEquals(evidenceFirst ? 1 : 0, owner.queryForObject("""
                select count(*) from content_reading.translations where paragraph_id = ?
                """, Integer.class, passage.paragraph()));
            assertEquals(evidenceFirst ? 2L : 3L, owner.queryForObject("""
                select revision from content_reading.passage_versions where id = ?
                """, Long.class, passage.edition()));
            assertEquals(evidenceFirst ? 2 : 3, owner.queryForObject("""
                select count(*) from content_catalog.content_audit_events where passage_version_id = ?
                """, Integer.class, passage.edition()));
        }
    }

    private void awaitBlocking(int winnerPid, int loserPid) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(owner.queryForObject("select ? = any(pg_blocking_pids(?))",
                    Boolean.class, winnerPid, loserPid))) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(10);
        }
        fail("The losing routine never waited on the winning transaction");
    }

    private static String singleEvidence(Passage passage) {
        return """
            {"title":"Exact evidence","visibility":"PRIVATE","passageVersionId":"%s","availableModes":["LEARNING"],
             "groups":[{"questions":[{"type":"TRUE_FALSE_NOT_GIVEN","prompt":"Verify","points":1,
              "marking":{"value":"TRUE"},"evidence":[{"paragraphId":"%s"}]}]}]}
            """.formatted(passage.edition(), passage.paragraph());
    }

    private UUID actor(String capability) {
        UUID actor = owner.queryForObject("""
            insert into identity.users (canonical_email, display_name, status, password_hash, verified_at, verification_method)
            values (?, 'Exercise fixture', 'ACTIVE', 'fixture', clock_timestamp(), 'MAILBOX_TOKEN') returning id
            """, UUID.class, UUID.randomUUID() + "@exercise-fixture.test");
        owner.update("""
            insert into identity.user_roles(user_id, role_id) select ?, id from identity.roles where code = 'ADMIN'
            """, actor);
        if (capability != null) {
            owner.update("""
                insert into content_catalog.content_capability_grants(grantee_id, grantor_id, capability)
                values (?, ?, ?::content_catalog.capability)
                """, actor, actor(null), capability);
        }
        return actor;
    }

    private Passage passage(Connection connection, UUID actor) throws Exception {
        JsonNode created = JSON.readTree(sql(connection, PASSAGE_COMMAND, "CREATE", actor, null, null,
            "{\"slug\":\"passage-" + UUID.randomUUID() + "\",\"title\":\"Passage\"}", null, UUID.randomUUID()));
        UUID root = id(created, "stableId");
        UUID edition = id(created, "editionId");
        JsonNode edited = JSON.readTree(sql(connection, PASSAGE_COMMAND, "EDIT", actor, root, edition, """
            {"title":"Passage","visibility":"PRIVATE","paragraphs":[
                {"content":"Reference target","translations":[{"language":"vi","text":"Ban dich"}]}]}
            """, 1L, UUID.randomUUID()));
        return new Passage(root, edition, id(edited.path("paragraphs").get(0), "paragraphId"));
    }

    private Exercise exercise(Connection connection, UUID actor, Passage passage) throws Exception {
        JsonNode saved = JSON.readTree(sql(connection, EXERCISE_COMMAND, "CREATE", actor, null, null, """
            {"slug":"exercise-%s","title":"Initial Exercise","passageId":"%s","passageVersionId":"%s",
             "availableModes":["LEARNING"]}
            """.formatted(UUID.randomUUID(), passage.root(), passage.edition()), null, UUID.randomUUID()));
        return new Exercise(id(saved, "stableId"), id(saved, "editionId"));
    }

    private static JsonNode editExercise(Connection connection, UUID actor, Exercise exercise, String body,
                                         long expected, UUID request) throws Exception {
        return JSON.readTree(sql(connection, EXERCISE_COMMAND, "EDIT", actor, exercise.root(), exercise.edition(),
            body, expected, request));
    }

    private static void deleteParagraph(Connection connection, UUID actor, Passage passage) throws SQLException {
        sql(connection, PASSAGE_COMMAND, "EDIT", actor, passage.root(), passage.edition(),
            "{\"title\":\"Removed paragraph\",\"visibility\":\"PRIVATE\",\"paragraphs\":[]}", 2L, UUID.randomUUID());
    }

    private LiveState exerciseState(Exercise exercise) {
        return owner.queryForObject("""
            select v.revision, (select count(*) from content_catalog.content_audit_events a
                                    where a.exercise_id = v.exercise_id and a.exercise_version_id = v.id),
                               (select count(*) from content_reading.evidence e where e.exercise_version_id = v.id)
            from content_reading.exercise_versions v where v.id = ?
            """, (row, index) -> new LiveState(row.getLong(1), row.getInt(2), row.getInt(3)), exercise.edition());
    }

    private DriverManagerDataSource dataSource(String role, String passwordEnv) {
        return new DriverManagerDataSource(fixture, role, System.getenv(passwordEnv));
    }

    private Connection connectWriter() throws SQLException {
        return dataSource("content_author_writer", "BASE_TEST_STAFF_WRITER_PASSWORD").getConnection();
    }

    private Connection connectReader() throws SQLException {
        return dataSource("content_staff_reader", "BASE_TEST_STAFF_READER_PASSWORD").getConnection();
    }

    private static UUID id(JsonNode node, String field) {
        return UUID.fromString(node.path(field).asText());
    }

    private static String sql(Connection connection, String query, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(query)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static void assertState(String state, org.junit.jupiter.api.function.Executable execute) {
        assertEquals(state, assertThrows(SQLException.class, execute).getSQLState());
    }

    private record Passage(UUID root, UUID edition, UUID paragraph) {}
    private record Exercise(UUID root, UUID edition) {}
    private record LiveState(long revision, int audits, int evidence) {}
}

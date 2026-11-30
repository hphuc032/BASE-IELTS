package com.baseielts.platform.content.exercise;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;
import static org.assertj.core.api.Assertions.*;

class ExerciseDraftInputTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final UUID PIN = UUID.fromString("7c9720d3-3175-48d2-bd75-6ab1e81058e1");
    static final UUID PARAGRAPH = UUID.fromString("3e7a9bfe-e456-4f3a-9342-c75542cf1f9b");
    static final String MCQ = """
            {"type":"MULTIPLE_CHOICE_SINGLE","prompt":"Choose","points":1,
             "options":[{"key":"answer-key-sentinel","content":"One"},{"key":"distractor","content":"Two"}],
             "marking":{"correctOptionKey":"ANSWER-KEY-SENTINEL"},"explanation":"private-explanation-sentinel",
             "evidence":[{"paragraphId":"%s","locator":"private-locator-sentinel"},{"paragraphId":"%s"}]}
            """.formatted(PARAGRAPH, PARAGRAPH);
    static final String TRUE_FALSE = """
            {"type":"TRUE_FALSE_NOT_GIVEN","prompt":"Check","points":1,"marking":{"value":"TRUE"}}
            """;
    static final String YES_NO = """
            {"type":"YES_NO_NOT_GIVEN","prompt":"Check","points":1,"marking":{"value":"NO"}}
            """;
    static final String SHORT = """
            {"type":"SHORT_ANSWER","prompt":"Name","points":0.25,"maxWords":2,
             "marking":{"acceptedAnswers":["private-variant-sentinel"],"caseSensitive":false}}
            """;
    static final String SENTENCE = """
            {"type":"SENTENCE_COMPLETION","prompt":"The ___ rose.","points":2,"maxWords":1,
             "marking":{"acceptedAnswers":["sun"],"caseSensitive":true}}
            """;

    @Test
    void parsesAllFiveTypesWithTypeSpecificMarking() {
        Exercise draft = draft(PIN, String.join(",", MCQ, TRUE_FALSE, YES_NO, SHORT, SENTENCE));
        var questions = draft.groups().getFirst().questions();
        assertThat(questions).extracting(Question::type).containsExactly(Type.values());
        assertThat(questions).extracting(Question::marking).containsExactly(new Choice("answer-key-sentinel"),
                new Classification("TRUE"), new Classification("NO"),
                new TextAnswers(List.of("private-variant-sentinel"), false), new TextAnswers(List.of("sun"), true));
    }

    @Test
    void allowsIncompleteDraftsAndRequiresAReplacementGraph() {
        var incomplete = draft(PIN, TRUE_FALSE.replace(",\"marking\":{\"value\":\"TRUE\"}", ""));
        assertThat(incomplete.groups().getFirst().questions().getFirst().marking()).isNull();
        assertThat(exercise(body(PIN, "[]", "[\"LEARNING\"]", "")).groups()).isEmpty();
        assertThat(draft(PIN, "").groups().getFirst().questions()).isEmpty();
        String missingGroups = new String(body(PIN, "[]", "[\"LEARNING\"]", ""), StandardCharsets.UTF_8)
                .replace(",\"groups\":[]", "");
        invalid("INVALID_INPUT", () -> exercise(bytes(missingGroups)));
    }

    @Test
    void normalizesValidModesOnCreateAndSave() {
        for (String duration : List.of("1", "86400")) {
            var exam = exercise(body(PIN, "[]", "[\"EXAM\"]", duration)).modes();
            var both = exercise(body(PIN, "[]", "[\"EXAM\",\"LEARNING\"]", duration)).modes();
            assertThat(exam).isEqualTo(new Modes(List.of(Mode.EXAM), Integer.valueOf(duration)));
            assertThat(both).isEqualTo(new Modes(List.of(Mode.LEARNING, Mode.EXAM), Integer.valueOf(duration)));
        }
        for (String duration : List.of("", "null")) {
            assertThat(exercise(body(PIN, "[]", "[\"LEARNING\"]", duration)).modes())
                    .isEqualTo(new Modes(List.of(Mode.LEARNING), null));
        }
        assertThat(exerciseCreate(bytes("""
                {"slug":" Test-Exercise ","title":"Exercise","passageId":"%s","passageVersionId":"%s",
                 "availableModes":["EXAM","LEARNING"],"examDurationSeconds":86400}
                """.formatted(UUID.randomUUID(), PIN))).modes().availableModes()).containsExactly(Mode.LEARNING, Mode.EXAM);
        invalid("INVALID_EXAM_DURATION", () -> exercise(body(PIN, "[]", "[\"LEARNING\"]", "1")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "0", "-1", "86401", "1.0", "1.25", "1e0", "\"1\"", "true", "[]", "{}", "2147483648"})
    void rejectsInvalidExamDurationsBeforeNumericConversion(String duration) {
        invalid("INVALID_EXAM_DURATION", () -> exercise(body(PIN, "[]", "[\"EXAM\"]", duration)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[\"EXAM\",\"EXAM\"]", "[null]", "[\"UNKNOWN\"]", "[1]", "null", "\"EXAM\""})
    void rejectsInvalidModeShapes(String modes) {
        invalid("INVALID_AVAILABLE_MODES", () -> exercise(body(PIN, "[]", modes, "")));
    }

    @Test
    void rejectsConditionalFieldsForeignMarkingAndBadScores() {
        for (String question : List.of(
                MCQ.replace("ANSWER-KEY-SENTINEL", "not-an-option"),
                MCQ.replace("\"distractor\"", "\"ANSWER-KEY-SENTINEL\""),
                MCQ.replace("\"Two\"", "\" One \""),
                TRUE_FALSE.replace("\"TRUE\"", "\"YES\""),
                YES_NO.replace("\"NO\"", "\"FALSE\""),
                TRUE_FALSE.replace("\"points\":1", "\"points\":1,\"options\":[]"),
                YES_NO.replace("\"points\":1", "\"points\":1,\"maxWords\":null"),
                SHORT.replace("\"maxWords\":2", "\"maxWords\":2.0"),
                SHORT.replace("\"maxWords\":2", "\"maxWords\":51"),
                SHORT.replace("\"maxWords\":2", "\"maxWords\":0"),
                SHORT.replace("\"private-variant-sentinel\"", "\"Café B\",\"Cafe\\u0301\\u2003b\""),
                SHORT.replace("\"private-variant-sentinel\"", "\"a b c\""),
                SHORT.replace("\"private-variant-sentinel\"", "\"  \""),
                SENTENCE.replace("___", "missing"),
                SENTENCE.replace("___", "___ and ___"),
                TRUE_FALSE.replace("\"points\":1", "\"points\":1.000"),
                TRUE_FALSE.replace("\"points\":1", "\"points\":0"),
                TRUE_FALSE.replace("\"points\":1", "\"points\":100.01"),
                TRUE_FALSE.replace("\"points\":1", "\"type\":\"TRUE_FALSE_NOT_GIVEN\",\"points\":1"))) {
            invalid("INVALID_INPUT", () -> draft(PIN, question));
        }
        invalid("INVALID_INPUT", () -> draft(PIN, MCQ.replace("\"answer-key-sentinel\",\"content\":\"One\"",
                "\"answer-key-sentinel\",\"content\":\"One\",\"id\":\"" + UUID.randomUUID() + "\"")));
    }

    @Test
    void rejectsMalformedEvidenceAndDuplicateNullLocatorButAllowsDistinctLocators() {
        assertThat(draft(PIN, MCQ).groups().getFirst().questions().getFirst().evidence())
                .containsExactly(new Evidence(PARAGRAPH, "private-locator-sentinel"), new Evidence(PARAGRAPH, null));
        invalid("INVALID_EVIDENCE", () -> draft(PIN, MCQ.replace(",\"locator\":\"private-locator-sentinel\"", "")));
        invalid("INVALID_PARAGRAPH_ID", () -> draft(PIN, MCQ.replace(PARAGRAPH.toString(), "1-1-1-1-1")));
        invalid("INVALID_INPUT", () -> draft(PIN, MCQ.replace("\"locator\":", "\"optionId\":\"" + PIN + "\",\"locator\":")));
        invalid("INVALID_INPUT", () -> draft(PIN, MCQ.replace("private-locator-sentinel", "💬".repeat(241))));
    }

    @Test
    void appliesGroupQuestionAndPointBenchmarksBelowAtAndOverBoundary() {
        for (int groups : List.of(19, 20)) {
            assertThat(exercise(body(PIN, "[" + String.join(",", java.util.Collections.nCopies(groups,
                    "{\"questions\":[]}")) + "]", "[\"LEARNING\"]", "")).groups()).hasSize(groups);
        }
        invalid("INVALID_INPUT", () -> exercise(body(PIN, "[" + String.join(",", java.util.Collections.nCopies(21,
                "{\"questions\":[]}")) + "]", "[\"LEARNING\"]", "")));
        for (int questions : List.of(99, 100)) {
            assertThat(draft(PIN, String.join(",", java.util.Collections.nCopies(questions, TRUE_FALSE)))
                    .groups().getFirst().questions()).hasSize(questions);
        }
        invalid("INVALID_INPUT", () -> draft(PIN, String.join(",", java.util.Collections.nCopies(101,
                TRUE_FALSE.replace("\"points\":1", "\"points\":0.01")))));
        assertThat(draft(PIN, TRUE_FALSE.replace("\"points\":1", "\"points\":99.99") + "," +
                TRUE_FALSE.replace("\"points\":1", "\"points\":0.01")).groups().getFirst().questions()).hasSize(2);
        invalid("INVALID_INPUT", () -> draft(PIN, TRUE_FALSE.replace("\"points\":1", "\"points\":99.99") + "," +
                TRUE_FALSE.replace("\"points\":1", "\"points\":0.02")));
    }

    @Test
    void comparesTextAnswersWithSimpleUnicodeLowercaseAndPreservesAuthorText() {
        String placeholder = "\"private-variant-sentinel\"";
        invalid("INVALID_INPUT", () -> draft(PIN, SHORT.replace(placeholder, "\"İ\",\"i\"")));
        invalid("INVALID_INPUT", () -> draft(PIN, SHORT.replace(placeholder, "\"ΟΣ\",\"οσ\"")));
        var distinct = draft(PIN, SHORT.replace(placeholder, "\"İ\",\"ΟΣ\",\"ος\""))
                .groups().getFirst().questions().getFirst();
        assertThat(distinct.marking()).isEqualTo(new TextAnswers(List.of("İ", "ΟΣ", "ος"), false));
        var sensitive = draft(PIN, SHORT.replace(placeholder, "\"İ\",\"i\"")
                .replace("\"caseSensitive\":false", "\"caseSensitive\":true"))
                .groups().getFirst().questions().getFirst();
        assertThat(sensitive.marking()).isEqualTo(new TextAnswers(List.of("İ", "i"), true));
    }

    @Test
    void canonicalPayloadIsStableAcrossNormalizedInputsAndKeepsAuthoredAnswer() throws Exception {
        String authored = SHORT.replace("private-variant-sentinel", "Ω  Café");
        String alternate = authored.replace("Ω  Café", "  Ω  Cafe\\u0301  ")
                .replace("\"points\":0.25", "\"points\":2.5e-1");
        var first = normalizeEdit(body(PIN, "[{\"questions\":[" + authored + "]}]",
                "[\"LEARNING\",\"EXAM\"]", "60"));
        var second = normalizeEdit(body(PIN, "[{\"questions\":[" + alternate + "]}]",
                "[\"EXAM\",\"LEARNING\"]", "60"));
        assertThat(JSON.writeValueAsBytes(second.payload())).isEqualTo(JSON.writeValueAsBytes(first.payload()));
        assertThat(second.payload().at("/groups/0/questions/0/marking/acceptedAnswers/0").textValue())
                .isEqualTo("Ω  Café");
    }

    @Test
    void sendsExponentPointsAsPlainDecimalNumbers() {
        String groups = "[{\"questions\":[" + TRUE_FALSE.replace("\"points\":1", "\"points\":1e1") + ","
                + TRUE_FALSE.replace("\"points\":1", "\"points\":1e-2") + "]}]";
        var normalized = normalizeEdit(body(PIN, groups, "[\"LEARNING\"]", ""));
        var points = normalized.draft().groups().getFirst().questions();
        assertThat(points.getFirst().points()).isEqualByComparingTo("10");
        assertThat(points.getLast().points()).isEqualByComparingTo("0.01");
        assertThat(normalized.payload().toString()).contains("\"points\":10,", "\"points\":0.01,");
    }

    @Test
    void enforcesNormalizedUtf8GraphAndTransportBoundaries() throws Exception {
        for (int delta : List.of(-1, 0, 1)) {
            byte[] exact = sizedGraph(MAX_GRAPH_BYTES + delta);
            assertThat(exact).hasSize(MAX_GRAPH_BYTES + delta);
            if (delta <= 0) {
                assertThat(exercise(exact).groups()).hasSize(20);
            } else {
                invalid("INVALID_INPUT", () -> exercise(exact));
            }
        }
        String normal = new String(sizedGraph(MAX_GRAPH_BYTES), StandardCharsets.UTF_8);
        String padded = normal.replace("\"title\":\"Exercise\"", "\"title\":\"   Exercise   \"");
        assertThat(exercise(bytes(padded)).title()).isEqualTo("Exercise");
        byte[] valid = body(PIN, "[]", "[\"LEARNING\"]", "");
        for (int size : List.of(MAX_BODY_BYTES - 1, MAX_BODY_BYTES)) {
            byte[] withWhitespace = Arrays.copyOf(valid, size);
            Arrays.fill(withWhitespace, valid.length, size, (byte) ' ');
            assertThat(exercise(withWhitespace).groups()).isEmpty();
        }
        invalid("PAYLOAD_TOO_LARGE", () -> exercise(new byte[MAX_BODY_BYTES + 1]));
    }

    @Test
    void rejectsDeepMalformedAndDuplicateJsonAndNormalizesUnicode() {
        assertThat(draft(PIN, SHORT.replace("Name", "Cafe\\u0301 🧪")).groups().getFirst()
                .questions().getFirst().prompt()).isEqualTo("Café 🧪");
        invalid("INVALID_INPUT", () -> draft(PIN, SHORT.replace("Name", "🧪".repeat(2001))));
        invalid("INVALID_INPUT", () -> draft(PIN, SHORT.replace("Name", "\\ud800")));
        invalid("INVALID_INPUT", () -> draft(PIN, SHORT.replace("\"private-variant-sentinel\"", "[[[\"x\"]]]")));
        invalid("INVALID_INPUT", () -> exercise(bytes("[".repeat(2000) + "]".repeat(2000))));
        invalid("INVALID_INPUT", () -> exercise(bytes(new String(body(PIN, "[]", "[\"LEARNING\"]", ""),
                StandardCharsets.UTF_8) + "{}")));
        invalid("INVALID_INPUT", () -> exercise(new byte[] {(byte) 0xc0, (byte) 0x80}));
        invalid("INVALID_INPUT", () -> cloneRequest(bytes("{\"baseVersionId\":null}")));
        assertThat(cloneRequest(bytes("{\"baseVersionId\":\"" + PIN + "\"}"))).isEqualTo(new Clone(PIN));
    }

    private static byte[] sizedGraph(int target) throws Exception {
        ArrayNode groups = JSON.createArrayNode();
        var questions = new ArrayList<com.fasterxml.jackson.databind.node.ObjectNode>();
        for (int g = 0; g < 20; g++) {
            var group = groups.addObject().putArray("questions");
            for (int q = 0; q < 5; q++) {
                questions.add(group.addObject().put("type", "TRUE_FALSE_NOT_GIVEN").put("prompt", "x")
                        .put("points", 1).put("explanation", "x"));
            }
        }
        int remaining = target - body(PIN, JSON.writeValueAsString(groups), "[\"LEARNING\"]", "").length;
        for (var question : questions) {
            int extra = Math.min(remaining, 5998);
            int prompt = Math.min(extra, 1999);
            question.put("prompt", "x".repeat(prompt + 1));
            question.put("explanation", "x".repeat(extra - prompt + 1));
            remaining -= extra;
        }
        assertThat(remaining).isZero();
        return body(PIN, JSON.writeValueAsString(groups), "[\"LEARNING\"]", "");
    }

    static Exercise draft(UUID pin, String questions) {
        return exercise(body(pin, "[{\"questions\":[" + questions + "]}]", "[\"LEARNING\"]", ""));
    }

    static byte[] body(UUID pin, String groups, String modes, String duration) {
        return bytes("{\"title\":\"Exercise\",\"visibility\":\"PRIVATE\",\"passageVersionId\":\"" + pin
                + "\",\"availableModes\":" + modes + (duration.isEmpty() ? "" : ",\"examDurationSeconds\":" + duration)
                + ",\"groups\":" + groups + "}");
    }

    static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    static void invalid(String code, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(Invalid.class,
                error -> assertThat(error.code()).isEqualTo(code));
    }
}

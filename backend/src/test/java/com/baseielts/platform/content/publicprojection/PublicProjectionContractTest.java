package com.baseielts.platform.content.publicprojection;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.baseielts.platform.content.publicprojection.PublicProjectionJson.*;
import static com.baseielts.platform.content.publicprojection.PublicQuery.Read;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

class PublicProjectionContractTest {
    static final String ID = "11111111-1111-4111-8111-111111111111";
    static final String PASSAGE = """
            {"data":{"id":"%s","slug":"passage","title":"Original 🧪","summary":null,
               "topic":{"id":"22222222-2222-4222-8222-222222222222","slug":"topic","name":"Topic"},
               "paragraphs":[{"heading":null,"body":"First"},{"heading":"Next","body":"Second"}]}}
            """.formatted(ID);
    static final String EXERCISE = """
            {"data":{"id":"%s","slug":"exercise","title":"Exercise","summary":null,"modes":["LEARNING","EXAM"],
                     "examDurationSeconds":86400}}
            """.formatted(ID);
    static final String EMPTY = """
            {"data":[],"page":{"number":0,"size":20,"totalElements":0,"totalPages":0}}
            """;
    static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void immutableProjectionSerializesOnlyTheExactNestedAllowlist() throws Exception {
        Object dto = decode(bytes(PASSAGE), Read.PASSAGE_ID.projection);
        assertThat(dto).isInstanceOf(PublicDtos.Item.class);
        assertThat(JSON.readTree(encode(dto))).isEqualTo(JSON.readTree(PASSAGE));
        var item = (PublicDtos.Item<?>) dto;
        var passage = (PublicDtos.Passage) item.data();
        assertThat(passage.paragraphs()).extracting(PublicDtos.Paragraph::body).containsExactly("First", "Second");
        assertThatThrownBy(() -> passage.paragraphs().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(JSON.readTree(encode(decode(bytes(EXERCISE), Read.EXERCISE_ID.projection))))
                .isEqualTo(JSON.readTree(EXERCISE));
        for (String field : List.of("editionId", "currentVersionId", "revision", "authorId", "visibility", "wordCount",
                "estimatedReadingMinutes", "translationId", "translatedText", "acceptedAnswers", "correctOptionId",
                "points", "marking", "explanation", "evidence", "receipt", "audit", "identity", "sampleQuestions")) {
            ObjectNode draft = (ObjectNode) JSON.readTree(PASSAGE);
            ((ObjectNode) draft.at("/data/paragraphs/0")).put(field, "private-sentinel");
            assertThatIllegalArgumentException().isThrownBy(() -> decode(JSON.writeValueAsBytes(draft),
                    Read.PASSAGE_ID.projection)).withMessage("Invalid public projection").withNoCause();
        }
        ObjectNode envelope = (ObjectNode) JSON.readTree(EMPTY);
        ((ObjectNode) envelope.get("page")).put("audit", "private-page-sentinel");
        assertThatIllegalArgumentException().isThrownBy(() -> decode(JSON.writeValueAsBytes(envelope), Read.COURSES.projection));
    }

    @Test
    void strictlyRejectsMissingNullNoncanonicalAndCoercedFields() {
        for (String invalid : List.of(
                PASSAGE.replace("\"summary\":null,", ""),
                PASSAGE.replace("\"slug\":\"passage\"", "\"slug\":\"BAD_SLUG\""),
                PASSAGE.replace(ID, "1-1-1-1-1"),
                PASSAGE.replace("\"title\":\"Original 🧪\"", "\"title\":true"),
                PASSAGE.replace("\"title\":\"Original 🧪\"", "\"title\":null"),
                PASSAGE.replace("\"title\":\"Original 🧪\"", "\"title\":123"),
                PASSAGE.replace("\"body\":\"First\"", "\"body\":\"\\ud800\""),
                PASSAGE.replace("\"paragraphs\":[", "\"paragraphs\":null,\"paragraphs\":["),
                PASSAGE + "{}",
                PASSAGE.replace("\"topic\":{", "\"topic\":{ \"parentId\":null,"))) {
            assertThatIllegalArgumentException().isThrownBy(() -> decode(bytes(invalid), Read.PASSAGE_ID.projection));
        }
        for (String invalid : List.of(
                EXERCISE.replace("86400", "86400.0"), EXERCISE.replace("86400", "\"86400\""),
                EXERCISE.replace("86400", "0"), EXERCISE.replace("86400", "86401"), EXERCISE.replace("86400", "null"),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "\"EXAM\",\"LEARNING\""),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "\"LEARNING\",\"LEARNING\""),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "\"EXAM \""),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "1"))) {
            assertThatIllegalArgumentException().isThrownBy(() -> decode(bytes(invalid), Read.EXERCISE_ID.projection));
        }
        byte[] malformed = Arrays.copyOf(bytes(PASSAGE), bytes(PASSAGE).length + 1);
        malformed[malformed.length - 1] = (byte) 0xff;
        assertThatIllegalArgumentException().isThrownBy(() -> decode(malformed, Read.PASSAGE_ID.projection));
        for (String valid : List.of(EXERCISE, EXERCISE.replace("86400", "1"),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "\"EXAM\""),
                EXERCISE.replace("\"LEARNING\",\"EXAM\"", "\"LEARNING\"").replace("86400", "null"))) {
            assertThat(decode(bytes(valid), Read.EXERCISE_ID.projection)).isNotNull();
        }
    }

    @Test
    void validatesPaginationOrderFiltersAndExactByteCap() {
        var parsed = PublicQuery.parse(Read.PASSAGES, null, PublicReadInput.decodeQuery("q=" +
                "%F0%9F%A7%AA".repeat(100) + "&page=99&size=50"));
        assertThat(parsed.parameters()).containsExactly(99, 50, "🧪".repeat(100), null);
        for (String invalid : List.of("q=", "q=%ff", "q=%ED%A0%80", "page=100", "size=51", "size=0", "page=-1",
                "q=a&%71=b", "unknown=1", "q=" + "a".repeat(101))) {
            assertThatIllegalArgumentException().isThrownBy(() ->
                    PublicQuery.parse(Read.COURSES, null, PublicReadInput.decodeQuery(invalid)));
        }
        String course = """
                {"data":[{"id":"%s","slug":"item","title":"Allowed","description":null,"displayOrder":2},
                         {"id":"22222222-2222-4222-8222-222222222222","slug":"previous","title":"Earlier",
                          "description":null,"displayOrder":1}],
                 "page":{"number":0,"size":20,"totalElements":2,"totalPages":1}}
                """.formatted(ID);
        assertThatIllegalArgumentException().isThrownBy(() -> PublicQuery.parse(Read.COURSES, null, Map.of())
                .verify(decode(bytes(course), Read.COURSES.projection)));
        assertThatIllegalArgumentException().isThrownBy(() -> decode(bytes(EMPTY.replace("\"totalPages\":0", "\"totalPages\":1")),
                Read.COURSES.projection));
        byte[] maximum = new byte[MAX_BYTES];
        Arrays.fill(maximum, (byte) ' ');
        System.arraycopy(bytes(EMPTY), 0, maximum, 0, bytes(EMPTY).length);
        assertThat(decode(maximum, Read.COURSES.projection)).isNotNull();
        assertThatIllegalArgumentException().isThrownBy(() -> decode(Arrays.copyOf(maximum, MAX_BYTES + 1),
                Read.COURSES.projection));
        var large = new PublicDtos.Paragraph(null, "x".repeat(MAX_BYTES));
        assertThatIllegalArgumentException().isThrownBy(() -> encode(large));
    }

    @Test
    void realTomcatFixtureConcealsErrorsAndIgnoresCookieValues(@TempDir Path directory) throws Exception {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement setup = mock(Statement.class);
        PreparedStatement projector = mock(PreparedStatement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(setup);
        when(setup.executeQuery(startsWith("select session_user"))).thenAnswer(call -> {
            var principal = mock(ResultSet.class);
            when(principal.next()).thenReturn(true);
            when(principal.getBoolean(1)).thenReturn(true);
            return principal;
        });
        when(connection.prepareStatement(anyString())).thenReturn(projector);
        when(projector.executeQuery()).thenAnswer(call -> data(PASSAGE));
        try (var pool = new PublicReaderPool(source)) {
            PublicProjection application = new PublicProjection(pool, true);
            try (var fixture = new PublicProjectionFixtureHttp(directory, application, true)) {
                HttpClient client = HttpClient.newHttpClient();
                String path = "/reading/" + ID;
                var anonymous = request(client, fixture, path, null);
                var cookies = request(client, fixture, path, "BASE_AUTH=private-session-sentinel; JSESSIONID=irrelevant");
                assertThat(anonymous.statusCode()).isEqualTo(200);
                assertThat(cookies.body()).isEqualTo(anonymous.body());
                assertThat(cookies.headers().firstValue("Set-Cookie")).isEmpty();
                assertThat(cookies.headers().firstValue("ETag")).isEmpty();
                assertThat(cookies.headers().firstValue("Cache-Control")).contains("no-store");
                var before = application.metrics();
                assertThat(request(client, fixture, "/reading?page=100", null).statusCode()).isEqualTo(400);
                var invalidQuery = request(client, fixture, "/reading?q=%ff", null);
                assertThat(invalidQuery.statusCode()).isEqualTo(400);
                assertTrace(application, invalidQuery, PublicProjection.Stage.PARSE, PublicProjection.Failure.INPUT);
                var unsafe = client.send(HttpRequest.newBuilder(fixture.uri(path))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray());
                assertThat(unsafe.statusCode()).isEqualTo(404);
                assertThat(unsafe.headers().firstValue("Set-Cookie")).isEmpty();
                assertThat(unsafe.headers().firstValue("Cache-Control")).contains("no-store");
                assertThat(application.metrics().pool().checkouts()).isEqualTo(before.pool().checkouts());
                when(projector.executeQuery()).thenAnswer(call -> data(null));
                var unavailable = request(client, fixture, path, null);
                var absent = request(client, fixture, "/reading/slug/absent", null);
                assertThat(unavailable.statusCode()).isEqualTo(404);
                assertThat(absent.statusCode()).isEqualTo(404);
                assertThat(withoutTrace(absent.body())).isEqualTo(withoutTrace(unavailable.body()));
                when(projector.executeQuery()).thenAnswer(call -> data(EMPTY));
                assertThat(request(client, fixture, "/exercises", null).statusCode()).isEqualTo(200);
                Logger logger = (Logger) LoggerFactory.getLogger("com.baseielts.platform.content.publicprojection");
                var appender = new ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
                appender.start();
                logger.addAppender(appender);
                try {
                    when(projector.executeQuery()).thenAnswer(call ->
                            data(PASSAGE.replace("\"body\":\"First\"", "\"body\":\"First\",\"answer\":\"private-answer-sentinel\"")));
                    var rejected = request(client, fixture, path, null);
                    assertThat(rejected.statusCode()).isEqualTo(503);
                    assertThat(new String(rejected.body(), StandardCharsets.UTF_8)).doesNotContain("private-answer-sentinel");
                    assertTrace(application, rejected, PublicProjection.Stage.DECODE,
                            PublicProjection.Failure.PROJECTION_VALIDATION);
                    when(projector.executeQuery()).thenAnswer(call -> data("!"));
                    var oversized = request(client, fixture, path, null);
                    assertThat(oversized.statusCode()).isEqualTo(503);
                    assertThat(withoutTrace(oversized.body())).isEqualTo(withoutTrace(rejected.body()));
                    assertTrace(application, oversized, PublicProjection.Stage.DECODE, PublicProjection.Failure.SIZE_LIMIT);
                    doThrow(new SQLException("private-database-sentinel", "57014")).when(projector).executeQuery();
                    var cancelled = request(client, fixture, path, null);
                    assertThat(new String(cancelled.body(), StandardCharsets.UTF_8)).doesNotContain("private-database-sentinel");
                    assertTrace(application, cancelled, PublicProjection.Stage.PROJECT, PublicProjection.Failure.QUERY_CANCELLED);
                    assertThat(appender.list).isEmpty();
                } finally {
                    logger.detachAppender(appender);
                    appender.stop();
                }
                var diagnostic = application.diagnostics();
                assertThat(diagnostic.failures()).containsEntry("PARSE.INPUT", 2L)
                        .containsEntry("DECODE.PROJECTION_VALIDATION", 1L).containsEntry("DECODE.SIZE_LIMIT", 1L)
                        .containsEntry("PROJECT.QUERY_CANCELLED", 1L);
                assertThat(diagnostic.stageNanos().get(PublicProjection.Stage.PARSE)).isPositive();
                assertThat(diagnostic.stageNanos().get(PublicProjection.Stage.PROJECT)).isPositive();
                assertThat(diagnostic.stageNanos().get(PublicProjection.Stage.DECODE)).isPositive();
                assertThat(diagnostic.stageNanos().get(PublicProjection.Stage.COMMIT)).isPositive();
                assertThat(fixture.wireMetrics().writes()).isPositive();
                assertThat(fixture.wireMetrics().failures()).isZero();
                assertThat(application.metrics().pool().idle()).isEqualTo(8);
                for (int index = 0; index < 65; index++) application.requestParseError();
                assertThat(application.recentFailureTraces()).hasSize(64)
                        .allMatch(trace -> trace.failure() == PublicProjection.Failure.INPUT);
                var disabledDiagnostics = new PublicProjection(pool);
                disabledDiagnostics.requestParseError();
                assertThat(disabledDiagnostics.recentFailureTraces()).isEmpty();
            }
        }
    }

    private static void assertTrace(PublicProjection application, HttpResponse<byte[]> response, PublicProjection.Stage stage,
                                    PublicProjection.Failure category) throws Exception {
        var id = java.util.UUID.fromString(JSON.readTree(response.body()).path("error").path("traceId").asText());
        assertThat(application.recentFailureTraces()).contains(new PublicProjection.FailureTrace(id, stage, category));
    }

    private static ResultSet data(String payload) throws SQLException {
        var rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getBytes(1)).thenReturn(payload == null ? null : bytes(payload));
        return rows;
    }

    static JsonNode withoutTrace(byte[] body) throws Exception {
        JsonNode json = JSON.readTree(body);
        ((ObjectNode) json.path("error")).remove("traceId");
        return json;
    }

    static HttpResponse<byte[]> request(HttpClient client, PublicProjectionFixtureHttp fixture, String path,
                                        String cookies) throws Exception {
        var request = HttpRequest.newBuilder(fixture.uri(path)).timeout(java.time.Duration.ofSeconds(4)).GET();
        if (cookies != null) request.header("Cookie", cookies);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}

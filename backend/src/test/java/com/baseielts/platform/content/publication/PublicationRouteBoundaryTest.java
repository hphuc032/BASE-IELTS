package com.baseielts.platform.content.publication;

import com.baseielts.platform.identity.StaffAuthentication;
import com.baseielts.platform.identity.StaffAuthentication.Actor;
import com.baseielts.platform.identity.StaffAuthentication.Database;
import com.baseielts.platform.identity.StaffAuthentication.Operation;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "base.publication.enabled=true",
    "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
    "spring.datasource.url=jdbc:postgresql://localhost/base_ielts_test",
    "spring.datasource.username=fixture",
    "spring.datasource.password=fixture"
})
@AutoConfigureMockMvc
@Import(PublicationRouteBoundaryTest.FixtureDatabases.class)
class PublicationRouteBoundaryTest {
    private static final UUID ROOT = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID EDITION = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID OPERATION = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static final UUID MEMBER_ROOT = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID MEMBER_EDITION = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final Actor ACTOR = new Actor(UUID.fromString("30000000-0000-4000-8000-000000000001"), 5);
    private static final String READING = "/api/v1/teacher/reading/" + ROOT;
    private static final String EXERCISE = "/api/v1/teacher/exercises/" + ROOT;
    private static final String PUBLISH = READING + "/drafts/" + EDITION + "/publish";
    private static final String HISTORY = READING + "/publications";
    private static final String LOOKUP = HISTORY + "?operationId=" + OPERATION;
    private static final String OP_HEADER = "Publication-Operation-Id";
    private static final String PUBLISH_SQL = "select content_publisher.publish(?,?,?,?,?,?::jsonb,?,?)::text";
    private static final String REPLAY_SQL = "select publication_staff.replay(?,?,?,?,?,?::jsonb,?,?)::text";
    private static final String OUTCOME_SQL = "select publication_staff.publication_outcome(?,?,?,?,?)::text";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RESULT = """
        {"operationId":"%s","stableId":"%s","editionId":"%s","frozenAt":"2026-11-30T11:12:13+00:00","revision":2}
        """.formatted(OPERATION, ROOT, EDITION);

    @Autowired private MockMvc mvc;
    @MockitoBean private StaffAuthentication staff;
    @Autowired private PublicationStaffApi.Databases databases;

    private Database reader;
    private Database publisher;
    private final JdbcTemplate readSql = mock(JdbcTemplate.class);
    private final JdbcTemplate writeSql = mock(JdbcTemplate.class);

    @BeforeEach
    void wire() {
        reader = databases.reader();
        publisher = databases.publisher();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureDatabases {
        @Bean
        PublicationStaffApi.Databases databases() {
            return new PublicationStaffApi.Databases(mock(Database.class), mock(Database.class), 4, 99, 2, 2);
        }
    }

    @Test
    void exactStaffMethodsReachAuthAndPublicRoutesStayClosed() throws Exception {
        var denied = mock(StaffAuthentication.Denied.class);
        when(denied.error()).thenReturn(StaffAuthentication.Rejection.AUTH_REQUIRED);
        when(staff.execute(any(), any(Database.class), any())).thenThrow(denied);

        for (String root : List.of(READING, EXERCISE)) {
            mvc.perform(post(root + "/drafts/" + EDITION + "/publish")).andExpect(status().isUnauthorized());
            for (String operation : List.of("/withdraw", "/archive")) {
                mvc.perform(post(root + operation).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"expectedCurrentVersionId\":null}")).andExpect(status().isUnauthorized());
            }
            mvc.perform(get(root + "/publications")).andExpect(status().isUnauthorized());
        }
        verify(staff, times(6)).execute(any(), eq(publisher), any());
        verify(staff, times(2)).execute(any(), eq(reader), any());
        clearInvocations(staff);
        for (String path : List.of("/api/v1/reading/" + ROOT + "/publications",
            "/api/v1/teacher/topics/" + ROOT + "/publications", PUBLISH, HISTORY + "/other")) {
            mvc.perform(get(path)).andExpect(status().is4xxClientError());
        }
        mvc.perform(delete(READING + "/archive")).andExpect(status().is4xxClientError());
        verifyNoInteractions(staff);
    }

    @Test
    void transportRejectsUnsupportedMediaAndOversizeBeforeAuth() throws Exception {
        mvc.perform(post(PUBLISH).contentType(MediaType.TEXT_PLAIN).content("{}"))
            .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(PUBLISH).contentType(MediaType.APPLICATION_JSON)
            .content(new byte[PublicationResult.MAX_BYTES + 1])).andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(staff, writeSql, readSql);
    }

    @Test
    void syntaxIsConcealedFromActorWithoutCapabilityAndMissingHeaderReachesScopedSql() throws Exception {
        authorize();
        when(writeSql.queryForObject("select content_publisher.check_writer(?,?)", Boolean.class,
            ACTOR.id(), ACTOR.securityRevision())).thenThrow(sql("RD002")).thenReturn(true);
        mvc.perform(post(PUBLISH)).andExpect(status().isForbidden());
        mvc.perform(post(PUBLISH)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("INVALID_PUBLICATION_OPERATION"));
        mvc.perform(post(PUBLISH).header(OP_HEADER, OPERATION).header("If-Match", "W/\"2\""))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_PRECONDITION"));
        mvc.perform(post(PUBLISH).header(OP_HEADER, OPERATION, OPERATION).header("If-Match", "\"2\""))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_PUBLICATION_OPERATION"));

        when(writeSql.queryForObject(PUBLISH_SQL, String.class, "PASSAGE", ROOT, EDITION, null,
            OPERATION, "[]", ACTOR.id(), ACTOR.securityRevision())).thenThrow(sql("RD003"), sql("RD005"));
        mvc.perform(post(PUBLISH).header(OP_HEADER, OPERATION))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        mvc.perform(post(PUBLISH).header(OP_HEADER, OPERATION))
            .andExpect(status().isPreconditionRequired());
    }

    @Test
    void publicationBindsBundleAndReplaysStoredResponseWithoutPrivateFields() throws Exception {
        authorize();
        String bundle = "[{\"stableId\":\"" + MEMBER_ROOT + "\",\"editionId\":\"" + MEMBER_EDITION
            + "\",\"expectedRevision\":4}]";
        String result = RESULT.stripTrailing();
        result = result.substring(0, result.length() - 1) + """
            ,"bundle":[{"stableId":"%s","editionId":"%s","frozenAt":"2026-11-30T11:12:13Z","revision":4}]}
            """.formatted(MEMBER_ROOT, MEMBER_EDITION);
        when(writeSql.queryForObject(PUBLISH_SQL, String.class, "PASSAGE", ROOT, EDITION, 2L,
            OPERATION, bundle, ACTOR.id(), ACTOR.securityRevision())).thenReturn(result);
        var request = post(PUBLISH).header(OP_HEADER, OPERATION).header("If-Match", "\"2\"")
            .contentType(MediaType.APPLICATION_JSON).content("{\"bundle\":" + bundle + "}");
        byte[] first = mvc.perform(request).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.operationId").value(OPERATION.toString()))
            .andExpect(jsonPath("$.data.bundle[0].stableId").value(MEMBER_ROOT.toString()))
            .andExpect(jsonPath("$.data.bundle[0].marking").doesNotExist()).andReturn().getResponse().getContentAsByteArray();
        byte[] replay = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(first, replay);
        verifyNoInteractions(readSql);
    }

    @Test
    void collisionUsesFreshScopedReaderAndChangedIntentStaysConflict() throws Exception {
        authorize();
        when(writeSql.queryForObject(PUBLISH_SQL, String.class, "PASSAGE", ROOT, EDITION, 2L,
            OPERATION, "[]", ACTOR.id(), ACTOR.securityRevision())).thenThrow(sql("RD015"));
        when(readSql.queryForObject(REPLAY_SQL, String.class, "PASSAGE", ROOT, EDITION, 2L,
            OPERATION, "[]", ACTOR.id(), ACTOR.securityRevision()))
            .thenReturn(RESULT).thenThrow(sql("RD012")).thenThrow(sql("RD003"));
        var publish = post(PUBLISH).header(OP_HEADER, OPERATION).header("If-Match", "\"2\"");
        mvc.perform(publish).andExpect(status().isOk());
        var order = inOrder(staff);
        order.verify(staff).execute(any(), eq(publisher), any());
        order.verify(staff).reconcilePublication(any(), eq(reader), any());
        mvc.perform(publish).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("OPERATION_CONFLICT"));
        mvc.perform(publish).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void scopedOutcomeConcealsDeniedTargetsAndNeverReturnsUnknown() throws Exception {
        authorize();
        when(readSql.queryForObject(OUTCOME_SQL, String.class, "PASSAGE", ROOT, OPERATION,
            ACTOR.id(), ACTOR.securityRevision()))
            .thenThrow(sql("RD003"), sql("RD003"), sql("57014"))
            .thenReturn("{\"operationId\":\"" + OPERATION + "\",\"outcome\":\"COMMITTED\",\"result\":" + RESULT + "}");
        MvcResult absent = concealed();
        MvcResult inaccessible = concealed();
        assertEquals(withoutTrace(absent), withoutTrace(inaccessible));
        mvc.perform(get(LOOKUP)).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error.code").value("SERVICE_UNAVAILABLE"))
            .andExpect(content().string(not(containsString("UNKNOWN"))));
        mvc.perform(get(LOOKUP)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.outcome").value("COMMITTED"))
            .andExpect(jsonPath("$.data.result.editionId").value(EDITION.toString()))
            .andExpect(jsonPath("$.data.result.actorId").doesNotExist());
        mvc.perform(get(LOOKUP + "&page=0")).andExpect(status().isBadRequest());
        verifyNoInteractions(writeSql);
    }

    @Test
    void historyProjectsOnlyApprovedFieldsAndFailsClosedOnUnexpectedResult() throws Exception {
        authorize();
        String result = """
            {"data":[{"editionId":"%s","frozenAt":"2026-11-30T11:12:13Z","isCurrent":true}],
            "page":{"number":0,"size":20,"totalElements":1,"totalPages":1}}
            """.formatted(EDITION);
        when(readSql.queryForObject("select publication_staff.history(?,?,?,?,?,?)::text", String.class,
            "PASSAGE", ROOT, 0, 20, ACTOR.id(), ACTOR.securityRevision()))
            .thenReturn(result, result.replace("\"isCurrent\":true", "\"isCurrent\":true,\"private\":\"secret-sentinel\""));
        mvc.perform(get(HISTORY)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data[0].isCurrent").value(true))
            .andExpect(jsonPath("$.data[0].editionId").value(EDITION.toString()));
        mvc.perform(get(HISTORY)).andExpect(status().isServiceUnavailable())
            .andExpect(content().string(not(containsString("secret-sentinel"))));
    }

    @Test
    void withdrawalUsesExplicitNullAndArchiveChecksPointerConflict() throws Exception {
        authorize();
        when(writeSql.queryForObject("select content_publisher.archive(?,?,?,?,?)::text", String.class,
            "EXERCISE", ROOT, EDITION, ACTOR.id(), ACTOR.securityRevision())).thenThrow(sql("RD013"));
        mvc.perform(post(READING + "/withdraw").contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedCurrentVersionId\":null}")).andExpect(status().isNoContent());
        verify(writeSql).queryForObject("select content_publisher.withdraw(?,?,?,?,?)::text", String.class,
            "PASSAGE", ROOT, null, ACTOR.id(), ACTOR.securityRevision());
        mvc.perform(post(EXERCISE + "/archive").contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedCurrentVersionId\":\"" + EDITION + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("CURRENT_VERSION_MISMATCH"));
        mvc.perform(post(READING + "/withdraw").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void publicationControllerAndSecurityAreDisabledByDefault() {
        new ApplicationContextRunner()
            .withUserConfiguration(PublicationStaffApi.class, PublicationStaffSecurity.class)
            .run(context -> {
                assertEquals(0, context.getBeanNamesForType(PublicationStaffApi.class).length);
                assertEquals(0, context.getBeanNamesForType(PublicationStaffSecurity.class).length);
            });
    }

    private MvcResult concealed() throws Exception {
        return mvc.perform(get(LOOKUP)).andExpect(status().isNotFound())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().doesNotExist("ETag")).andExpect(header().doesNotExist("Location"))
            .andExpect(header().doesNotExist("Last-Modified"))
            .andExpect(content().string(not(containsString(OPERATION.toString()))))
            .andExpect(jsonPath("$.error.code").value("NOT_FOUND")).andReturn();
    }

    private static ObjectNode withoutTrace(MvcResult result) throws Exception {
        var payload = (ObjectNode) JSON.readTree(result.getResponse().getContentAsByteArray());
        var error = (ObjectNode) payload.get("error");
        String traceId = error.remove("traceId").asText();
        assertEquals(traceId, UUID.fromString(traceId).toString());
        return payload;
    }

    private void authorize() {
        when(staff.execute(any(), eq(publisher), any())).thenAnswer(call ->
            ((Operation<?>) call.getArgument(2)).materialize(writeSql, ACTOR));
        when(staff.execute(any(), eq(reader), any())).thenAnswer(call ->
            ((Operation<?>) call.getArgument(2)).materialize(readSql, ACTOR));
        when(staff.reconcilePublication(any(), eq(reader), any())).thenAnswer(call ->
            ((Operation<?>) call.getArgument(2)).materialize(readSql, ACTOR));
        when(writeSql.queryForObject("select content_publisher.check_writer(?,?)", Boolean.class,
            ACTOR.id(), ACTOR.securityRevision())).thenReturn(true);
        when(readSql.queryForObject("select publication_staff.check_reader(?,?)", Boolean.class,
            ACTOR.id(), ACTOR.securityRevision())).thenReturn(true);
    }

    private static DataAccessResourceFailureException sql(String state) {
        return new DataAccessResourceFailureException("fixture", new SQLException("private SQL details", state));
    }
}

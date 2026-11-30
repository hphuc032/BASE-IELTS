package com.baseielts.platform.content.exercise;

import com.baseielts.platform.identity.StaffAuthentication;
import com.baseielts.platform.identity.StaffAuthentication.Actor;
import com.baseielts.platform.identity.StaffAuthentication.Database;
import com.baseielts.platform.identity.StaffAuthentication.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "base.exercise.enabled=true",
    "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
    "spring.datasource.url=jdbc:postgresql://localhost/base_ielts_test",
    "spring.datasource.username=fixture",
    "spring.datasource.password=fixture"
})
@AutoConfigureMockMvc
class ExerciseRouteBoundaryTest {
    private static final String ROOT = "/api/v1/teacher/exercises";
    private static final UUID ROOT_ID = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID VERSION_ID = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final String CLONES = ROOT + "/" + ROOT_ID + "/drafts";
    private static final String DRAFT = CLONES + "/" + VERSION_ID;
    private static final String PREVIEW = DRAFT + "/preview";
    private static final Actor ACTOR = new Actor(UUID.fromString("10000000-0000-4000-8000-000000000003"), 6);

    @Autowired private MockMvc mvc;
    @MockitoBean private StaffAuthentication staff;
    @MockitoBean private ExerciseStaffApi.Databases databases;

    private final Database reader = mock(Database.class);
    private final Database writer = mock(Database.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @BeforeEach
    void wireFixtureDatabases() {
        when(databases.reader()).thenReturn(reader);
        when(databases.writer()).thenReturn(writer);
    }

    @Test
    void onlyApprovedRoutesEnterStaffAuthUsingTheRightDatabase() throws Exception {
        var denied = mock(StaffAuthentication.Denied.class);
        when(denied.error()).thenReturn(StaffAuthentication.Rejection.AUTH_REQUIRED);
        when(staff.execute(any(), any(Database.class), any())).thenThrow(denied);
        for (String endpoint : List.of(ROOT, DRAFT, PREVIEW)) {
            mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
            verify(staff).execute(any(), eq(reader), any());
            clearInvocations(staff);
        }
        for (String endpoint : List.of(ROOT, CLONES)) {
            mvc.perform(post(endpoint).contentType("application/json").content("{}"))
                    .andExpect(status().isUnauthorized());
            verify(staff).execute(any(), eq(writer), any());
            clearInvocations(staff);
        }
        mvc.perform(put(DRAFT).contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        verify(staff).execute(any(), eq(writer), any());
        clearInvocations(staff);

        for (var request : List.of(head(DRAFT), get(ROOT + "/" + ROOT_ID + "/editions/" + VERSION_ID),
                get("/api/v1/exercises"), get("/api/v1/reading/" + ROOT_ID + "/exercises"))) {
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
        for (var request : List.of(delete(DRAFT), post(DRAFT + "/publish"), post(PREVIEW))) {
            mvc.perform(request).andExpect(status().isForbidden());
        }
        verifyNoInteractions(staff, jdbc);
    }

    @Test
    void rejectsBadMediaAndOversizeBeforeStaffAndPreservesScopedCsrfDenial() throws Exception {
        mvc.perform(post(ROOT).contentType("application/json;charset=UTF-16").content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(ROOT).content("{}")).andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(ROOT).contentType("application/json")
                .content(" ".repeat(ExerciseDraftInput.MAX_BODY_BYTES + 1))).andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(staff, jdbc);

        var denied = mock(StaffAuthentication.Denied.class);
        when(denied.error()).thenReturn(StaffAuthentication.Rejection.CSRF_INVALID);
        when(staff.execute(any(), eq(writer), any())).thenThrow(denied);
        mvc.perform(put(DRAFT).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("CSRF_INVALID"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void invalidBodyAndFiltersStillRequireCapabilityBeforeSyntaxResponse() throws Exception {
        authorize();
        when(jdbc.queryForObject("select exercise_staff.check_access(?,?,?)", Boolean.class, ACTOR.id(), 6L, true))
                .thenThrow(sql("RD002"));
        mvc.perform(put(DRAFT).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verify(jdbc).queryForObject("select exercise_staff.check_access(?,?,?)", Boolean.class, ACTOR.id(), 6L, true);

        when(jdbc.queryForObject("select exercise_staff.check_access(?,?,?)", Boolean.class, ACTOR.id(), 6L, false))
                .thenReturn(true);
        mvc.perform(get(ROOT).queryParam("page", "001")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        mvc.perform(get(ROOT + "/invalid/drafts/" + VERSION_ID)).andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("ETag")).andExpect(jsonPath("$.error.details").isEmpty());
    }

    @Test
    void readsPrivateDetailAndSeparateSafePreviewWithStrongEtags() throws Exception {
        authorize();
        String draftJson = """
                {"stableId":"%s","editionId":"%s","versionNumber":1,"revision":2,"state":"DRAFT","slug":"exercise-slug",
                 "passageId":"%s","passageVersionId":"%s","title":"Title","summary":null,"visibility":"PRIVATE",
                 "availableModes":["LEARNING"],"examDurationSeconds":null,"groups":[{"id":"%s","position":1,
                   "instructions":null,"questions":[{"id":"%s","position":1,"type":"TRUE_FALSE_NOT_GIVEN",
                   "prompt":"Check","instructions":null,"points":1,"options":[],"maxWords":null,
                   "marking":{"value":"TRUE"},"evidence":[],"explanation":"staff-answer-sentinel"}]}]}
                """.formatted(ROOT_ID, VERSION_ID, ROOT_ID, VERSION_ID, ROOT_ID, VERSION_ID);
        when(jdbc.queryForObject("select exercise_staff.get_draft(?,?,?,?)::text", String.class,
                ACTOR.id(), 6L, ROOT_ID, VERSION_ID)).thenReturn(draftJson,
                        draftJson.replace("\"slug\":", "\"unexpected\":\"draft-field-sentinel\",\"slug\":"),
                        draftJson.replace("\"prompt\":", "\"unapproved\":\"nested-field-sentinel\",\"prompt\":"));
        mvc.perform(get(DRAFT)).andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.slug").value("exercise-slug"))
                .andExpect(jsonPath("$.data.groups[0].questions[0].marking.value").value("TRUE"))
                .andExpect(jsonPath("$.data.groups[0].questions[0].explanation").value("staff-answer-sentinel"));
        mvc.perform(get(DRAFT)).andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("ETag"))
                .andExpect(content().string(not(containsString("draft-field-sentinel"))));
        mvc.perform(get(DRAFT)).andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("ETag"))
                .andExpect(content().string(not(containsString("nested-field-sentinel"))));

        when(jdbc.queryForObject("select exercise_staff.get_preview(?,?,?,?)::text", String.class,
                ACTOR.id(), 6L, ROOT_ID, VERSION_ID)).thenReturn("""
                {"revision":2,"preview":{"draft":true,"title":"Title","summary":null,"availableModes":["LEARNING"],
                  "examDurationSeconds":null,"groups":[{"instructions":null,"questions":[{"type":"TRUE_FALSE_NOT_GIVEN",
                  "prompt":"Check","instructions":null,"options":[],"maxWords":null}]}]}}
                """);
        mvc.perform(get(PREVIEW)).andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.data.groups[0].questions[0].prompt").value("Check"))
                .andExpect(jsonPath("$.data.slug").doesNotExist())
                .andExpect(content().string(not(containsString("staff-answer-sentinel"))))
                .andExpect(jsonPath("$.data.groups[0].questions[0].marking").doesNotExist());
    }

    @Test
    void previewFailsClosedOnUnexpectedPrivateSqlOutputAndConcealsDetails() throws Exception {
        authorize();
        when(jdbc.queryForObject("select exercise_staff.get_preview(?,?,?,?)::text", String.class,
                ACTOR.id(), 6L, ROOT_ID, VERSION_ID)).thenReturn("""
                {"revision":1,"preview":{"draft":true,"title":"Title","marking":"hidden-sentinel","groups":[]}}
                """).thenThrow(sql("RD003"));
        mvc.perform(get(PREVIEW)).andExpect(status().isServiceUnavailable())
                .andExpect(content().string(not(containsString("hidden-sentinel"))))
                .andExpect(header().doesNotExist("ETag"));
        mvc.perform(get(PREVIEW)).andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("ETag")).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void sqlControlsRevisionAndEvidenceErrorsWithNoSuccessEtag() throws Exception {
        authorize();
        when(jdbc.queryForObject(eq("select exercise_staff.mutate_exercise(?,?,?,?,?,?::jsonb,?,?)::text"),
                eq(String.class), eq("EDIT"), eq(ACTOR.id()), eq(6L), eq(ROOT_ID), eq(VERSION_ID), anyString(),
                isNull(), any(UUID.class))).thenThrow(sql("RD005"));
        when(jdbc.queryForObject(eq("select exercise_staff.mutate_exercise(?,?,?,?,?,?::jsonb,?,?)::text"),
                eq(String.class), eq("EDIT"), eq(ACTOR.id()), eq(6L), eq(ROOT_ID), eq(VERSION_ID), anyString(),
                eq(-1L), any(UUID.class))).thenThrow(sql("RD007"));
        when(jdbc.queryForObject(eq("select exercise_staff.mutate_exercise(?,?,?,?,?,?::jsonb,?,?)::text"),
                eq(String.class), eq("EDIT"), eq(ACTOR.id()), eq(6L), eq(ROOT_ID), eq(VERSION_ID), anyString(),
                eq(1L), any(UUID.class))).thenThrow(sql("RD006"));
        when(jdbc.queryForObject(eq("select exercise_staff.mutate_exercise(?,?,?,?,?,?::jsonb,?,?)::text"),
                eq(String.class), eq("EDIT"), eq(ACTOR.id()), eq(6L), eq(ROOT_ID), eq(VERSION_ID), anyString(),
                eq(2L), any(UUID.class))).thenThrow(sql("RD011"));
        byte[] request = ExerciseDraftInputTest.body(ExerciseDraftInputTest.PIN, "[]", "[\"LEARNING\"]", "");
        mvc.perform(put(DRAFT).contentType("application/json").content(request))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(put(DRAFT).contentType("application/json").content(request).header("If-Match", "W/\"2\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_PRECONDITION"));
        mvc.perform(put(DRAFT).contentType("application/json").content(request).header("If-Match", "\"1\""))
                .andExpect(status().isPreconditionFailed()).andExpect(header().doesNotExist("ETag"));
        mvc.perform(put(DRAFT).contentType("application/json").content(request).header("If-Match", "\"2\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_EVIDENCE"));
    }

    private void authorize() {
        when(staff.execute(any(), any(Database.class), any())).thenAnswer(call ->
                call.<Operation<?>>getArgument(2).materialize(jdbc, ACTOR));
    }

    private static RuntimeException sql(String state) {
        return new DataAccessResourceFailureException("test failure", new SQLException("database-sentinel", state));
    }
}

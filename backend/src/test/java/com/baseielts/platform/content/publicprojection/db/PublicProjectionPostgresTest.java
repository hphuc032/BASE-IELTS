package com.baseielts.platform.content.publicprojection.db;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_M25_PUBLIC_MODE", matches = "fresh|upgrade")
class PublicProjectionPostgresTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String URL = System.getenv("BASE_TEST_M25_PUBLIC_URL");
    private static final String READER = "content_public_reader";
    private static final Set<String> ENTRY_POINTS = Set.of(
        "catalog_courses", "catalog_levels", "catalog_lessons", "lesson_reading", "passage_list",
        "passage_detail_by_id", "passage_detail_by_slug", "exercise_list", "exercise_detail_by_id",
        "exercise_detail_by_slug");

    @Test
    void publicLoginHasOnlyTheApprovedProjectorBoundary() throws Exception {
        try (var reader = open(false); var owner = open(true)) {
            assertEquals(READER, string(reader, "select session_user"));
            assertEquals("170012", string(reader, "show server_version_num"));
            Set<String> callable = new HashSet<>();
            try (var query = owner.createStatement(); var rows = query.executeQuery("""
                select p.proname, pg_get_function_identity_arguments(p.oid), p.prosecdef,
                       pg_get_userbyid(p.proowner), p.proconfig::text,
                       has_function_privilege('content_public_reader', p.oid, 'execute'),
                       exists(select from aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
                              where a.grantee=0 and a.privilege_type='EXECUTE')
                from pg_proc p join pg_namespace n on n.oid=p.pronamespace
                where n.nspname='public_projection' order by p.proname
                """)) {
                while (rows.next()) {
                    assertFalse(rows.getBoolean(7), rows.getString(1));
                    if (!rows.getBoolean(6)) continue;
                    assertTrue(callable.add(rows.getString(1)), "unexpected overload");
                    assertTrue(rows.getBoolean(3));
                    assertEquals("content_public_projection_owner", rows.getString(4));
                    assertTrue(rows.getString(5).contains("search_path=pg_catalog, pg_temp"));
                    System.out.printf("M25 effective EXECUTE %s(%s) owner=%s PUBLIC=false%n",
                        rows.getString(1), rows.getString(2), rows.getString(4));
                }
            }
            assertEquals(ENTRY_POINTS, callable);
            try (var query = owner.createStatement(); var rows = query.executeQuery("""
                select table_schema, table_name, column_name, privilege_type
                from information_schema.column_privileges
                where grantee='content_public_projection_owner'
                  and table_schema in ('content_catalog','content_reading')
                order by 1,2,3,4
                """)) {
                Set<String> granted = new HashSet<>();
                while (rows.next()) {
                    String column = rows.getString(2) + "." + rows.getString(3);
                    assertEquals("SELECT", rows.getString(4));
                    assertTrue(granted.add(column));
                    System.out.printf("M25 owner column %s.%s%n", rows.getString(1), column);
                }
                assertEquals(Set.of(
                    "course.id", "course.slug", "course.title", "course.description", "course.display_order", "course.status",
                    "course_level.id", "course_level.course_id", "course_level.code", "course_level.name",
                    "course_level.description", "course_level.display_order", "course_level.status",
                    "reading_lesson.id", "reading_lesson.level_id", "reading_lesson.slug", "reading_lesson.title",
                    "reading_lesson.description", "reading_lesson.display_order", "reading_lesson.status",
                    "passages.id", "passages.slug", "passages.current_version_id", "passages.archived_at",
                    "passage_versions.id", "passage_versions.passage_id", "passage_versions.title", "passage_versions.summary",
                    "passage_versions.topic_id", "passage_versions.frozen_at", "passage_versions.state", "passage_versions.visibility",
                    "paragraphs.passage_version_id", "paragraphs.position", "paragraphs.heading", "paragraphs.body",
                    "topics.id", "topics.slug", "topics.label", "placement.passage_id", "placement.lesson_id", "placement.position",
                    "exercises.id", "exercises.slug", "exercises.passage_id", "exercises.current_version_id", "exercises.archived_at",
                    "exercise_versions.id", "exercise_versions.exercise_id", "exercise_versions.passage_id",
                    "exercise_versions.passage_version_id", "exercise_versions.title", "exercise_versions.summary",
                    "exercise_versions.available_modes", "exercise_versions.exam_duration_seconds", "exercise_versions.frozen_at",
                    "exercise_versions.state", "exercise_versions.visibility"), granted);
            }
            for (String statement : List.of(
                "select * from content_catalog.course", "select * from content_reading.paragraphs",
                "select * from content_reading.translations", "select * from content_reading.marking",
                "select * from content_reading.evidence", "select * from content_catalog.content_audit_events",
                "select * from identity.users", "select * from public_projection.eligible_passage",
                "select * from public_projection.active_lesson", "select public_projection.check_page(0, 20, null)",
                "select exercise_staff.check_reader(null, 0)", "select reading_staff.check_reader(null, 0)",
                "select publication_staff.check_reader(null, 0)", "select content_publisher.check_writer(null, 0)",
                "update content_catalog.course set title='fixture'", "delete from content_reading.passages",
                "create table public_projection.m25_probe (x integer)", "create table public.m25_probe (x integer)",
                "create temporary table m25_probe (x integer)", "set role content_public_projection_owner",
                "set role identity_migration_owner")) {
                denied(reader, "42501", statement);
            }

            exec(owner, "begin");
            try {
                exec(owner, "revoke execute on function public_projection.catalog_courses(integer,integer,text) from content_public_reader");
                exec(owner, "set local role content_public_reader");
                denied(owner, "42501", "select public_projection.catalog_courses(0,20,null)");
            } finally {
                exec(owner, "rollback");
            }
            assertNotNull(projection(reader, "catalog_courses(0,20,null)"));
        }
    }

    @Test
    void catalogsConcealInactiveAncestryAndKeepPlacementSeparate() throws Exception {
        try (var reader = open(false); var owner = open(true)) {
            UUID active = id(owner, "course:m25-active");
            UUID inactive = id(owner, "course:m25-inactive");
            UUID empty = id(owner, "course:m25-empty");
            var course = projection(reader, "catalog_courses(0,50,?)", "việt %_");
            keys(course, "data", "page");
            page(course, 0, 50, 1, 1);
            var record = course.path("data").get(0);
            keys(record, "id", "slug", "title", "description", "displayOrder");
            assertTrue(record.get("description").isNull());
            assertEquals(active.toString(), record.path("id").asText());
            assertEquals(0, projection(reader, "catalog_courses(0,20,?)", "x%_").path("data").size());
            page(projection(reader, "catalog_courses(99,50,?)", "việt"), 99, 50, 1, 1);
            assertEquals(0, projection(reader, "catalog_courses(99,50,?)", "việt").path("data").size());
            var ordered = projection(reader, "catalog_courses(0,50,?)", "m25-").path("data");
            assertEquals(List.of(active, empty).stream().sorted((a,b) -> a.toString().compareTo(b.toString()))
                .map(UUID::toString).toList(), values(ordered, "id"));

            assertNull(projection(reader, "catalog_levels(?,0,20,null)", inactive));
            page(projection(reader, "catalog_levels(?,0,20,null)", empty), 0, 20, 0, 0);
            var level = projection(reader, "catalog_levels(?,0,20,?)", active, "ACTIVE LEVEL").path("data").get(0);
            keys(level, "id", "code", "name", "description", "displayOrder");
            assertNull(projection(reader, "catalog_lessons(?,0,20,null)", id(owner, "level:m25-hidden-level")));
            page(projection(reader, "catalog_lessons(?,0,20,null)", id(owner, "level:m25-empty-level")), 0, 20, 0, 0);
            var lesson = projection(reader, "lesson_reading(?,0,20)", id(owner, "lesson:m25-lesson"));
            keys(lesson, "data", "page");
            keys(lesson.path("data"), "lesson", "passages");
            keys(lesson.at("/data/lesson"), "id", "slug", "title", "description", "displayOrder");
            assertEquals(List.of("m25-placed", "m25-passage"), values(lesson.at("/data/passages"), "slug"));
            page(lesson, 0, 20, 2, 1);
            page(projection(reader, "lesson_reading(?,0,20)", id(owner, "lesson:m25-empty-lesson")), 0, 20, 0, 0);
            assertNull(projection(reader, "lesson_reading(?,0,20)", id(owner, "lesson:m25-hidden-lesson")));
            assertNotNull(projection(reader, "passage_detail_by_slug(?)", "m25-independent"));
        }
    }

    @Test
    void readingAndExerciseExposeOnlyCurrentAllowlistedValues() throws Exception {
        try (var reader = open(false); var owner = open(true)) {
            UUID passage = id(owner, "passage:m25-passage");
            var detail = projection(reader, "passage_detail_by_id(?)", passage);
            assertEquals(detail, projection(reader, "passage_detail_by_slug(?)", "m25-passage"));
            keys(detail, "data");
            keys(detail.path("data"), "id", "slug", "title", "summary", "topic", "paragraphs");
            var paragraphs = detail.at("/data/paragraphs");
            assertEquals(List.of("m25-passage paragraph 1", "m25-passage paragraph 2"), values(paragraphs, "body"));
            keys(paragraphs.get(0), "heading", "body");
            assertTrue(paragraphs.get(1).get("heading").isNull());
            keys(detail.at("/data/topic"), "id", "slug", "name");
            assertFalse(detail.toString().contains("PRIVATE_"));
            var list = projection(reader, "passage_list(0,20,?,?)", "việt", id(owner, "topic"));
            keys(list.at("/data/0"), "id", "slug", "title", "summary", "topic");
            page(list, 0, 20, 1, 1);
            page(projection(reader, "passage_list(0,20,null,?)", new UUID(0, 0)), 0, 20, 0, 0);
            for (String slug : List.of("m25-private", "m25-draft", "m25-withdrawn", "m25-archived-passage")) {
                assertNull(projection(reader, "passage_detail_by_slug(?)", slug));
                assertNull(projection(reader, "passage_detail_by_id(?)", id(owner, "passage:" + slug)));
            }

            var exercise = projection(reader, "exercise_detail_by_slug(?)", "m25-exercise");
            assertEquals(exercise, projection(reader, "exercise_detail_by_id(?)", id(owner, "exercise:m25-exercise")));
            keys(exercise.path("data"), "id", "slug", "title", "summary", "modes", "examDurationSeconds");
            assertEquals(List.of("LEARNING", "EXAM"), values(exercise.at("/data/modes"), null));
            assertEquals(120, exercise.at("/data/examDurationSeconds").asInt());
            assertFalse(exercise.toString().contains("PRIVATE_"));
            page(projection(reader, "exercise_list(?,0,20,null)", passage), 0, 20, 1, 1);
            assertNotNull(projection(reader, "exercise_list(null,0,20,?)", "M25-exercise"));
            assertNull(projection(reader, "exercise_list(?,0,20,null)", id(owner, "passage:m25-private")));
            page(projection(reader, "exercise_list(?,0,20,null)", id(owner, "passage:m25-independent")), 0, 20, 0, 0);
            for (String slug : List.of("m25-exercise-stale", "m25-exercise-private", "m25-exercise-draft",
                "m25-exercise-withdrawn", "m25-exercise-archived")) {
                assertNull(projection(reader, "exercise_detail_by_slug(?)", slug));
            }
            assertNotNull(projection(reader, "catalog_courses(0,20,?)", "😀".repeat(100)));
            invalid(reader, "catalog_courses(0,20,?)", "😀".repeat(101));
            invalid(reader, "catalog_courses(0,20,?)", "");
            invalid(reader, "catalog_courses(100,20,null)");
            invalid(reader, "catalog_courses(-1,20,null)");
            invalid(reader, "catalog_courses(0,51,null)");
            invalid(reader, "catalog_courses(0,0,null)");
            invalid(reader, "passage_detail_by_slug(?)", "NOT-CANONICAL");
            invalid(reader, "passage_detail_by_id(null)");
        }
    }

    @Test
    void snapshotsKeepFourExercisePointersAndNestedCountsCoherentAcrossCommits() throws Exception {
        try (var writer = open(true); var snapshot = open(false); var fresh = open(false)) {
            UUID passage = id(writer, "passage:m25-bundle");
            UUID foreignEdition = id(writer, "passage-edition-1:m25-passage");
            var wrongPointer = assertThrows(SQLException.class, () -> update(writer,
                "update content_reading.passages set current_version_id=? where id=?", foreignEdition, passage));
            assertTrue(Set.of("23503", "23514").contains(wrongPointer.getSQLState()));

            assertNotNull(projection(fresh, "exercise_detail_by_slug(?)", "m25-bundle-ex-1"));
            exec(snapshot, "begin isolation level repeatable read read only");
            try {
                assertBundle(snapshot, passage, " first");
                exec(writer, "begin");
                try {
                    assertEquals(1, update(writer, """
                        update content_reading.passage_versions set state='FROZEN', frozen_at=now()
                        where id=md5('m25:passage-edition-2:m25-bundle')::uuid
                        """));
                    assertEquals(4, update(writer, """
                        update content_reading.exercise_versions set state='FROZEN', frozen_at=now()
                        where passage_version_id=md5('m25:passage-edition-2:m25-bundle')::uuid
                        """));
                    assertEquals(1, update(writer, """
                        update content_reading.passages set current_version_id=md5('m25:passage-edition-2:m25-bundle')::uuid
                        where id=?
                        """, passage));
                    assertBundle(fresh, passage, " first");
                    assertEquals(4, update(writer, """
                        update content_reading.exercises set current_version_id=md5('m25:exercise-edition-2:' || slug)::uuid
                        where passage_id=?
                        """, passage));
                    assertBundle(fresh, passage, " first");
                    exec(writer, "commit");
                } finally {
                    exec(writer, "rollback");
                }
                assertBundle(fresh, passage, " second");
                assertBundle(snapshot, passage, " first");
                assertEquals("Bundle edition two", projection(fresh, "passage_detail_by_id(?)", passage)
                    .at("/data/paragraphs/0/body").asText());
            } finally {
                exec(snapshot, "rollback");
            }

            // A live PUBLIC parent remains readable when an Exercise points to one of its historical editions.
            assertEquals(1, update(writer, """
                update content_reading.exercises set current_version_id=md5('m25:exercise-edition-1:m25-bundle-ex-1')::uuid
                where slug='m25-bundle-ex-1'
                """));
            assertNotNull(projection(fresh, "passage_detail_by_id(?)", passage));
            assertNull(projection(fresh, "exercise_detail_by_slug(?)", "m25-bundle-ex-1"));
            page(projection(fresh, "exercise_list(?,0,20,null)", passage), 0, 20, 3, 1);
            assertEquals(1, update(writer, """
                update content_reading.exercises set current_version_id=md5('m25:exercise-edition-2:m25-bundle-ex-1')::uuid
                where slug='m25-bundle-ex-1'
                """));

            // Exercise eligibility depends on the exact current parent even while the exercise pointers survive.
            hideAtCommit(writer, snapshot, fresh, passage, false);
            assertEquals(1, update(writer, """
                update content_reading.passages set current_version_id=md5('m25:passage-edition-2:m25-bundle')::uuid
                where id=?
                """, passage));
            hideAtCommit(writer, snapshot, fresh, passage, true);
        }
    }

    private static void hideAtCommit(Connection writer, Connection snapshot, Connection fresh, UUID passage,
                                     boolean archive) throws Exception {
        exec(snapshot, "begin isolation level repeatable read read only");
        try {
            assertBundle(snapshot, passage, " second");
            exec(writer, "begin");
            try {
                assertEquals(1, update(writer, """
                    update content_reading.passages set current_version_id=null,
                        archived_at=case when ? then now() else archived_at end where id=?
                    """, archive, passage));
                assertBundle(fresh, passage, " second");
                exec(writer, "commit");
            } finally {
                exec(writer, "rollback");
            }
            assertBundle(snapshot, passage, " second");
            assertNull(projection(fresh, "exercise_list(?,0,20,null)", passage));
            assertNull(projection(fresh, "passage_detail_by_id(?)", passage));
            assertNull(projection(fresh, "exercise_detail_by_slug(?)", "m25-bundle-ex-1"));
        } finally {
            exec(snapshot, "rollback");
        }
    }

    private static void assertBundle(Connection connection, UUID passage, String suffix) throws Exception {
        var result = projection(connection, "exercise_list(?,0,20,null)", passage);
        page(result, 0, 20, 4, 1);
        var rows = result.path("data");
        assertEquals(4, rows.size());
        for (JsonNode row : rows) assertTrue(row.path("title").asText().endsWith(suffix));
    }

    private static Connection open(boolean owner) throws SQLException {
        assertNotNull(URL);
        assertTrue(URL.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/m25_public_(fresh|upgrade)_[a-f0-9]{32}"));
        return DriverManager.getConnection(URL, owner ? "postgres" : READER,
            System.getenv(owner ? "BASE_TEST_M25_OWNER_PASSWORD" : "BASE_TEST_M25_PUBLIC_PASSWORD"));
    }

    private static UUID id(Connection owner, String name) throws SQLException {
        try (var query = owner.prepareStatement("select md5(?)::uuid")) {
            query.setString(1, "m25:" + name);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getObject(1, UUID.class);
            }
        }
    }

    private static String string(Connection connection, String sql) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    private static JsonNode projection(Connection connection, String call, Object... values) throws Exception {
        try (var query = connection.prepareStatement("select public_projection." + call)) {
            bind(query, values);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                String value = rows.getString(1);
                return value == null ? null : JSON.readTree(value);
            }
        }
    }

    private static int update(Connection connection, String sql, Object... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            bind(query, values);
            return query.executeUpdate();
        }
    }

    private static void bind(java.sql.PreparedStatement query, Object[] values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == null) query.setNull(i + 1, Types.OTHER);
            else query.setObject(i + 1, values[i]);
        }
    }

    private static void exec(Connection connection, String sql) throws SQLException {
        try (var query = connection.createStatement()) {
            query.execute(sql);
        }
    }

    private static void denied(Connection connection, String state, String sql) {
        assertEquals(state, assertThrows(SQLException.class, () -> exec(connection, sql), sql).getSQLState(), sql);
    }

    private static void invalid(Connection connection, String call, Object... values) {
        assertEquals("PP001", assertThrows(SQLException.class, () -> projection(connection, call, values)).getSQLState(), call);
    }

    private static void keys(JsonNode object, String... fields) {
        assertTrue(object.isObject(), object::toString);
        Set<String> actual = new HashSet<>();
        object.fieldNames().forEachRemaining(actual::add);
        assertEquals(Set.of(fields), actual);
    }

    private static void page(JsonNode result, int number, int size, int total, int pages) {
        var page = result.path("page");
        keys(page, "number", "size", "totalElements", "totalPages");
        assertEquals(number, page.path("number").asInt());
        assertEquals(size, page.path("size").asInt());
        assertEquals(total, page.path("totalElements").asInt());
        assertEquals(pages, page.path("totalPages").asInt());
    }

    private static List<String> values(JsonNode array, String field) {
        assertTrue(array.isArray());
        List<String> result = new ArrayList<>();
        for (JsonNode item : array) result.add((field == null ? item : item.path(field)).asText());
        return result;
    }
}

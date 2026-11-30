package com.baseielts.platform.content.reading;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "BASE_TEST_EXERCISE_MIGRATION", matches = "fresh|upgrade")
class ExerciseStoragePostgresTest {
    private static final String USER = "base_ielts_migration";
    private static final String OWNER = "identity_migration_owner";
    private static final String URL = System.getenv("BASE_TEST_EXERCISE_DB");
    private static final String PASSWORD = System.getenv("BASE_TEST_EXERCISE_MIGRATION_PASSWORD");

    @Test
    void migratesAndEnforcesExerciseGraph() throws SQLException {
        assertTrue(URL.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/exercise_(fresh|upgrade)_[a-f0-9]{12}"));
        boolean upgrade = "upgrade".equals(System.getenv("BASE_TEST_EXERCISE_MIGRATION"));
        if (upgrade) {
            assertEquals(20, flyway("17.3").migrate().migrationsExecuted);
            try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
                 var statement = connection.createStatement()) {
                statement.execute("SET ROLE " + OWNER);
                createPassages(statement);
            }
        }
        Flyway latest = flyway("20");
        assertEquals(upgrade ? 1 : 21, latest.migrate().migrationsExecuted);
        latest.validate();
        assertEquals(0, latest.migrate().migrationsExecuted);
        assertEquals("20", latest.info().current().getVersion().getVersion());

        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
             var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("SET LOCAL ROLE " + OWNER);
            try {
                if (!upgrade) {
                    createPassages(statement);
                }
                try (var server = statement.executeQuery("SELECT current_setting('server_version_num')")) {
                    assertTrue(server.next());
                    assertEquals("170012", server.getString(1));
                }
                assertEquals(2, statement.executeUpdate("""
                    INSERT INTO content_reading.exercises(slug,passage_id,author_id)
                    SELECT 'exercise-' || p.slug,p.id,p.author_id FROM content_reading.passages p
                    """));
                String editions = """
                    INSERT INTO content_reading.exercise_versions(
                        exercise_id,passage_id,passage_version_id,version_no,title,visibility,
                        available_modes,exam_duration_seconds)
                    SELECT e.id,e.passage_id,v.id,%d,'Exercise','PRIVATE',%s,%s
                    FROM content_reading.exercises e JOIN content_reading.passage_versions v ON %s
                    WHERE e.slug='exercise-' || v.title
                    """;
                assertDatabaseError(statement, "23514", editions.formatted(1, "ARRAY['EXAM']::content_reading.exercise_mode[]",
                    "null", "v.passage_id=e.passage_id"));
                assertDatabaseError(statement, "23514", editions.formatted(1, "'{EXAM,LEARNING}'",
                    "100", "v.passage_id=e.passage_id"));
                assertDatabaseError(statement, "23514", editions.formatted(1, "'{LEARNING}'",
                    "100", "v.passage_id=e.passage_id"));
                assertDatabaseError(statement, "23514", editions.formatted(1, "'{EXAM}'",
                    "86401", "v.passage_id=e.passage_id"));
                assertDatabaseError(statement, "23503", editions.replace("e.slug='exercise-' || v.title", "e.slug='exercise-a' AND v.title='b'")
                    .formatted(1, "'{EXAM}'", "1", "v.passage_id<>e.passage_id"));
                assertEquals(2, statement.executeUpdate(editions.formatted(1, "'{LEARNING,EXAM}'", "86400",
                    "v.passage_id=e.passage_id")));
                assertDatabaseError(statement, "23505", editions.formatted(2, "'{EXAM}'", "1", "v.passage_id=e.passage_id"));

                statement.executeUpdate("""
                    INSERT INTO content_reading.question_groups(exercise_version_id,position)
                    SELECT id,1 FROM content_reading.exercise_versions
                    """);
                assertDatabaseError(statement, "23503", """
                    INSERT INTO content_reading.questions(exercise_version_id,group_id,position,type,prompt,points)
                    SELECT v.id,g.id,1,'TRUE_FALSE_NOT_GIVEN','Wrong group',1
                    FROM content_reading.exercise_versions v CROSS JOIN content_reading.question_groups g
                    WHERE v.id<>g.exercise_version_id
                    """);
                statement.executeUpdate("""
                    INSERT INTO content_reading.questions(exercise_version_id,group_id,position,type,prompt,points)
                    SELECT exercise_version_id,id,1,'MULTIPLE_CHOICE_SINGLE','Pick one',1 FROM content_reading.question_groups
                    """);
                statement.executeUpdate("""
                    INSERT INTO content_reading.options(question_id,position,key,content)
                    SELECT id,1,'first','First' FROM content_reading.questions
                    """);
                assertDatabaseError(statement, "23503", """
                    INSERT INTO content_reading.marking(question_id,type,correct_option_id)
                    SELECT q.id,q.type,o.id FROM content_reading.questions q CROSS JOIN content_reading.options o
                    WHERE o.question_id<>q.id
                    """);
                assertDatabaseError(statement, "23503", """
                    INSERT INTO content_reading.marking(question_id,type,enum_value)
                    SELECT id,'TRUE_FALSE_NOT_GIVEN','TRUE' FROM content_reading.questions
                    """);
                statement.executeUpdate("""
                    INSERT INTO content_reading.marking(question_id,type,correct_option_id)
                    SELECT q.id,q.type,o.id FROM content_reading.questions q JOIN content_reading.options o ON o.question_id=q.id
                    """);
                statement.executeUpdate("""
                    INSERT INTO content_reading.explanations(question_id,explanation)
                    SELECT id,'Private explanation' FROM content_reading.questions
                    """);

                String evidence = """
                    INSERT INTO content_reading.evidence(exercise_version_id,question_id,passage_version_id,paragraph_id)
                    SELECT v.id,q.id,%s,p.id
                    FROM content_reading.exercise_versions v
                    JOIN content_reading.questions q ON %s
                    JOIN content_reading.paragraphs p ON %s
                    """;
                assertDatabaseError(statement, "23503", evidence.formatted("v.passage_version_id",
                    "q.exercise_version_id<>v.id", "p.passage_version_id=v.passage_version_id"));
                assertDatabaseError(statement, "23503", evidence.formatted("p.passage_version_id",
                    "q.exercise_version_id=v.id", "p.passage_version_id<>v.passage_version_id"));
                assertDatabaseError(statement, "23503", evidence.formatted("v.passage_version_id",
                    "q.exercise_version_id=v.id", "p.passage_version_id<>v.passage_version_id"));
                String valid = evidence.formatted("v.passage_version_id", "q.exercise_version_id=v.id",
                    "p.passage_version_id=v.passage_version_id");
                assertEquals(2, statement.executeUpdate(valid));
                assertDatabaseError(statement, "23505", valid);
                assertDatabaseError(statement, "23503", "DELETE FROM content_reading.paragraphs");
                statement.executeUpdate("UPDATE content_reading.exercise_versions SET state='FROZEN',frozen_at=now()");
                assertDatabaseError(statement, "23514", "UPDATE content_reading.exercise_versions SET title='Changed'");
                assertDatabaseError(statement, "23514", "UPDATE content_reading.question_groups SET position=2");
                assertDatabaseError(statement, "23514", "UPDATE content_reading.questions SET prompt='Changed'");
                assertDatabaseError(statement, "23514", "UPDATE content_reading.options SET content='Changed'");
                assertDatabaseError(statement, "23514", "DELETE FROM content_reading.marking");
                assertDatabaseError(statement, "23514", "DELETE FROM content_reading.evidence");
                assertDatabaseError(statement, "23514", "UPDATE content_reading.explanations SET explanation='Changed'");
                try (var grant = statement.executeQuery("""
                    SELECT pg_catalog.has_table_privilege('base_ielts_runtime','content_reading.marking','SELECT'),
                           pg_catalog.has_table_privilege('base_ielts_runtime','content_reading.explanations','SELECT'),
                           pg_catalog.has_table_privilege('base_ielts_runtime','content_reading.evidence','SELECT')
                    """)) {
                    assertTrue(grant.next());
                    assertFalse(grant.getBoolean(1));
                    assertFalse(grant.getBoolean(2));
                    assertFalse(grant.getBoolean(3));
                }
            } finally {
                connection.rollback();
            }
        }
    }

    private static Flyway flyway(String version) {
        return Flyway.configure().dataSource(URL, USER, PASSWORD).defaultSchema("identity")
            .initSql("SET ROLE " + OWNER).target(version).load();
    }

    private static void createPassages(Statement statement) throws SQLException {
        statement.executeUpdate("""
            WITH actor AS (
                INSERT INTO identity.users(canonical_email,display_name)
                VALUES ('exercise-storage@example.test','Exercise storage') RETURNING id
            ), passages AS (
                INSERT INTO content_reading.passages(slug,author_id)
                SELECT slug,actor.id FROM actor CROSS JOIN (VALUES ('a'),('b')) AS roots(slug)
                RETURNING id,slug
            ), editions AS (
                INSERT INTO content_reading.passage_versions(passage_id,version_no,title,visibility)
                SELECT id,1,slug,'PRIVATE' FROM passages RETURNING id
            )
            INSERT INTO content_reading.paragraphs(passage_version_id,position,body)
            SELECT id,1,'Paragraph text' FROM editions
            """);
    }

    private static void assertDatabaseError(Statement statement, String sqlState, String sql) throws SQLException {
        var connection = statement.getConnection();
        var checkpoint = connection.setSavepoint();
        try {
            assertEquals(sqlState, assertThrows(SQLException.class, () -> statement.executeUpdate(sql)).getSQLState());
        } finally {
            connection.rollback(checkpoint);
            connection.releaseSavepoint(checkpoint);
        }
    }
}

-- Only for isolated PostgreSQL Exercise integration fixtures.
DO $fixture_roles$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_catalog.pg_roles WHERE rolname = 'content_exercise_reader_owner') THEN
        CREATE ROLE content_exercise_reader_owner NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT FROM pg_catalog.pg_roles WHERE rolname = 'content_exercise_writer_owner') THEN
        CREATE ROLE content_exercise_writer_owner NOLOGIN;
    END IF;
END;
$fixture_roles$;

GRANT USAGE ON SCHEMA exercise_staff TO content_exercise_reader_owner, content_exercise_writer_owner,
    content_staff_reader, content_author_writer;
GRANT USAGE ON SCHEMA content_reading, reading_staff TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT USAGE ON SCHEMA content_catalog TO content_exercise_writer_owner;
GRANT USAGE ON TYPE content_reading.exercise_mode, content_reading.question_type, content_reading.classification_answer,
    content_reading.version_state, content_reading.visibility TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT USAGE ON TYPE content_catalog.catalog_action, content_catalog.catalog_entity TO content_exercise_writer_owner;

GRANT EXECUTE ON FUNCTION reading_staff.check_reader(uuid,bigint) TO content_exercise_reader_owner;
GRANT EXECUTE ON FUNCTION reading_staff.check_writer(uuid,bigint), reading_staff.require_revision(bigint,bigint) TO content_exercise_writer_owner;

GRANT SELECT (id, slug, current_version_id, archived_at) ON content_reading.exercises TO content_exercise_reader_owner;
GRANT SELECT (id, slug, passage_id, archived_at), INSERT (slug, passage_id, author_id), UPDATE (id)
    ON content_reading.exercises TO content_exercise_writer_owner;
GRANT SELECT (id, exercise_id, passage_id, passage_version_id, version_no, revision, state, visibility,
              title, summary, available_modes, exam_duration_seconds)
    ON content_reading.exercise_versions TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT INSERT (exercise_id, passage_id, passage_version_id, version_no, visibility, title, summary,
              available_modes, exam_duration_seconds, base_version_id),
      UPDATE (passage_version_id, title, summary, visibility, available_modes, exam_duration_seconds, revision)
    ON content_reading.exercise_versions TO content_exercise_writer_owner;
GRANT SELECT (id, archived_at), UPDATE (id) ON content_reading.passages TO content_exercise_writer_owner;
GRANT SELECT (id, passage_id) ON content_reading.passage_versions TO content_exercise_writer_owner;
GRANT SELECT (id, passage_version_id) ON content_reading.paragraphs TO content_exercise_writer_owner;

GRANT SELECT (id, exercise_version_id, position, instructions)
    ON content_reading.question_groups TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT SELECT (id, exercise_version_id, group_id, position, type, prompt, instructions, points, max_words)
    ON content_reading.questions TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT SELECT (id, question_id, position, key, content)
    ON content_reading.options TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT SELECT (question_id, correct_option_id, enum_value, accepted_answers, case_sensitive)
    ON content_reading.marking TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT SELECT (question_id, explanation)
    ON content_reading.explanations TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT SELECT (exercise_version_id, question_id, paragraph_id, locator)
    ON content_reading.evidence TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT INSERT (id, exercise_version_id, position, instructions), DELETE
    ON content_reading.question_groups TO content_exercise_writer_owner;
GRANT INSERT (id, exercise_version_id, group_id, position, type, prompt, instructions, points, max_words), DELETE
    ON content_reading.questions TO content_exercise_writer_owner;
GRANT INSERT (question_id, position, key, content), DELETE ON content_reading.options TO content_exercise_writer_owner;
GRANT INSERT (question_id, type, correct_option_id, enum_value, accepted_answers, case_sensitive), DELETE
    ON content_reading.marking TO content_exercise_writer_owner;
GRANT INSERT (question_id, explanation), DELETE ON content_reading.explanations TO content_exercise_writer_owner;
GRANT INSERT (exercise_version_id, question_id, passage_version_id, paragraph_id, locator), DELETE
    ON content_reading.evidence TO content_exercise_writer_owner;
GRANT INSERT (actor_id, operation, entity_kind, exercise_id, exercise_version_id, revision, request_id)
    ON content_catalog.content_audit_events TO content_exercise_writer_owner;

GRANT EXECUTE ON FUNCTION exercise_staff.require_access(uuid,bigint,boolean),
    exercise_staff.draft_graph(uuid,boolean), exercise_staff.materialize_draft(uuid,uuid)
    TO content_exercise_reader_owner, content_exercise_writer_owner;
GRANT EXECUTE ON FUNCTION exercise_staff.preview_graph(uuid) TO content_exercise_reader_owner;
GRANT EXECUTE ON FUNCTION exercise_staff.compact_size(jsonb), exercise_staff.valid_text(jsonb,integer,boolean,boolean),
    exercise_staff.valid_text_marking(jsonb,integer), exercise_staff.valid_question(jsonb),
    exercise_staff.valid_graph(jsonb), exercise_staff.clear_graph(uuid),
    exercise_staff.insert_graph(uuid,uuid,jsonb) TO content_exercise_writer_owner;

ALTER FUNCTION exercise_staff.check_reader(uuid,bigint) OWNER TO content_exercise_reader_owner;
ALTER FUNCTION exercise_staff.check_writer(uuid,bigint) OWNER TO content_exercise_writer_owner;
ALTER FUNCTION exercise_staff.get_draft(uuid,bigint,uuid,uuid) OWNER TO content_exercise_reader_owner;
ALTER FUNCTION exercise_staff.get_preview(uuid,bigint,uuid,uuid) OWNER TO content_exercise_reader_owner;
ALTER FUNCTION exercise_staff.list_exercises(uuid,bigint,integer,integer,text,text) OWNER TO content_exercise_reader_owner;
ALTER FUNCTION exercise_staff.mutate_exercise(text,uuid,bigint,uuid,uuid,jsonb,bigint,uuid)
    OWNER TO content_exercise_writer_owner;

GRANT EXECUTE ON FUNCTION exercise_staff.check_access(uuid,bigint,boolean) TO content_staff_reader, content_author_writer;
GRANT EXECUTE ON FUNCTION exercise_staff.check_reader(uuid,bigint), exercise_staff.get_draft(uuid,bigint,uuid,uuid),
    exercise_staff.get_preview(uuid,bigint,uuid,uuid), exercise_staff.list_exercises(uuid,bigint,integer,integer,text,text)
    TO content_staff_reader;
GRANT EXECUTE ON FUNCTION exercise_staff.check_writer(uuid,bigint),
    exercise_staff.mutate_exercise(text,uuid,bigint,uuid,uuid,jsonb,bigint,uuid) TO content_author_writer;

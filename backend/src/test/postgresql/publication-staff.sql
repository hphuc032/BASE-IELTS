-- Only for isolated PostgreSQL fixtures after applying V23 and its prior staff ACL fixtures.
BEGIN;
DO $roles$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'content_publication_writer_owner') THEN
        CREATE ROLE content_publication_writer_owner NOLOGIN NOINHERIT;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'content_publication_reader_owner') THEN
        CREATE ROLE content_publication_reader_owner NOLOGIN NOINHERIT;
    END IF;
END;
$roles$;

GRANT USAGE ON SCHEMA content_publisher TO content_publisher_writer, content_publication_writer_owner;
GRANT USAGE ON SCHEMA publication_staff TO content_staff_reader, content_publication_reader_owner;
GRANT USAGE ON SCHEMA content_publication, content_reading, reading_staff
    TO content_publication_writer_owner, content_publication_reader_owner;
GRANT USAGE ON SCHEMA content_catalog, identity, account_fence_routines, exercise_staff
    TO content_publication_writer_owner;
GRANT USAGE ON SCHEMA content_catalog TO content_publication_reader_owner;
GRANT USAGE ON SCHEMA account_fence_routines TO content_publisher_writer;
GRANT EXECUTE ON FUNCTION account_fence_routines."lockAndCheckActor"(uuid, bigint)
    TO content_publisher_writer, content_publication_writer_owner;

GRANT SELECT (user_id, role_id) ON identity.user_roles TO content_publication_writer_owner;
GRANT SELECT (id, code) ON identity.roles TO content_publication_writer_owner;
GRANT SELECT (grantee_id, capability, scope, revoked_at) ON content_catalog.content_capability_grants
    TO content_publication_reader_owner, content_publication_writer_owner;
GRANT USAGE ON TYPE content_catalog.capability TO content_publication_reader_owner;
GRANT USAGE ON TYPE content_catalog.capability, content_catalog.catalog_action, content_catalog.catalog_entity
    TO content_publication_writer_owner;
GRANT USAGE ON TYPE content_reading.version_state TO content_publication_reader_owner;
GRANT USAGE ON TYPE content_reading.version_state, content_reading.visibility, content_reading.exercise_mode,
    content_reading.question_type, content_reading.classification_answer TO content_publication_writer_owner;

GRANT SELECT (id, current_version_id) ON content_reading.passages TO content_publication_reader_owner;
GRANT SELECT (id, passage_id, current_version_id) ON content_reading.exercises TO content_publication_reader_owner;
GRANT SELECT (id, passage_id, state, title, frozen_at, revision) ON content_reading.passage_versions
    TO content_publication_reader_owner;
GRANT SELECT (id, exercise_id, state, title, frozen_at, revision) ON content_reading.exercise_versions
    TO content_publication_reader_owner;
GRANT SELECT (id, current_version_id, archived_at) ON content_reading.passages TO content_publication_writer_owner;
GRANT SELECT (id, passage_id, current_version_id, archived_at) ON content_reading.exercises
    TO content_publication_writer_owner;
GRANT SELECT (id, passage_id, state, title, summary, instructions, topic_id, visibility, frozen_at, revision)
    ON content_reading.passage_versions TO content_publication_writer_owner;
GRANT SELECT (id, exercise_id, passage_version_id, state, title, summary, visibility, available_modes,
    exam_duration_seconds, frozen_at, revision) ON content_reading.exercise_versions TO content_publication_writer_owner;
GRANT UPDATE (state, frozen_at) ON content_reading.passage_versions, content_reading.exercise_versions
    TO content_publication_writer_owner;
GRANT UPDATE (current_version_id, archived_at) ON content_reading.passages, content_reading.exercises
    TO content_publication_writer_owner;

GRANT SELECT (id, passage_version_id, position, heading, body) ON content_reading.paragraphs
    TO content_publication_writer_owner;
GRANT SELECT (paragraph_id, language, text) ON content_reading.translations TO content_publication_writer_owner;
GRANT SELECT (id, exercise_version_id, position, instructions) ON content_reading.question_groups
    TO content_publication_writer_owner;
GRANT SELECT (id, exercise_version_id, group_id, position, type, prompt, instructions, points, max_words)
    ON content_reading.questions TO content_publication_writer_owner;
GRANT SELECT (id, question_id, position, key, content) ON content_reading.options TO content_publication_writer_owner;
GRANT SELECT (question_id, correct_option_id, enum_value, accepted_answers, case_sensitive) ON content_reading.marking
    TO content_publication_writer_owner;
GRANT SELECT (question_id, explanation) ON content_reading.explanations TO content_publication_writer_owner;
GRANT SELECT (exercise_version_id, question_id, passage_version_id, paragraph_id, locator) ON content_reading.evidence
    TO content_publication_writer_owner;

GRANT SELECT (operation_id, actor_id, kind, passage_id, passage_version_id, exercise_id, exercise_version_id,
    encoder_version, intent_digest, member_count) ON content_publication.receipts
    TO content_publication_reader_owner, content_publication_writer_owner;
GRANT SELECT (operation_id, exercise_id, exercise_version_id) ON content_publication.receipt_members
    TO content_publication_reader_owner, content_publication_writer_owner;
GRANT INSERT (operation_id, actor_id, kind, passage_id, passage_version_id, exercise_id, exercise_version_id,
    encoder_version, intent_digest, member_count) ON content_publication.receipts TO content_publication_writer_owner;
GRANT INSERT (operation_id, passage_version_id, exercise_id, exercise_version_id) ON content_publication.receipt_members
    TO content_publication_writer_owner;
GRANT SELECT (publication_operation_id), INSERT (actor_id, operation, entity_kind, passage_id, passage_version_id,
    exercise_id, exercise_version_id, revision, request_id, publication_operation_id)
    ON content_catalog.content_audit_events TO content_publication_writer_owner;

REVOKE ALL ON ALL FUNCTIONS IN SCHEMA content_publication, content_publisher, publication_staff FROM PUBLIC;
GRANT EXECUTE ON FUNCTION content_publication.intent_v1(text, uuid, uuid, bigint, uuid, text, jsonb),
    content_publication.intent_digest(text, uuid, uuid, bigint, jsonb, text),
    content_publication.title_for_intent(text, uuid, uuid),
    content_publication.bundle_members(jsonb), content_publication.bundle_in_scope(uuid, jsonb),
    content_publication.receipt_result(text, uuid, uuid, uuid),
    content_publication.receipt_replay(text, uuid, uuid, uuid, smallint, bytea)
    TO content_publication_reader_owner, content_publication_writer_owner;
GRANT EXECUTE ON FUNCTION content_publisher.require_writer(uuid, bigint), content_publisher.validate_passage(uuid),
    content_publisher.validate_exercise(uuid, uuid),
    content_publisher.set_withdrawal(text, uuid, uuid, uuid, bigint, boolean)
    TO content_publication_writer_owner;
GRANT EXECUTE ON FUNCTION reading_staff.check_reader(uuid, bigint) TO content_publication_reader_owner;
GRANT EXECUTE ON FUNCTION reading_staff.valid_text(jsonb, integer, boolean, boolean), reading_staff.valid_paragraphs(jsonb),
    exercise_staff.compact_size(jsonb), exercise_staff.valid_text(jsonb, integer, boolean, boolean),
    exercise_staff.valid_text_marking(jsonb, integer), exercise_staff.valid_question(jsonb),
    exercise_staff.valid_graph(jsonb), exercise_staff.draft_graph(uuid, boolean)
    TO content_publication_writer_owner;

ALTER FUNCTION content_publisher.check_writer(uuid, bigint) OWNER TO content_publication_writer_owner;
ALTER FUNCTION content_publisher.publish(text, uuid, uuid, bigint, uuid, jsonb, uuid, bigint)
    OWNER TO content_publication_writer_owner;
ALTER FUNCTION content_publisher.withdraw(text, uuid, uuid, uuid, bigint) OWNER TO content_publication_writer_owner;
ALTER FUNCTION content_publisher.archive(text, uuid, uuid, uuid, bigint) OWNER TO content_publication_writer_owner;
ALTER FUNCTION publication_staff.check_reader(uuid, bigint) OWNER TO content_publication_reader_owner;
ALTER FUNCTION publication_staff.history(text, uuid, integer, integer, uuid, bigint)
    OWNER TO content_publication_reader_owner;
ALTER FUNCTION publication_staff.publication_outcome(text, uuid, uuid, uuid, bigint)
    OWNER TO content_publication_reader_owner;
ALTER FUNCTION publication_staff.replay(text, uuid, uuid, bigint, uuid, jsonb, uuid, bigint)
    OWNER TO content_publication_reader_owner;
GRANT EXECUTE ON FUNCTION content_publisher.check_writer(uuid, bigint),
    content_publisher.publish(text, uuid, uuid, bigint, uuid, jsonb, uuid, bigint),
    content_publisher.withdraw(text, uuid, uuid, uuid, bigint),
    content_publisher.archive(text, uuid, uuid, uuid, bigint) TO content_publisher_writer;
GRANT EXECUTE ON FUNCTION publication_staff.check_reader(uuid, bigint),
    publication_staff.history(text, uuid, integer, integer, uuid, bigint),
    publication_staff.publication_outcome(text, uuid, uuid, uuid, bigint),
    publication_staff.replay(text, uuid, uuid, bigint, uuid, jsonb, uuid, bigint) TO content_staff_reader;
COMMIT;

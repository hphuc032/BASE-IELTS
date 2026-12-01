-- Only for a disposable m25_public fixture, after Flyway.
BEGIN;
DO $fixture$
BEGIN
    IF current_database() !~ '^m25_public_(fresh|upgrade)_[a-f0-9]{32}$'
       OR session_user <> 'postgres' THEN
        RAISE EXCEPTION 'Dedicated M2.5 fixture required';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'content_public_projection_owner'
                   AND NOT (rolcanlogin OR rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls))
       OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'content_public_reader'
                      AND rolcanlogin AND NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls))
       OR EXISTS (SELECT 1 FROM pg_auth_members membership JOIN pg_roles role
                  ON role.oid = membership.member OR role.oid = membership.roleid
                  WHERE role.rolname IN ('content_public_projection_owner', 'content_public_reader')) THEN
        RAISE EXCEPTION 'Isolated owner and reader roles required';
    END IF;
    EXECUTE format('REVOKE TEMP ON DATABASE %I FROM PUBLIC', current_database());
END
$fixture$;

GRANT USAGE ON SCHEMA public_projection, content_catalog, content_reading TO content_public_projection_owner;
GRANT USAGE ON SCHEMA public_projection TO content_public_reader;
GRANT USAGE ON TYPE content_catalog.catalog_status, content_reading.version_state, content_reading.visibility,
    content_reading.exercise_mode TO content_public_projection_owner;

GRANT SELECT (id, slug, title, description, display_order, status) ON content_catalog.course TO content_public_projection_owner;
GRANT SELECT (id, course_id, code, name, description, display_order, status) ON content_catalog.course_level TO content_public_projection_owner;
GRANT SELECT (id, level_id, slug, title, description, display_order, status) ON content_catalog.reading_lesson TO content_public_projection_owner;
GRANT SELECT (id, slug, current_version_id, archived_at) ON content_reading.passages TO content_public_projection_owner;
GRANT SELECT (id, passage_id, title, summary, topic_id, frozen_at, state, visibility)
    ON content_reading.passage_versions TO content_public_projection_owner;
GRANT SELECT (passage_version_id, position, heading, body) ON content_reading.paragraphs TO content_public_projection_owner;
GRANT SELECT (id, slug, label) ON content_reading.topics TO content_public_projection_owner;
GRANT SELECT (passage_id, lesson_id, position) ON content_reading.placement TO content_public_projection_owner;
GRANT SELECT (id, slug, passage_id, current_version_id, archived_at) ON content_reading.exercises TO content_public_projection_owner;
GRANT SELECT (id, exercise_id, passage_id, passage_version_id, title, summary, available_modes,
    exam_duration_seconds, frozen_at, state, visibility) ON content_reading.exercise_versions TO content_public_projection_owner;
GRANT SELECT ON public_projection.active_level, public_projection.active_lesson,
    public_projection.eligible_passage, public_projection.eligible_exercise TO content_public_projection_owner;
GRANT EXECUTE ON FUNCTION public_projection.check_page(integer, integer, text),
    public_projection.page_data(integer, integer, bigint) TO content_public_projection_owner;

ALTER FUNCTION public_projection.catalog_courses(integer, integer, text) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.catalog_levels(uuid, integer, integer, text) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.catalog_lessons(uuid, integer, integer, text) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.lesson_reading(uuid, integer, integer) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.passage_list(integer, integer, text, uuid) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.passage_detail_by_id(uuid) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.passage_detail_by_slug(text) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.exercise_list(uuid, integer, integer, text) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.exercise_detail_by_id(uuid) OWNER TO content_public_projection_owner;
ALTER FUNCTION public_projection.exercise_detail_by_slug(text) OWNER TO content_public_projection_owner;

GRANT EXECUTE ON FUNCTION
    public_projection.catalog_courses(integer, integer, text),
    public_projection.catalog_levels(uuid, integer, integer, text),
    public_projection.catalog_lessons(uuid, integer, integer, text),
    public_projection.lesson_reading(uuid, integer, integer),
    public_projection.passage_list(integer, integer, text, uuid),
    public_projection.passage_detail_by_id(uuid),
    public_projection.passage_detail_by_slug(text),
    public_projection.exercise_list(uuid, integer, integer, text),
    public_projection.exercise_detail_by_id(uuid),
    public_projection.exercise_detail_by_slug(text)
TO content_public_reader;

COMMIT;

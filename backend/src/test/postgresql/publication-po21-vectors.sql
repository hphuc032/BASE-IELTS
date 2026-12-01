-- Only for disposable fixtures. The entire test transaction is rolled back.
\set ON_ERROR_STOP on
BEGIN;

INSERT INTO identity.users (id, canonical_email, display_name, status, password_hash, verified_at,
    verification_method, security_revision)
VALUES ('24000000-0000-4000-8000-000000000001', 'm24-po21-publisher@fixture.invalid', 'PO-21 Publisher',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3),
       ('24000000-0000-4000-8000-000000000002', 'm24-po21-grantor@fixture.invalid', 'PO-21 Grantor',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3);
INSERT INTO identity.user_roles(user_id, role_id)
SELECT '24000000-0000-4000-8000-000000000001', id FROM identity.roles WHERE code = 'ADMIN';
INSERT INTO content_catalog.content_capability_grants(grantee_id, grantor_id, capability)
VALUES ('24000000-0000-4000-8000-000000000001', '24000000-0000-4000-8000-000000000002', 'CONTENT_PUBLISH');

CREATE FUNCTION pg_temp.exercise_graph_bytes(target uuid) RETURNS bigint
LANGUAGE sql SET search_path = pg_catalog, pg_temp AS $bytes$
    SELECT exercise_staff.compact_size(jsonb_strip_nulls(jsonb_build_object(
        'title', title, 'summary', summary, 'visibility', visibility,
        'passageVersionId', passage_version_id, 'availableModes', available_modes,
        'examDurationSeconds', exam_duration_seconds, 'groups', exercise_staff.draft_graph(id, false))))
    FROM content_reading.exercise_versions WHERE id = target
$bytes$;

DO $seed$
DECLARE
    publisher uuid := '24000000-0000-4000-8000-000000000001';
    passage uuid := '24000000-0000-4000-8000-000000002100';
    edition uuid := '24000000-0000-4000-8000-000000002101';
    root uuid;
    exercise uuid;
    member integer;
    remaining bigint;
    target bigint;
    passage_bytes bigint;
    bundle jsonb := '[]'::jsonb;
BEGIN
    INSERT INTO content_reading.passages(id, slug, author_id)
    VALUES (passage, 'm24-po21-passage', publisher);
    INSERT INTO content_reading.passage_versions(id, passage_id, version_no, title, visibility)
    VALUES (edition, passage, 1, 'PO-21 Passage', 'PRIVATE');
    INSERT INTO content_reading.paragraphs(passage_version_id, position, body)
    VALUES (edition, 1, 'PO-21 paragraph');
    passage_bytes := content_publisher.validate_passage(edition);

    FOR member IN 1..4 LOOP
        root := ('24000000-0000-4000-8000-00000000211' || member)::uuid;
        exercise := ('24000000-0000-4000-8000-00000000212' || member)::uuid;
        INSERT INTO content_reading.exercises(id, slug, passage_id, author_id)
        VALUES (root, 'm24-po21-exercise-' || member, passage, publisher);
        INSERT INTO content_reading.exercise_versions
            (id, exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes)
        VALUES (exercise, root, passage, edition, 1, 'PO-21 Exercise ' || member, 'PRIVATE', '{LEARNING}');
        INSERT INTO content_reading.question_groups(exercise_version_id, position)
        SELECT exercise, n FROM generate_series(1, 20) n;
        INSERT INTO content_reading.questions(exercise_version_id, group_id, position, type, prompt, points)
        SELECT exercise, g.id, n, 'TRUE_FALSE_NOT_GIVEN', 'PO-21 prompt ' || n, 1
        FROM content_reading.question_groups AS g CROSS JOIN generate_series(1, 5) n
        WHERE g.exercise_version_id = exercise;
        INSERT INTO content_reading.marking(question_id, type, enum_value)
        SELECT id, type, 'TRUE' FROM content_reading.questions WHERE exercise_version_id = exercise;
        INSERT INTO content_reading.explanations(question_id, explanation)
        SELECT id, 'PO-21 explanation' FROM content_reading.questions WHERE exercise_version_id = exercise;

        target := 524288 - CASE WHEN member = 4 THEN passage_bytes ELSE 0 END;
        remaining := target - pg_temp.exercise_graph_bytes(exercise);
        WITH slots AS (
            SELECT id, row_number() OVER (ORDER BY id) AS rn
            FROM content_reading.questions WHERE exercise_version_id = exercise
        )
        UPDATE content_reading.explanations AS x
        SET explanation = x.explanation || repeat('e',
            greatest(0, least(4000 - length(x.explanation),
                remaining - (rn - 1) * (4000 - length(x.explanation))))::integer)
        FROM slots WHERE x.question_id = slots.id;
        remaining := target - pg_temp.exercise_graph_bytes(exercise);
        WITH slots AS (
            SELECT id, row_number() OVER (ORDER BY id) AS rn
            FROM content_reading.questions WHERE exercise_version_id = exercise
        )
        UPDATE content_reading.questions AS q
        SET prompt = q.prompt || repeat('p', greatest(0, least(1900, remaining - (rn - 1) * 1900))::integer)
        FROM slots WHERE q.id = slots.id;
        IF pg_temp.exercise_graph_bytes(exercise) <> target THEN
            RAISE EXCEPTION 'Could not construct exact Exercise boundary';
        END IF;
        bundle := bundle || jsonb_build_array(jsonb_build_object(
            'stableId', root, 'editionId', exercise, 'expectedRevision', 1));
    END LOOP;
    PERFORM set_config('m24_fixture.po21_bundle', bundle::text, true);
END;
$seed$;

CREATE FUNCTION content_publication.test_po21_forbidden_mutation() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    IF current_setting('m24_fixture.po21_expect_rejection', true) = 'on' THEN
        RAISE EXCEPTION 'Invalid PO-21 payload reached a protected mutation';
    END IF;
    RETURN NEW;
END;
$guard$;
CREATE TRIGGER po21_reject_freeze BEFORE UPDATE OF state ON content_reading.passage_versions
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();
CREATE TRIGGER po21_reject_freeze BEFORE UPDATE OF state ON content_reading.exercise_versions
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();
CREATE TRIGGER po21_reject_pointer BEFORE UPDATE OF current_version_id ON content_reading.passages
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();
CREATE TRIGGER po21_reject_pointer BEFORE UPDATE OF current_version_id ON content_reading.exercises
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();
CREATE TRIGGER po21_reject_receipt BEFORE INSERT ON content_publication.receipts
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();
CREATE TRIGGER po21_reject_audit BEFORE INSERT ON content_catalog.content_audit_events
    FOR EACH ROW EXECUTE FUNCTION content_publication.test_po21_forbidden_mutation();

SET SESSION AUTHORIZATION content_publisher_writer;
DO $count$
DECLARE request jsonb := current_setting('m24_fixture.po21_bundle')::jsonb;
BEGIN
    PERFORM set_config('m24_fixture.po21_expect_rejection', 'on', true);
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
            '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
            request || jsonb_build_array(jsonb_build_object('stableId', gen_random_uuid(),
                'editionId', gen_random_uuid(), 'expectedRevision', 1)),
            '24000000-0000-4000-8000-000000000001', 3);
        RAISE EXCEPTION 'Five Exercises were not rejected';
    EXCEPTION WHEN SQLSTATE 'RD001' THEN NULL;
    END;
END;
$count$;
RESET SESSION AUTHORIZATION;

-- Publication freezes a newly validated Passage. Retained historical editions are untouched.
SAVEPOINT above_paragraphs;
INSERT INTO content_reading.paragraphs(passage_version_id, position, body)
SELECT '24000000-0000-4000-8000-000000002101', n, 'Paragraph ' || n FROM generate_series(2, 33) n;
SET SESSION AUTHORIZATION content_publisher_writer;
DO $above$
BEGIN
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
            '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
            '[]'::jsonb, '24000000-0000-4000-8000-000000000001', 3);
        RAISE EXCEPTION 'New Passage freeze accepted 33 paragraphs';
    EXCEPTION WHEN SQLSTATE 'RD021' THEN NULL;
    END;
END;
$above$;
RESET SESSION AUTHORIZATION;
ROLLBACK TO SAVEPOINT above_paragraphs;

SAVEPOINT above_translations;
INSERT INTO content_reading.translations(paragraph_id, language, text)
SELECT p.id, locale, 'Translation ' || locale FROM content_reading.paragraphs AS p
CROSS JOIN (VALUES ('en'), ('vi'), ('es')) AS languages(locale)
WHERE p.passage_version_id = '24000000-0000-4000-8000-000000002101';
SET SESSION AUTHORIZATION content_publisher_writer;
DO $above$
BEGIN
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
            '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
            '[]'::jsonb, '24000000-0000-4000-8000-000000000001', 3);
        RAISE EXCEPTION 'New Passage freeze accepted three translations on a paragraph';
    EXCEPTION WHEN SQLSTATE 'RD021' THEN NULL;
    END;
END;
$above$;
RESET SESSION AUTHORIZATION;
ROLLBACK TO SAVEPOINT above_translations;

-- Keep the over-limit draft changes in independent savepoints.
SAVEPOINT above_exercise;
UPDATE content_reading.questions SET prompt = prompt || 'x' WHERE id = (
    SELECT id FROM content_reading.questions WHERE exercise_version_id = '24000000-0000-4000-8000-000000002121'
    ORDER BY length(prompt), id LIMIT 1
);
DO $verify$
BEGIN
    IF pg_temp.exercise_graph_bytes('24000000-0000-4000-8000-000000002121') <> 524289 THEN
        RAISE EXCEPTION 'Exercise payload did not exceed its limit by one byte';
    END IF;
END;
$verify$;
SET SESSION AUTHORIZATION content_publisher_writer;
DO $above$
BEGIN
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
            '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
            current_setting('m24_fixture.po21_bundle')::jsonb, '24000000-0000-4000-8000-000000000001', 3);
        RAISE EXCEPTION 'Oversized Exercise was not rejected';
    EXCEPTION WHEN SQLSTATE 'RD021' THEN NULL;
    END;
END;
$above$;
RESET SESSION AUTHORIZATION;
ROLLBACK TO SAVEPOINT above_exercise;

SAVEPOINT above_bundle;
UPDATE content_reading.questions SET prompt = prompt || 'x' WHERE id = (
    SELECT id FROM content_reading.questions WHERE exercise_version_id = '24000000-0000-4000-8000-000000002124'
    ORDER BY length(prompt), id LIMIT 1
);
DO $verify$
DECLARE
    passage_bytes bigint := content_publisher.validate_passage('24000000-0000-4000-8000-000000002101');
    member_bytes bigint := pg_temp.exercise_graph_bytes('24000000-0000-4000-8000-000000002124');
BEGIN
    IF 3 * 524288 + passage_bytes + member_bytes <> 2097153 OR member_bytes > 524288 THEN
        RAISE EXCEPTION 'Aggregate did not exceed 2 MiB by one byte with valid individual Exercises';
    END IF;
END;
$verify$;
SET SESSION AUTHORIZATION content_publisher_writer;
DO $above$
BEGIN
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
            '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
            current_setting('m24_fixture.po21_bundle')::jsonb, '24000000-0000-4000-8000-000000000001', 3);
        RAISE EXCEPTION 'Oversized four-member bundle was not rejected';
    EXCEPTION WHEN SQLSTATE 'RD021' THEN NULL;
    END;
END;
$above$;
RESET SESSION AUTHORIZATION;
ROLLBACK TO SAVEPOINT above_bundle;

DO $verify$
BEGIN
    IF EXISTS (SELECT 1 FROM content_publication.receipts
            WHERE operation_id = '24000000-0000-4000-8000-000000002139')
       OR EXISTS (SELECT 1 FROM content_catalog.content_audit_events
            WHERE passage_id = '24000000-0000-4000-8000-000000002100')
       OR EXISTS (SELECT 1 FROM content_reading.passages
            WHERE id = '24000000-0000-4000-8000-000000002100' AND current_version_id IS NOT NULL)
       OR EXISTS (SELECT 1 FROM content_reading.exercises
            WHERE passage_id = '24000000-0000-4000-8000-000000002100' AND current_version_id IS NOT NULL)
       OR EXISTS (SELECT 1 FROM content_reading.exercise_versions
            WHERE passage_id = '24000000-0000-4000-8000-000000002100' AND state <> 'DRAFT') THEN
        RAISE EXCEPTION 'An invalid payload persisted partial publication';
    END IF;
END;
$verify$;
SET SESSION AUTHORIZATION content_publisher_writer;
DO $valid$
DECLARE result jsonb;
BEGIN
    PERFORM set_config('m24_fixture.po21_expect_rejection', 'off', true);
    result := content_publisher.publish('PASSAGE', '24000000-0000-4000-8000-000000002100',
        '24000000-0000-4000-8000-000000002101', 1, '24000000-0000-4000-8000-000000002139',
        current_setting('m24_fixture.po21_bundle')::jsonb, '24000000-0000-4000-8000-000000000001', 3);
    IF jsonb_array_length(result->'bundle') <> 4 THEN
        RAISE EXCEPTION 'Exact four-member 2 MiB bundle did not publish';
    END IF;
END;
$valid$;
RESET SESSION AUTHORIZATION;
DO $verify$
BEGIN
    IF (SELECT count(*) FROM content_publication.receipt_members
            WHERE operation_id = '24000000-0000-4000-8000-000000002139') <> 4
       OR (SELECT count(*) FROM content_catalog.content_audit_events
            WHERE publication_operation_id = '24000000-0000-4000-8000-000000002139') <> 1
       OR (SELECT count(*) FROM content_reading.exercise_versions
            WHERE passage_id = '24000000-0000-4000-8000-000000002100' AND state = 'FROZEN') <> 4 THEN
        RAISE EXCEPTION 'Exact aggregate did not produce one receipt, four members, and one audit';
    END IF;
    RAISE NOTICE 'PO-21 verified 4/5 members, 524288/524289 Exercise bytes, 2097152/2097153 aggregate bytes and Passage over-cardinality rejection';
END;
$verify$;
ROLLBACK;

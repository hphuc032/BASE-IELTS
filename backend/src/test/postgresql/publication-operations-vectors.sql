-- Only for a disposable fixture after applying publication-operations-fixture.sql.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO identity.users (id, canonical_email, display_name, status, password_hash, verified_at,
    verification_method, security_revision)
VALUES ('24000000-0000-4000-8000-000000000001', 'm24-publisher@fixture.invalid', 'Fixture Publisher',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3),
       ('24000000-0000-4000-8000-000000000002', 'm24-viewer@fixture.invalid', 'Fixture Viewer',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3),
       ('24000000-0000-4000-8000-000000000003', 'm24-other-publisher@fixture.invalid', 'Fixture Other Publisher',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3);
INSERT INTO identity.user_roles (user_id, role_id)
SELECT u.id, r.id FROM identity.users AS u CROSS JOIN identity.roles AS r
WHERE u.canonical_email IN ('m24-publisher@fixture.invalid','m24-viewer@fixture.invalid','m24-other-publisher@fixture.invalid')
  AND r.code = 'ADMIN';
INSERT INTO content_catalog.content_capability_grants(grantee_id, grantor_id, capability)
VALUES ('24000000-0000-4000-8000-000000000001','24000000-0000-4000-8000-000000000002','CONTENT_PUBLISH'),
       ('24000000-0000-4000-8000-000000000002','24000000-0000-4000-8000-000000000001','CONTENT_EDIT'),
       ('24000000-0000-4000-8000-000000000003','24000000-0000-4000-8000-000000000001','CONTENT_PUBLISH');
INSERT INTO content_reading.passages(id, slug, author_id)
VALUES ('24000000-0000-4000-8000-000000000010','m24-publication-main','24000000-0000-4000-8000-000000000001'),
       ('24000000-0000-4000-8000-000000000012','m24-publication-other','24000000-0000-4000-8000-000000000001');
INSERT INTO content_reading.passage_versions(id, passage_id, version_no, title, visibility)
VALUES ('24000000-0000-4000-8000-000000000011','24000000-0000-4000-8000-000000000010',1,'Original Passage','PUBLIC'),
       ('24000000-0000-4000-8000-000000000013','24000000-0000-4000-8000-000000000012',1,'Other Passage','PRIVATE');
INSERT INTO content_reading.paragraphs(id, passage_version_id, position, body)
VALUES ('24000000-0000-4000-8000-000000000014','24000000-0000-4000-8000-000000000011',1,'First paragraph.'),
       ('24000000-0000-4000-8000-000000000015','24000000-0000-4000-8000-000000000013',1,'Other paragraph.');
INSERT INTO content_reading.exercises(id, slug, passage_id, author_id)
VALUES ('24000000-0000-4000-8000-000000000020','m24-publication-exercise-a',
        '24000000-0000-4000-8000-000000000010','24000000-0000-4000-8000-000000000001'),
       ('24000000-0000-4000-8000-000000000022','m24-publication-exercise-b',
        '24000000-0000-4000-8000-000000000010','24000000-0000-4000-8000-000000000001');
INSERT INTO content_reading.exercise_versions
    (id, exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes, exam_duration_seconds)
VALUES ('24000000-0000-4000-8000-000000000021','24000000-0000-4000-8000-000000000020',
        '24000000-0000-4000-8000-000000000010','24000000-0000-4000-8000-000000000011',1,'Exercise A',
        'PUBLIC','{LEARNING,EXAM}',900),
       ('24000000-0000-4000-8000-000000000023','24000000-0000-4000-8000-000000000022',
        '24000000-0000-4000-8000-000000000010','24000000-0000-4000-8000-000000000011',1,'Exercise B',
        'PRIVATE','{LEARNING,EXAM}',900);
INSERT INTO content_reading.question_groups(id, exercise_version_id, position)
VALUES ('24000000-0000-4000-8000-000000000030','24000000-0000-4000-8000-000000000021',1),
       ('24000000-0000-4000-8000-000000000032','24000000-0000-4000-8000-000000000023',1);
INSERT INTO content_reading.questions(id, exercise_version_id, group_id, position, type, prompt, points)
VALUES ('24000000-0000-4000-8000-000000000031','24000000-0000-4000-8000-000000000021',
        '24000000-0000-4000-8000-000000000030',1,'TRUE_FALSE_NOT_GIVEN','Is it true?',1.25),
       ('24000000-0000-4000-8000-000000000033','24000000-0000-4000-8000-000000000023',
        '24000000-0000-4000-8000-000000000032',1,'TRUE_FALSE_NOT_GIVEN','Is it false?',1.5);
INSERT INTO content_reading.marking(question_id, type, enum_value)
VALUES ('24000000-0000-4000-8000-000000000031','TRUE_FALSE_NOT_GIVEN','TRUE'),
       ('24000000-0000-4000-8000-000000000033','TRUE_FALSE_NOT_GIVEN','FALSE');
INSERT INTO content_reading.explanations(question_id, explanation)
VALUES ('24000000-0000-4000-8000-000000000031','Private explanation A'),
       ('24000000-0000-4000-8000-000000000033','Private explanation B');
INSERT INTO content_reading.evidence(exercise_version_id, question_id, passage_version_id, paragraph_id)
VALUES ('24000000-0000-4000-8000-000000000021','24000000-0000-4000-8000-000000000031',
        '24000000-0000-4000-8000-000000000011','24000000-0000-4000-8000-000000000014');

CREATE FUNCTION publication_fixture.inject_audit_failure() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF NEW.publication_operation_id = '24000000-0000-4000-8000-000000000041' THEN
        RAISE EXCEPTION 'Fixture audit insertion failure' USING ERRCODE = 'P7777';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER fixture_audit_failure BEFORE INSERT ON content_catalog.content_audit_events
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.inject_audit_failure();


CREATE FUNCTION publication_fixture.inject_publication_stage_failure() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    stage text := current_setting('m24_fixture.fail_publication_stage', true);
    frozen_exercises bigint;
    switched_exercises bigint;
BEGIN
    IF stage = 'AFTER_VALIDATION' AND TG_TABLE_NAME = 'passage_versions' AND TG_WHEN = 'BEFORE' THEN
        IF OLD.state <> 'DRAFT' OR NEW.state <> 'FROZEN' THEN
            RAISE EXCEPTION 'Unexpected pre-freeze state';
        END IF;
        RAISE EXCEPTION 'Fixture publication phase failure' USING ERRCODE = 'P7778';
    ELSIF stage = 'AFTER_FIRST_FREEZE' AND TG_TABLE_NAME = 'passage_versions' AND TG_WHEN = 'AFTER' THEN
        IF NEW.state <> 'FROZEN' OR EXISTS (
            SELECT 1 FROM content_reading.exercise_versions
            WHERE passage_version_id = NEW.id AND state = 'FROZEN'
        ) OR EXISTS (
            SELECT 1 FROM content_reading.passages WHERE id = NEW.passage_id AND current_version_id IS NOT NULL
        ) THEN
            RAISE EXCEPTION 'Passage froze after an Exercise or pointer changed';
        END IF;
        RAISE EXCEPTION 'Fixture publication phase failure' USING ERRCODE = 'P7778';
    ELSIF stage = 'BEFORE_POINTER_SWITCH' AND TG_TABLE_NAME = 'passages' AND TG_WHEN = 'BEFORE' THEN
        SELECT count(e.id) INTO frozen_exercises FROM content_reading.exercise_versions AS e
        WHERE e.passage_version_id = NEW.current_version_id AND e.state = 'FROZEN';
        IF frozen_exercises <> 2 OR OLD.current_version_id IS NOT NULL OR EXISTS (
            SELECT 1 FROM content_reading.exercises WHERE passage_id = NEW.id AND current_version_id IS NOT NULL
        ) THEN
            RAISE EXCEPTION 'A pointer changed before all Exercise editions froze';
        END IF;
        RAISE EXCEPTION 'Fixture publication phase failure' USING ERRCODE = 'P7778';
    ELSIF stage = 'AFTER_POINTER_SWITCH' AND TG_TABLE_NAME = 'exercises' AND TG_WHEN = 'AFTER'
        AND NEW.id = '24000000-0000-4000-8000-000000000022' THEN
        SELECT count(e.id) INTO switched_exercises FROM content_reading.exercises AS e
        WHERE e.passage_id = NEW.passage_id AND e.current_version_id IS NOT NULL;
        IF switched_exercises <> 2 OR NOT EXISTS (
            SELECT 1 FROM content_reading.passages WHERE id = NEW.passage_id AND current_version_id IS NOT NULL
        ) OR EXISTS (
            SELECT 1 FROM publication_fixture.receipts
            WHERE operation_id = '24000000-0000-4000-8000-000000000041'
        ) THEN
            RAISE EXCEPTION 'Receipt or pointer updates preceded their transaction stage';
        END IF;
        RAISE EXCEPTION 'Fixture publication phase failure' USING ERRCODE = 'P7778';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER fixture_after_validation BEFORE UPDATE OF state ON content_reading.passage_versions
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.inject_publication_stage_failure();
CREATE TRIGGER fixture_after_first_freeze AFTER UPDATE OF state ON content_reading.passage_versions
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.inject_publication_stage_failure();
CREATE TRIGGER fixture_before_pointer BEFORE UPDATE OF current_version_id ON content_reading.passages
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.inject_publication_stage_failure();
CREATE TRIGGER fixture_after_pointers AFTER UPDATE OF current_version_id ON content_reading.exercises
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.inject_publication_stage_failure();

DO $acl$
BEGIN
    IF has_schema_privilege('content_publisher_writer', 'publication_fixture', 'USAGE')
       OR has_any_column_privilege('content_publisher_writer', 'content_reading.passage_versions', 'UPDATE')
       OR has_any_column_privilege('content_publisher_writer', 'publication_fixture.receipts', 'INSERT')
       OR has_any_column_privilege('content_publisher_writer', 'content_catalog.content_audit_events', 'INSERT')
       OR pg_has_role('content_publisher_writer', 'content_publication_writer_owner', 'MEMBER') THEN
        RAISE EXCEPTION 'Publisher login received direct persistence privileges';
    END IF;
    IF has_any_column_privilege('content_staff_reader', 'publication_fixture.receipts', 'SELECT')
       OR has_column_privilege('content_staff_reader', 'content_reading.marking', 'enum_value', 'SELECT')
       OR has_column_privilege('content_staff_reader', 'content_reading.explanations', 'explanation', 'SELECT')
       OR has_function_privilege('content_staff_reader', 'content_publisher.check_writer(uuid,bigint)', 'EXECUTE') THEN
        RAISE EXCEPTION 'Staff reader gained direct publication or secret privileges';
    END IF;
END;
$acl$;

SET SESSION AUTHORIZATION content_publisher_writer;
DO $publisher$
DECLARE
    actor constant uuid := '24000000-0000-4000-8000-000000000001';
    editor constant uuid := '24000000-0000-4000-8000-000000000002';
    other_actor constant uuid := '24000000-0000-4000-8000-000000000003';
    root constant uuid := '24000000-0000-4000-8000-000000000010';
    edition constant uuid := '24000000-0000-4000-8000-000000000011';
    exercise constant uuid := '24000000-0000-4000-8000-000000000020';
    exercise_edition constant uuid := '24000000-0000-4000-8000-000000000021';
    operation constant uuid := '24000000-0000-4000-8000-000000000040';
    failure constant uuid := '24000000-0000-4000-8000-000000000041';
    bundle constant jsonb := '[
        {"stableId":"24000000-0000-4000-8000-000000000022","editionId":"24000000-0000-4000-8000-000000000023","expectedRevision":1},
        {"stableId":"24000000-0000-4000-8000-000000000020","editionId":"24000000-0000-4000-8000-000000000021","expectedRevision":1}]';
    original_result jsonb;
    failure_stage text;
BEGIN
    BEGIN
        PERFORM content_publisher.check_writer(actor, 2);
        RAISE EXCEPTION 'Stale account revision accepted';
    EXCEPTION WHEN SQLSTATE 'RD008' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.check_writer(editor, 3);
        RAISE EXCEPTION 'Editor without publish capability accepted';
    EXCEPTION WHEN SQLSTATE 'RD002' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('EXERCISE', exercise, exercise_edition, 1, operation, '[]', actor, 3);
        RAISE EXCEPTION 'Standalone Exercise accepted an unfrozen Passage pin';
    EXCEPTION WHEN SQLSTATE 'RD020' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, '24000000-0000-4000-8000-000000000013',
            NULL, operation, bundle, actor, 3);
        RAISE EXCEPTION 'Missing revision preceded wrong edition concealment';
    EXCEPTION WHEN SQLSTATE 'RD003' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, NULL, operation, bundle, actor, 3);
        RAISE EXCEPTION 'Scoped publication accepted missing revision';
    EXCEPTION WHEN SQLSTATE 'RD005' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 2, operation, bundle, actor, 3);
        RAISE EXCEPTION 'Stale Passage revision accepted';
    EXCEPTION WHEN SQLSTATE 'RD006' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 1, operation,
            jsonb_set(bundle, '{0,expectedRevision}', '2'), actor, 3);
        RAISE EXCEPTION 'Stale bundle member revision accepted';
    EXCEPTION WHEN SQLSTATE 'RD006' THEN NULL;
    END;
    FOREACH failure_stage IN ARRAY ARRAY['AFTER_VALIDATION', 'AFTER_FIRST_FREEZE',
        'BEFORE_POINTER_SWITCH', 'AFTER_POINTER_SWITCH']
    LOOP
        PERFORM set_config('m24_fixture.fail_publication_stage', failure_stage, true);
        BEGIN
            PERFORM content_publisher.publish('PASSAGE', root, edition, 1, failure, bundle, actor, 3);
            RAISE EXCEPTION 'Publication did not run fixture failure stage %', failure_stage;
        EXCEPTION WHEN SQLSTATE 'P7778' THEN NULL;
        END;
    END LOOP;
    PERFORM set_config('m24_fixture.fail_publication_stage', '', true);
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 1, failure, bundle, actor, 3);
        RAISE EXCEPTION 'Injected audit failure did not abort publication';
    EXCEPTION WHEN SQLSTATE 'P7777' THEN NULL;
    END;

    original_result := content_publisher.publish('PASSAGE', root, edition, 1, operation, bundle, actor, 3);
    IF original_result->>'editionId' IS DISTINCT FROM edition::text
       OR original_result#>>'{bundle,0,stableId}' IS DISTINCT FROM exercise::text
       OR original_result#>>'{bundle,0,frozenAt}' IS DISTINCT FROM original_result->>'frozenAt'
       OR original_result#>>'{bundle,1,editionId}' IS DISTINCT FROM '24000000-0000-4000-8000-000000000023' THEN
        RAISE EXCEPTION 'Bundle result was incomplete, unordered or inconsistently frozen';
    END IF;
    IF content_publisher.publish('PASSAGE', root, edition, 1, operation,
        jsonb_build_array(bundle->1, bundle->0), actor, 3) IS DISTINCT FROM original_result THEN
        RAISE EXCEPTION 'Equivalent replay changed original receipt';
    END IF;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 1, operation, '[]', actor, 3);
        RAISE EXCEPTION 'Changed bundle reused operation';
    EXCEPTION WHEN SQLSTATE 'RD012' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 1, operation, bundle, other_actor, 3);
        RAISE EXCEPTION 'Different actor reused operation';
    EXCEPTION WHEN SQLSTATE 'RD015' THEN NULL;
    END;
    BEGIN
        PERFORM content_publisher.withdraw('PASSAGE', root, NULL, actor, 3);
        RAISE EXCEPTION 'Stale expected pointer accepted';
    EXCEPTION WHEN SQLSTATE 'RD013' THEN NULL;
    END;
    PERFORM content_publisher.withdraw('PASSAGE', root, edition, actor, 3);
    PERFORM content_publisher.withdraw('PASSAGE', root, NULL, actor, 3);
    PERFORM content_publisher.withdraw('EXERCISE', exercise, exercise_edition, actor, 3);
    PERFORM content_publisher.archive('PASSAGE', root, NULL, actor, 3);
    PERFORM content_publisher.archive('PASSAGE', root, NULL, actor, 3);
    IF content_publisher.publish('PASSAGE', root, edition, 1, operation, bundle, actor, 3)
        IS DISTINCT FROM original_result THEN
        RAISE EXCEPTION 'Withdrawal/archive changed durable original receipt';
    END IF;
    BEGIN
        PERFORM content_publisher.publish('PASSAGE', root, edition, 1, gen_random_uuid(), bundle, actor, 3);
        RAISE EXCEPTION 'Archived Passage was published';
    EXCEPTION WHEN SQLSTATE 'RD014' THEN NULL;
    END;
END;
$publisher$;
RESET SESSION AUTHORIZATION;

SET SESSION AUTHORIZATION content_staff_reader;
DO $reader$
DECLARE
    actor constant uuid := '24000000-0000-4000-8000-000000000001';
    editor constant uuid := '24000000-0000-4000-8000-000000000002';
    other_actor constant uuid := '24000000-0000-4000-8000-000000000003';
    root constant uuid := '24000000-0000-4000-8000-000000000010';
    edition constant uuid := '24000000-0000-4000-8000-000000000011';
    other_root constant uuid := '24000000-0000-4000-8000-000000000012';
    operation constant uuid := '24000000-0000-4000-8000-000000000040';
    bundle constant jsonb := '[
        {"stableId":"24000000-0000-4000-8000-000000000020","editionId":"24000000-0000-4000-8000-000000000021","expectedRevision":1},
        {"stableId":"24000000-0000-4000-8000-000000000022","editionId":"24000000-0000-4000-8000-000000000023","expectedRevision":1}]';
    history jsonb;
    outcome jsonb;
BEGIN
    history := publication_staff.history('PASSAGE', root, 0, 1, editor, 3);
    IF history#>>'{data,0,editionId}' IS DISTINCT FROM edition::text
       OR history#>'{data,0,isCurrent}' IS DISTINCT FROM 'false'::jsonb
       OR history#>'{page,totalElements}' IS DISTINCT FROM '1'::jsonb
       OR (history#>'{data,0}') - ARRAY['editionId','frozenAt','isCurrent'] <> '{}'::jsonb THEN
        RAISE EXCEPTION 'Archived history leaked private fields or lost retained edition';
    END IF;
    history := publication_staff.history('PASSAGE', root, 1, 1, editor, 3);
    IF history->'data' IS DISTINCT FROM '[]'::jsonb OR history#>'{page,totalElements}' IS DISTINCT FROM '1'::jsonb THEN
        RAISE EXCEPTION 'Empty history page changed total count';
    END IF;
    outcome := publication_staff.publication_outcome('PASSAGE', root, operation, actor, 3);
    IF outcome->>'outcome' IS DISTINCT FROM 'COMMITTED'
       OR publication_staff.replay('PASSAGE', root, edition, 1, operation, bundle, actor, 3)
          IS DISTINCT FROM outcome->'result' THEN
        RAISE EXCEPTION 'Fresh read path lost committed outcome';
    END IF;
    BEGIN
        PERFORM publication_staff.publication_outcome('PASSAGE', other_root, operation, actor, 3);
        RAISE EXCEPTION 'Operation outcome escaped stable-root scope';
    EXCEPTION WHEN SQLSTATE 'RD003' THEN NULL;
    END;
    BEGIN
        PERFORM publication_staff.publication_outcome('PASSAGE', root, operation, other_actor, 3);
        RAISE EXCEPTION 'Operation outcome escaped actor scope';
    EXCEPTION WHEN SQLSTATE 'RD003' THEN NULL;
    END;
    BEGIN
        PERFORM publication_staff.replay('PASSAGE', root, '24000000-0000-4000-8000-000000000013',
            1, operation, bundle, actor, 3);
        RAISE EXCEPTION 'Fresh replay disclosed comparison before wrong edition concealment';
    EXCEPTION WHEN SQLSTATE 'RD003' THEN NULL;
    END;
    BEGIN
        PERFORM publication_staff.replay('PASSAGE', root, edition, 1, operation, bundle, editor, 3);
        RAISE EXCEPTION 'Viewer obtained write replay authority';
    EXCEPTION WHEN SQLSTATE 'RD002' THEN NULL;
    END;
END;
$reader$;
RESET SESSION AUTHORIZATION;

DO $stored$
BEGIN
    IF (SELECT count(*) FROM publication_fixture.receipts
           WHERE operation_id = '24000000-0000-4000-8000-000000000040') <> 1
       OR (SELECT count(*) FROM publication_fixture.receipt_members
           WHERE operation_id = '24000000-0000-4000-8000-000000000040') <> 2
       OR (SELECT count(*) FROM content_catalog.content_audit_events
           WHERE publication_operation_id = '24000000-0000-4000-8000-000000000040' AND operation::text = 'PUBLISH') <> 1
       OR EXISTS (SELECT 1 FROM publication_fixture.receipts
           WHERE operation_id = '24000000-0000-4000-8000-000000000041')
       OR EXISTS (SELECT 1 FROM content_catalog.content_audit_events
           WHERE request_id = '24000000-0000-4000-8000-000000000041')
       OR (SELECT count(*) FROM content_catalog.content_audit_events
           WHERE passage_id = '24000000-0000-4000-8000-000000000010' AND operation::text = 'ARCHIVE') <> 1
       OR (SELECT count(*) FROM content_catalog.content_audit_events
           WHERE passage_id = '24000000-0000-4000-8000-000000000010' AND operation::text = 'WITHDRAW') <> 1
       OR (SELECT current_version_id FROM content_reading.exercises
           WHERE id = '24000000-0000-4000-8000-000000000022') IS DISTINCT FROM '24000000-0000-4000-8000-000000000023'
       OR (SELECT archived_at FROM content_reading.passages
           WHERE id = '24000000-0000-4000-8000-000000000010') IS NULL THEN
        RAISE EXCEPTION 'Atomic publication, pointer retention or typed audit invariant failed';
    END IF;
    BEGIN
        UPDATE content_reading.paragraphs SET body = 'Changed'
        WHERE id = '24000000-0000-4000-8000-000000000014';
        RAISE EXCEPTION 'Frozen Passage graph was mutable after withdrawal and archive';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
END;
$stored$;
ROLLBACK;
\echo Publication operations lifecycle, scope, replay and rollback vectors passed.

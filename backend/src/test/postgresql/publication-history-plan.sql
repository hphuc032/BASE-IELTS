-- Only for an isolated disposable V23 fixture with publication-staff.sql active.
\set ON_ERROR_STOP on
\timing on
BEGIN;
INSERT INTO identity.users(id, canonical_email, display_name, status, password_hash, verified_at,
    verification_method, security_revision)
VALUES ('24000000-0000-4000-8000-000000003001', 'm24-history-reader@fixture.invalid', 'History Reader',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3),
       ('24000000-0000-4000-8000-000000003002', 'm24-history-grantor@fixture.invalid', 'History Grantor',
        'ACTIVE', 'synthetic-fence-only', clock_timestamp(), 'MAILBOX_TOKEN', 3);
INSERT INTO identity.user_roles(user_id, role_id)
SELECT '24000000-0000-4000-8000-000000003001', id FROM identity.roles WHERE code = 'ADMIN';
INSERT INTO content_catalog.content_capability_grants(grantee_id, grantor_id, capability)
VALUES ('24000000-0000-4000-8000-000000003001', '24000000-0000-4000-8000-000000003002', 'CONTENT_PUBLISH');
INSERT INTO content_reading.passages(id, slug, author_id)
VALUES ('24000000-0000-4000-8000-000000003010', 'm24-history-passage', '24000000-0000-4000-8000-000000003001');
INSERT INTO content_reading.exercises(id, slug, passage_id, author_id)
VALUES ('24000000-0000-4000-8000-000000003011', 'm24-history-exercise',
        '24000000-0000-4000-8000-000000003010', '24000000-0000-4000-8000-000000003001');
DO $seed$
DECLARE
    passage uuid := '24000000-0000-4000-8000-000000003010';
    exercise uuid := '24000000-0000-4000-8000-000000003011';
    sequence_start timestamptz := '2026-01-01 00:00:00+00';
    passage_edition uuid;
    exercise_edition uuid;
    n integer;
BEGIN
    -- Seed one draft at a time so accepted one-draft and insert-state guards stay active.
    FOR n IN 1..10000 LOOP
        INSERT INTO content_reading.passage_versions(passage_id, version_no, title, visibility)
        VALUES (passage, n, 'Synthetic retained Passage ' || n, 'PRIVATE') RETURNING id INTO passage_edition;
        UPDATE content_reading.passage_versions
        SET state = 'FROZEN', frozen_at = sequence_start + n * interval '1 second'
        WHERE id = passage_edition;
        INSERT INTO content_reading.exercise_versions
            (exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes)
        VALUES (exercise, passage, passage_edition, n, 'Synthetic retained Exercise ' || n, 'PRIVATE', '{LEARNING}')
        RETURNING id INTO exercise_edition;
        UPDATE content_reading.exercise_versions
        SET state = 'FROZEN', frozen_at = sequence_start + n * interval '1 second'
        WHERE id = exercise_edition;
    END LOOP;
END;
$seed$;
UPDATE content_reading.passages AS p
SET current_version_id = (SELECT id FROM content_reading.passage_versions WHERE passage_id = p.id AND version_no = 10000)
WHERE p.id = '24000000-0000-4000-8000-000000003010';
UPDATE content_reading.exercises AS e
SET current_version_id = (SELECT id FROM content_reading.exercise_versions WHERE exercise_id = e.id AND version_no = 10000)
WHERE e.id = '24000000-0000-4000-8000-000000003011';
ANALYZE content_reading.passage_versions;
ANALYZE content_reading.exercise_versions;

-- The page and total CTEs mirror the two branches of V23 history with planner-resolved root kind.
EXPLAIN (ANALYZE, BUFFERS, SETTINGS)
WITH frozen AS (
    SELECT id, frozen_at FROM content_reading.passage_versions
    WHERE passage_id = '24000000-0000-4000-8000-000000003010' AND state = 'FROZEN'
), selected AS (
    SELECT * FROM frozen ORDER BY frozen_at DESC, id DESC LIMIT 50 OFFSET 4950
), counted AS (
    SELECT count(*) AS total FROM frozen
)
SELECT (SELECT jsonb_agg(selected ORDER BY frozen_at DESC, id DESC) FROM selected), total FROM counted;

EXPLAIN (ANALYZE, BUFFERS, SETTINGS)
WITH frozen AS (
    SELECT id, frozen_at FROM content_reading.exercise_versions
    WHERE exercise_id = '24000000-0000-4000-8000-000000003011' AND state = 'FROZEN'
), selected AS (
    SELECT * FROM frozen ORDER BY frozen_at DESC, id DESC LIMIT 50 OFFSET 4950
), counted AS (
    SELECT count(*) AS total FROM frozen
)
SELECT (SELECT jsonb_agg(selected ORDER BY frozen_at DESC, id DESC) FROM selected), total FROM counted;

SET SESSION AUTHORIZATION content_staff_reader;
DO $history$
DECLARE
    reader uuid := '24000000-0000-4000-8000-000000003001';
    kind text;
    root uuid;
    page integer;
    data jsonb;
    started timestamptz;
    elapsed numeric;
BEGIN
    FOR kind, root IN VALUES ('PASSAGE', '24000000-0000-4000-8000-000000003010'::uuid),
                            ('EXERCISE', '24000000-0000-4000-8000-000000003011'::uuid) LOOP
        FOREACH page IN ARRAY ARRAY[0, 99] LOOP
            started := clock_timestamp();
            data := publication_staff.history(kind, root, page, 50, reader, 3);
            elapsed := extract(epoch FROM clock_timestamp() - started) * 1000;
            IF data#>>'{page,totalElements}' <> '10000' OR data#>>'{page,totalPages}' <> '200'
               OR jsonb_array_length(data->'data') <> 50
               OR ((data#>>'{data,0,isCurrent}')::boolean IS DISTINCT FROM (page = 0)) THEN
                RAISE EXCEPTION 'Unexpected retained history shape for % page %', kind, page;
            END IF;
            RAISE NOTICE 'V23 history %, retained=10000, page=%, size=50, scoped routine ms=%',
                kind, page, round(elapsed, 3);
        END LOOP;
    END LOOP;
END;
$history$;
RESET SESSION AUTHORIZATION;
ROLLBACK;

\set ON_ERROR_STOP on
-- Independent final-state observer. Run on the same disposable database as the browser journey:
-- psql -X -v evidence=<compact sanitized lifecycle JSON> -U postgres -d <fixture database>
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;

DO $fixture$
BEGIN
    IF current_database() !~ '^m25_public_(fresh|upgrade)_[a-f0-9]{32}$'
        OR current_setting('server_version_num') <> '170012'
        OR session_user <> 'postgres' OR current_user <> 'postgres'
        OR current_setting('transaction_read_only') <> 'on' THEN
        RAISE EXCEPTION 'Dedicated M2.8 observer requires its PostgreSQL 17.12 fixture and read-only transaction';
    END IF;
END
$fixture$;

WITH input AS (
    SELECT :'evidence'::jsonb AS wire
), expected AS (
    SELECT
        (wire->>'staffActorId')::uuid AS actor_id,
        (wire->>'courseId')::uuid AS course_id,
        (wire->>'levelId')::uuid AS level_id,
        (wire->>'lessonId')::uuid AS lesson_id,
        (wire#>>'{placement,lessonId}')::uuid AS placement_lesson_id,
        (wire#>>'{placement,position}')::integer AS placement_position,
        (wire#>>'{placement,revision}')::bigint AS placement_revision,
        (wire#>>'{passage,id}')::uuid AS passage_id,
        (wire#>>'{passage,firstEditionId}')::uuid AS first_edition,
        (wire#>>'{passage,secondEditionId}')::uuid AS second_edition,
        ARRAY(SELECT item.value::uuid FROM jsonb_array_elements_text(wire#>'{passage,firstParagraphIds}')
            WITH ORDINALITY item(value, position) ORDER BY item.position) AS first_paragraph_ids,
        ARRAY(SELECT item.value::uuid FROM jsonb_array_elements_text(wire#>'{passage,secondParagraphIds}')
            WITH ORDINALITY item(value, position) ORDER BY item.position) AS second_paragraph_ids,
        (wire#>>'{passage,firstOperationId}')::uuid AS first_operation,
        (wire#>>'{passage,bundleOperationId}')::uuid AS bundle_operation,
        (wire#>>'{singleExercise,id}')::uuid AS single_exercise,
        (wire#>>'{singleExercise,editionId}')::uuid AS single_edition,
        (wire#>>'{singleExercise,operationId}')::uuid AS single_operation,
        wire->'bundleMembers' AS bundle,
        (wire->>'withdrawnExerciseId')::uuid AS withdrawn_exercise,
        (wire->>'archivedPassageId')::uuid AS archived_passage,
        wire->>'pendingEmail' AS pending_email
    FROM input
), bundle AS (
    SELECT (member->>'id')::uuid AS root_id, (member->>'editionId')::uuid AS edition_id,
            (member->>'revision')::bigint AS revision
    FROM expected x CROSS JOIN LATERAL jsonb_array_elements(x.bundle) AS entry(member)
), exercise_expected AS (
    SELECT x.single_exercise AS root_id, x.single_edition AS edition_id, x.first_edition AS pinned_edition,
           5 AS expected_questions, NULL::bigint AS recorded_revision
    FROM expected x
    UNION ALL
    SELECT b.root_id, b.edition_id, x.second_edition, 1, b.revision FROM bundle b CROSS JOIN expected x
), receipt_expected AS (
    SELECT x.first_operation AS operation_id, 'PASSAGE' AS kind, x.passage_id AS passage_id,
           x.first_edition AS passage_version_id, NULL::uuid AS exercise_id,
           NULL::uuid AS exercise_version_id, 0 AS member_count FROM expected x
    UNION ALL
    SELECT x.bundle_operation, 'PASSAGE', x.passage_id, x.second_edition, NULL, NULL, 2 FROM expected x
    UNION ALL
    SELECT x.single_operation, 'EXERCISE', NULL, NULL, x.single_exercise, x.single_edition, 0 FROM expected x
), checks AS (
    SELECT
        '01 fixture browser evidence' AS assertion,
        coalesce(x.placement_lesson_id = x.lesson_id AND x.placement_position IN (2, 3) AND x.placement_revision = 2
            AND x.archived_passage = x.passage_id AND x.first_edition <> x.second_edition
            AND cardinality(x.first_paragraph_ids) > 0 AND cardinality(x.second_paragraph_ids) > 0
            AND NOT x.first_paragraph_ids && x.second_paragraph_ids
            AND x.pending_email ~ '^[a-z0-9][a-z0-9._+-]*@identity-test[.]invalid$'
            AND (SELECT count(DISTINCT operation_id) = 3 FROM receipt_expected)
            AND (SELECT count(*) = 2 AND count(DISTINCT root_id) = 2 AND count(DISTINCT edition_id) = 2
                        AND count(*) FILTER (WHERE root_id = x.withdrawn_exercise) = 1 FROM bundle), false) AS passed
    FROM expected x
    UNION ALL SELECT '02 catalog hierarchy and actor',
        EXISTS (
            SELECT 1 FROM content_catalog.course c JOIN content_catalog.course_level l ON l.course_id = c.id
            JOIN content_catalog.reading_lesson s ON s.level_id = l.id
            WHERE c.id = x.course_id AND l.id = x.level_id AND s.id = x.lesson_id
                AND c.status = 'ACTIVE' AND l.status = 'ACTIVE' AND s.status = 'ACTIVE'
        ) AND EXISTS (
            SELECT 1 FROM identity.users u JOIN identity.user_roles ur ON ur.user_id = u.id
            JOIN identity.roles r ON r.id = ur.role_id
            WHERE u.id = x.actor_id AND u.status = 'ACTIVE' AND r.code = 'ADMIN'
        ) AND (
            SELECT count(*) = 2 FROM content_catalog.content_capability_grants g
            WHERE g.grantee_id = x.actor_id AND g.revoked_at IS NULL AND g.scope = 'GLOBAL'
        )
    FROM expected x
    UNION ALL SELECT '03 placement CAS and audit',
        EXISTS (
            SELECT 1 FROM content_reading.placement p
            WHERE p.passage_id = x.passage_id AND p.lesson_id = x.lesson_id
                AND p.position = x.placement_position AND p.revision = x.placement_revision
        ) AND (
            SELECT count(*) = 2 AND count(DISTINCT a.revision) = 2 AND min(a.revision) = 1 AND max(a.revision) = 2
            FROM content_catalog.content_audit_events a
            WHERE a.actor_id = x.actor_id AND a.operation = 'SET_PLACEMENT' AND a.entity_kind = 'PLACEMENT'
                AND a.passage_id = x.passage_id AND a.placement_passage_id = x.passage_id
        )
    FROM expected x
    UNION ALL SELECT '04 retained frozen Passage and exact ordered paragraphs',
        EXISTS (
            SELECT 1 FROM content_reading.passages p
            JOIN content_reading.passage_versions a ON (a.passage_id, a.id) = (p.id, x.first_edition)
            JOIN content_reading.passage_versions b ON (b.passage_id, b.id) = (p.id, x.second_edition)
            WHERE p.id = x.passage_id AND p.author_id = x.actor_id AND p.current_version_id IS NULL
                AND p.archived_at IS NOT NULL AND b.base_version_id = a.id
                AND a.state = 'FROZEN' AND b.state = 'FROZEN' AND a.visibility = 'PUBLIC' AND b.visibility = 'PUBLIC'
        ) AND x.first_paragraph_ids = ARRAY(
            SELECT p.id FROM content_reading.paragraphs p WHERE p.passage_version_id = x.first_edition ORDER BY p.position
        ) AND x.second_paragraph_ids = ARRAY(
            SELECT p.id FROM content_reading.paragraphs p WHERE p.passage_version_id = x.second_edition ORDER BY p.position
        )
    FROM expected x
    UNION ALL SELECT '05 exact Exercise pins, frozen graph, modes and question types',
        (
            SELECT count(*) = 3 FROM exercise_expected e
            JOIN content_reading.exercises root ON root.id = e.root_id AND root.passage_id = x.passage_id
            JOIN content_reading.exercise_versions v ON (v.exercise_id, v.id) = (root.id, e.edition_id)
            JOIN content_reading.passage_versions parent ON parent.id = e.pinned_edition
            WHERE v.state = 'FROZEN' AND v.visibility = 'PUBLIC' AND v.passage_version_id = e.pinned_edition
                AND v.passage_id = x.passage_id AND root.author_id = x.actor_id AND root.archived_at IS NULL
                AND root.current_version_id IS NOT DISTINCT FROM
                    CASE WHEN e.root_id = x.withdrawn_exercise THEN NULL::uuid ELSE e.edition_id END
                AND (e.recorded_revision IS NULL OR (v.revision = e.recorded_revision AND v.frozen_at = parent.frozen_at))
                AND (SELECT count(*) = e.expected_questions AND count(DISTINCT q.type) = e.expected_questions
                     FROM content_reading.questions q WHERE q.exercise_version_id = v.id)
                AND v.available_modes IN ('{LEARNING}', '{EXAM}', '{LEARNING,EXAM}')
                AND CASE WHEN 'EXAM' = ANY (v.available_modes)
                         THEN v.exam_duration_seconds BETWEEN 1 AND 86400
                         ELSE v.exam_duration_seconds IS NULL END
        )
    FROM expected x
    UNION ALL SELECT '06 exact Evidence referential integrity and question coverage',
        (
            SELECT count(*) = 3 FROM exercise_expected e
            WHERE (SELECT count(*) = e.expected_questions AND count(DISTINCT linked.question_id) = e.expected_questions
                   FROM content_reading.evidence linked
                   WHERE linked.exercise_version_id = e.edition_id)
                AND (SELECT count(*) = e.expected_questions
                     FROM content_reading.evidence linked
                     JOIN content_reading.questions q ON (q.exercise_version_id,q.id) = (linked.exercise_version_id,linked.question_id)
                     JOIN content_reading.paragraphs p ON (p.passage_version_id,p.id) = (linked.passage_version_id,linked.paragraph_id)
                     WHERE linked.exercise_version_id = e.edition_id AND linked.passage_version_id = e.pinned_edition
                         AND (e.root_id = x.single_exercise OR linked.paragraph_id = x.second_paragraph_ids[1]))
        )
    FROM expected x
    UNION ALL SELECT '07 one receipt and one actor-linked typed audit per publication intent',
        (
            SELECT count(*) = 3 FROM receipt_expected e
            JOIN content_publication.receipts r ON r.operation_id = e.operation_id AND r.kind = e.kind
                AND r.passage_id IS NOT DISTINCT FROM e.passage_id AND r.passage_version_id IS NOT DISTINCT FROM e.passage_version_id
                AND r.exercise_id IS NOT DISTINCT FROM e.exercise_id AND r.exercise_version_id IS NOT DISTINCT FROM e.exercise_version_id
                AND r.member_count = e.member_count AND r.actor_id = x.actor_id AND r.encoder_version = 1
            LEFT JOIN content_reading.passage_versions pv ON pv.id = e.passage_version_id
            LEFT JOIN content_reading.exercise_versions ev ON ev.id = e.exercise_version_id
            JOIN content_catalog.content_audit_events a ON a.publication_operation_id = r.operation_id
                AND a.request_id = r.operation_id AND a.actor_id = r.actor_id AND a.operation = 'PUBLISH'
                AND a.entity_kind::text = r.kind AND a.revision = coalesce(pv.revision, ev.revision)
                AND a.passage_id IS NOT DISTINCT FROM r.passage_id AND a.passage_version_id IS NOT DISTINCT FROM r.passage_version_id
                AND a.exercise_id IS NOT DISTINCT FROM r.exercise_id AND a.exercise_version_id IS NOT DISTINCT FROM r.exercise_version_id
        ) AND (
            SELECT count(*) = 3 FROM content_publication.receipts r WHERE r.passage_id = x.passage_id
                OR r.exercise_id IN (SELECT root_id FROM exercise_expected)
        ) AND (
            SELECT count(*) = 2 FROM bundle b JOIN content_publication.receipt_members m
              ON (m.exercise_id, m.exercise_version_id) = (b.root_id, b.edition_id)
            WHERE m.operation_id = x.bundle_operation AND m.passage_version_id = x.second_edition
        )
    FROM expected x
    UNION ALL SELECT '08 typed withdrawal and archive, no public final pointers',
        (SELECT count(*) = 1 FROM content_catalog.content_audit_events a JOIN bundle b ON b.root_id = x.withdrawn_exercise
         WHERE a.actor_id = x.actor_id AND a.operation = 'WITHDRAW' AND a.entity_kind = 'EXERCISE'
             AND (a.exercise_id, a.exercise_version_id, a.revision) = (b.root_id, b.edition_id, b.revision)
             AND a.publication_operation_id IS NULL)
        AND (SELECT count(*) = 1 FROM content_catalog.content_audit_events a
             WHERE a.actor_id = x.actor_id AND a.operation = 'ARCHIVE' AND a.entity_kind = 'PASSAGE'
                 AND (a.passage_id, a.passage_version_id) = (x.passage_id, x.second_edition)
                 AND a.publication_operation_id IS NULL)
        AND NOT EXISTS (SELECT 1 FROM public_projection.eligible_passage p WHERE p.id = x.passage_id)
        AND NOT EXISTS (SELECT 1 FROM public_projection.eligible_exercise e WHERE e.passage_id = x.passage_id)
    FROM expected x
    UNION ALL SELECT '09 PENDING account remains unverified and without credentials',
        EXISTS (
            SELECT 1 FROM identity.users u
            WHERE u.canonical_email = x.pending_email AND u.status = 'PENDING' AND u.password_hash IS NULL
                AND u.verified_at IS NULL AND u.verification_method IS NULL AND u.verification_evidence_ref IS NULL
        )
    FROM expected x
    UNION ALL SELECT '10 public reader remains separate with ten exact routine grants',
        (SELECT count(*) = 10 FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
         WHERE n.nspname = 'public_projection' AND pg_catalog.has_function_privilege('content_public_reader', p.oid, 'EXECUTE'))
        AND NOT pg_catalog.has_schema_privilege('content_public_reader', 'identity', 'USAGE')
        AND NOT pg_catalog.has_schema_privilege('content_public_reader', 'reading_staff', 'USAGE')
        AND NOT pg_catalog.has_schema_privilege('content_public_reader', 'exercise_staff', 'USAGE')
        AND NOT pg_catalog.has_table_privilege('content_public_reader', 'content_reading.evidence', 'SELECT,INSERT,UPDATE,DELETE')
        AND NOT pg_catalog.has_table_privilege('content_public_reader', 'content_catalog.content_audit_events', 'SELECT,INSERT,UPDATE,DELETE')
        AND NOT pg_catalog.has_table_privilege('content_public_reader', 'content_publication.receipts', 'SELECT,INSERT,UPDATE,DELETE')
        AND NOT EXISTS (
            SELECT 1 FROM pg_catalog.pg_auth_members m JOIN pg_catalog.pg_roles r ON r.oid IN (m.member, m.roleid)
            WHERE r.rolname IN ('content_public_reader', 'content_public_projection_owner')
        )
)
SELECT jsonb_object_agg(assertion, coalesce(passed, false))::text AS m28_verdict FROM checks
\gset

SELECT key AS assertion, value AS passed
FROM jsonb_each_text(:'m28_verdict'::jsonb) ORDER BY key;
SELECT count(*) = 10 AND bool_and(value = 'true') AS m28_pass
FROM jsonb_each_text(:'m28_verdict'::jsonb)
\gset

\if :m28_pass
    COMMIT;
\else
    DO $failure$ BEGIN RAISE EXCEPTION 'M2.8 integrated final-state assertions failed'; END $failure$;
\endif

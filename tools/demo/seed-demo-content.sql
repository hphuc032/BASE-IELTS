-- Synthetic additions to the checksum-pinned M2.5 functional fixture.
BEGIN;
DO $$
BEGIN
    IF current_database() !~ '^m25_public_fresh_[a-f0-9]{32}$' OR session_user <> 'postgres' THEN
        RAISE EXCEPTION 'Dedicated local Demo fixture required';
    END IF;
END
$$;

INSERT INTO content_catalog.content_capability_grants(grantee_id,grantor_id,capability)
SELECT staff.id, fixture_author.id, capability::content_catalog.capability
FROM identity.users staff CROSS JOIN identity.users fixture_author
CROSS JOIN (VALUES ('CONTENT_EDIT'), ('CONTENT_PUBLISH')) grants(capability)
WHERE staff.canonical_email = 'staff@local-demo.invalid'
  AND staff.status = 'ACTIVE'
  AND staff.account_kind = 'DEDICATED_OPERATOR'
  AND fixture_author.canonical_email = 'author@m25.invalid';

INSERT INTO content_catalog.course_level(id,course_id,code,name,display_order,status)
VALUES (md5('g02:foundations')::uuid, md5('m25:course:m25-empty')::uuid,
        'foundations', 'Reading Foundations', 1, 'ACTIVE');

INSERT INTO content_catalog.reading_lesson(id,level_id,slug,title,display_order,status)
VALUES (md5('g02:first-lesson')::uuid, md5('g02:foundations')::uuid,
        'first-lesson', 'Working with a Reading Passage', 1, 'ACTIVE'),
       (md5('g02:second-lesson')::uuid, md5('g02:foundations')::uuid,
        'second-lesson', 'Identifying Key Ideas', 2, 'ACTIVE');

INSERT INTO content_reading.placement(passage_id,lesson_id,position)
VALUES (md5('m25:passage:m25-bundle')::uuid, md5('g02:first-lesson')::uuid, 1);

DO $$
BEGIN
    IF (SELECT count(*) FROM identity.users WHERE canonical_email IN
        ('staff@local-demo.invalid','student-one@local-demo.invalid','student-two@local-demo.invalid')
        AND status = 'ACTIVE') <> 3
        OR (SELECT count(*) FROM content_catalog.course) < 2
        OR (SELECT count(*) FROM content_catalog.course_level) < 3
        OR (SELECT count(*) FROM content_catalog.reading_lesson) < 6
        OR (SELECT count(*) FROM content_reading.passages) < 6
        OR (SELECT count(*) FROM content_reading.exercises) < 6 THEN
        RAISE EXCEPTION 'Synthetic Demo account or content cardinality failed';
    END IF;
END
$$;
COMMIT;

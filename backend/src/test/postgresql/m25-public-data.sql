-- Synthetic projection records. Apply only in the isolated M2.5 database.
BEGIN;
DO $$
BEGIN
    IF current_database() !~ '^m25_public_(fresh|upgrade)_[a-f0-9]{32}$' OR session_user <> 'postgres' THEN
        RAISE EXCEPTION 'Dedicated M2.5 fixture required';
    END IF;
END
$$;

INSERT INTO identity.users(id, canonical_email, display_name, status, password_hash, verified_at, verification_method)
VALUES (md5('m25:author')::uuid, 'author@m25.invalid', 'PRIVATE_AUTHOR_SENTINEL',
        'ACTIVE', 'fixture-only', now(), 'MAILBOX_TOKEN');

INSERT INTO content_catalog.course(id, slug, title, description, display_order, status)
SELECT md5('m25:course:' || slug)::uuid, slug, title, description, n, status::content_catalog.catalog_status
FROM (VALUES ('m25-active', 'ViỆt %_ Literacy', NULL, 1, 'ACTIVE'),
             ('m25-empty', 'Empty course', 'Navigation only', 1, 'ACTIVE'),
             ('m25-inactive', 'Inactive course', NULL, 2, 'INACTIVE'),
             ('m25-archived', 'Archived course', NULL, 3, 'ARCHIVED')) AS seed(slug,title,description,n,status);

INSERT INTO content_catalog.course_level(id,course_id,code,name,display_order,status)
SELECT md5('m25:level:' || code)::uuid, md5('m25:course:' || parent)::uuid, code, title, n, status::content_catalog.catalog_status
FROM (VALUES ('m25-level', 'm25-active', 'Active level', 1, 'ACTIVE'),
             ('m25-empty-level', 'm25-active', 'Empty level', 1, 'ACTIVE'),
             ('m25-inactive-level', 'm25-active', 'Inactive level', 2, 'INACTIVE'),
             ('m25-hidden-level', 'm25-inactive', 'Hidden level', 1, 'ACTIVE')) AS seed(code,parent,title,n,status);

INSERT INTO content_catalog.reading_lesson(id,level_id,slug,title,display_order,status)
SELECT md5('m25:lesson:' || slug)::uuid, md5('m25:level:' || parent)::uuid, slug, title, 1, status::content_catalog.catalog_status
FROM (VALUES ('m25-lesson', 'm25-level', 'Active lesson', 'ACTIVE'),
             ('m25-empty-lesson', 'm25-level', 'Empty lesson', 'ACTIVE'),
             ('m25-inactive-lesson', 'm25-level', 'Inactive lesson', 'INACTIVE'),
             ('m25-hidden-lesson', 'm25-hidden-level', 'Hidden lesson', 'ACTIVE')) AS seed(slug,parent,title,status);

INSERT INTO content_reading.topics(id,slug,label)
VALUES (md5('m25:topic')::uuid,'m25-topic','A topic');

CREATE TEMP TABLE m25_passages (slug text, latest_public boolean, lifecycle text) ON COMMIT DROP;
INSERT INTO m25_passages VALUES
    ('m25-passage',true,'current'),('m25-placed',true,'current'),('m25-independent',true,'current'),
    ('m25-private',false,'current'),('m25-draft',true,'draft'),('m25-withdrawn',true,'withdrawn'),
    ('m25-archived-passage',true,'archived'),('m25-bundle',true,'bundle');

INSERT INTO content_reading.passages(id,slug,author_id)
SELECT md5('m25:passage:' || slug)::uuid, slug, md5('m25:author')::uuid FROM m25_passages;

-- Freeze historical editions before inserting the next draft to preserve one-draft uniqueness.
INSERT INTO content_reading.passage_versions(id,passage_id,version_no,title,summary,instructions,topic_id,visibility)
SELECT md5('m25:passage-edition-1:' || slug)::uuid, md5('m25:passage:' || slug)::uuid, 1,
       CASE WHEN slug='m25-passage' THEN 'ViỆt đọc' ELSE slug || ' first' END,
       NULL,'PRIVATE_STAFF_INSTRUCTIONS', CASE WHEN slug='m25-passage' THEN md5('m25:topic')::uuid END, 'PUBLIC'
FROM m25_passages;
INSERT INTO content_reading.paragraphs(id,passage_version_id,position,heading,body)
SELECT md5('m25:paragraph:' || slug || ':' || i)::uuid, md5('m25:passage-edition-1:' || slug)::uuid, i,
       CASE WHEN i=1 THEN 'First heading' END, slug || ' paragraph ' || i
FROM m25_passages CROSS JOIN generate_series(1,2) AS i;
INSERT INTO content_reading.translations(paragraph_id,language,text)
SELECT id,language,'PRIVATE_TRANSLATION_SENTINEL'
FROM content_reading.paragraphs CROSS JOIN (VALUES ('vi'),('fr')) AS lang(language)
WHERE passage_version_id=md5('m25:passage-edition-1:m25-passage')::uuid;
UPDATE content_reading.passage_versions v SET state='FROZEN', frozen_at='2026-01-01 00:00+00'
FROM m25_passages p WHERE v.id=md5('m25:passage-edition-1:' || p.slug)::uuid AND p.lifecycle<>'draft';

INSERT INTO content_reading.passage_versions(id,passage_id,version_no,title,visibility)
SELECT md5('m25:passage-edition-2:' || slug)::uuid, md5('m25:passage:' || slug)::uuid, 2, slug || ' second',
       CASE WHEN latest_public THEN 'PUBLIC' ELSE 'PRIVATE' END::content_reading.visibility
FROM m25_passages WHERE slug IN ('m25-private','m25-bundle');
INSERT INTO content_reading.paragraphs(id,passage_version_id,position,body)
VALUES (md5('m25:bundle-new-paragraph')::uuid,md5('m25:passage-edition-2:m25-bundle')::uuid,1,'Bundle edition two');
UPDATE content_reading.passage_versions SET state='FROZEN', frozen_at='2026-02-01 00:00+00'
WHERE id=md5('m25:passage-edition-2:m25-private')::uuid;

UPDATE content_reading.passages p SET current_version_id =
    md5('m25:passage-edition-' || CASE WHEN seed.slug='m25-private' THEN '2' ELSE '1' END || ':' || seed.slug)::uuid
FROM m25_passages seed
WHERE p.slug=seed.slug AND seed.lifecycle IN ('current','bundle');
UPDATE content_reading.passages SET archived_at='2026-03-01 00:00+00' WHERE slug='m25-archived-passage';

INSERT INTO content_reading.placement(passage_id,lesson_id,position)
SELECT md5('m25:passage:' || passage)::uuid, md5('m25:lesson:' || lesson)::uuid,n
FROM (VALUES ('m25-passage','m25-lesson',2),('m25-placed','m25-lesson',1),
             ('m25-private','m25-lesson',3),('m25-independent','m25-hidden-lesson',1)) AS seed(passage,lesson,n);

CREATE TEMP TABLE m25_exercises(slug text, passage text, lifecycle text) ON COMMIT DROP;
INSERT INTO m25_exercises VALUES ('m25-exercise','m25-passage','current'), ('m25-exercise-stale','m25-private','current'),
    ('m25-exercise-private','m25-passage','private'), ('m25-exercise-draft','m25-passage','draft'),
    ('m25-exercise-withdrawn','m25-passage','withdrawn'), ('m25-exercise-archived','m25-passage','archived');
INSERT INTO m25_exercises SELECT 'm25-bundle-ex-' || n,'m25-bundle','bundle' FROM generate_series(1,4) AS n;

INSERT INTO content_reading.exercises(id,slug,passage_id,author_id)
SELECT md5('m25:exercise:' || slug)::uuid, slug, md5('m25:passage:' || passage)::uuid, md5('m25:author')::uuid
FROM m25_exercises;
INSERT INTO content_reading.exercise_versions(id,exercise_id,passage_id,passage_version_id,version_no,visibility,title,
                                             available_modes,exam_duration_seconds)
SELECT md5('m25:exercise-edition-1:' || slug)::uuid, md5('m25:exercise:' || slug)::uuid, md5('m25:passage:' || passage)::uuid,
       md5('m25:passage-edition-1:' || passage)::uuid,1,
       CASE WHEN lifecycle='private' THEN 'PRIVATE' ELSE 'PUBLIC' END::content_reading.visibility,
       slug || ' first', '{LEARNING,EXAM}'::content_reading.exercise_mode[],120
FROM m25_exercises;

INSERT INTO content_reading.question_groups(id,exercise_version_id,position,instructions)
VALUES (md5('m25:group')::uuid,md5('m25:exercise-edition-1:m25-exercise')::uuid,1,'PRIVATE_GROUP_SENTINEL');
INSERT INTO content_reading.questions(id,exercise_version_id,group_id,position,type,prompt,points)
VALUES (md5('m25:question')::uuid,md5('m25:exercise-edition-1:m25-exercise')::uuid,md5('m25:group')::uuid,
        1,'TRUE_FALSE_NOT_GIVEN','PRIVATE_QUESTION_SENTINEL',1);
INSERT INTO content_reading.marking(question_id,type,enum_value)
VALUES(md5('m25:question')::uuid,'TRUE_FALSE_NOT_GIVEN','TRUE');
INSERT INTO content_reading.explanations(question_id,explanation)
VALUES(md5('m25:question')::uuid,'PRIVATE_EXPLANATION_SENTINEL');
INSERT INTO content_reading.evidence(exercise_version_id,question_id,passage_version_id,paragraph_id,locator)
VALUES(md5('m25:exercise-edition-1:m25-exercise')::uuid,md5('m25:question')::uuid,
       md5('m25:passage-edition-1:m25-passage')::uuid,md5('m25:paragraph:m25-passage:1')::uuid,'PRIVATE_EVIDENCE_SENTINEL');

UPDATE content_reading.exercise_versions v SET state='FROZEN', frozen_at='2026-01-01 00:00+00'
FROM m25_exercises seed WHERE v.id=md5('m25:exercise-edition-1:' || seed.slug)::uuid AND seed.lifecycle<>'draft';
UPDATE content_reading.exercises e SET current_version_id=md5('m25:exercise-edition-1:' || seed.slug)::uuid
FROM m25_exercises seed WHERE e.slug=seed.slug AND seed.lifecycle IN ('current','private','bundle');
UPDATE content_reading.exercises SET archived_at='2026-03-01 00:00+00' WHERE slug='m25-exercise-archived';

INSERT INTO content_reading.exercise_versions(id,exercise_id,passage_id,passage_version_id,version_no,visibility,title,available_modes)
SELECT md5('m25:exercise-edition-2:' || slug)::uuid,md5('m25:exercise:' || slug)::uuid,md5('m25:passage:m25-bundle')::uuid,
       md5('m25:passage-edition-2:m25-bundle')::uuid,2,'PUBLIC',slug || ' second','{LEARNING}'::content_reading.exercise_mode[]
FROM m25_exercises WHERE lifecycle='bundle';

COMMIT;

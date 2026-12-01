-- Representative timing rows. Load after correctness tests in each dedicated M2.5 fixture.
BEGIN;
DO $$
BEGIN
    IF current_database() !~ '^m25_public_(fresh|upgrade)_[a-f0-9]{32}$' OR session_user <> 'postgres' THEN
        RAISE EXCEPTION 'Dedicated M2.5 fixture required';
    END IF;
END
$$;

INSERT INTO content_catalog.course(id, slug, title, description, display_order, status)
SELECT md5('m25:timing:course:' || n)::uuid, 'm25-timing-course-' || lpad(n::text,5,'0'),
       'Timing course ' || n, CASE WHEN n%3=0 THEN repeat('Course material. ', 16) END, 1+n%40,
       CASE WHEN n=1 OR n%5<3 THEN 'ACTIVE' WHEN n%5=3 THEN 'INACTIVE' ELSE 'ARCHIVED' END::content_catalog.catalog_status
FROM generate_series(1,20000) AS n;

INSERT INTO content_catalog.course_level(id,course_id,code,name,display_order,status)
SELECT md5('m25:timing:level:' || n)::uuid, md5('m25:timing:course:1')::uuid,
       'm25-timing-level-' || lpad(n::text,2,'0'),'Timing level ' || n, 1+n%4,
       CASE WHEN n=1 OR n%6<>0 THEN 'ACTIVE' ELSE 'INACTIVE' END::content_catalog.catalog_status
FROM generate_series(1,24) AS n;

INSERT INTO content_catalog.reading_lesson(id,level_id,slug,title,display_order,status)
SELECT md5('m25:timing:lesson:' || n)::uuid, md5('m25:timing:level:1')::uuid,
       'm25-timing-lesson-' || lpad(n::text,3,'0'),'Timing lesson ' || n, 1+n%24,
       CASE WHEN n=1 OR n%6<>0 THEN 'ACTIVE' ELSE 'INACTIVE' END::content_catalog.catalog_status
FROM generate_series(1,256) AS n;

CREATE TEMP TABLE m25_timing_passages ON COMMIT DROP AS
SELECT n, md5('m25:timing:passage:' || n)::uuid AS root, md5('m25:timing:passage-1:' || n)::uuid AS old_edition,
       md5('m25:timing:passage-2:' || n)::uuid AS edition,
       CASE WHEN n=1 THEN 'm25-timing-large-passage' ELSE 'm25-timing-passage-' || lpad(n::text,5,'0') END AS slug,
       n<=100 OR n%10 NOT IN (5,6) AS public_edition,
       n>100 AND n%10=8 AS draft_only, n>100 AND n%10=9 AS archived,
       n>100 AND n%10=7 AS withdrawn
FROM generate_series(1,20000) AS n;

INSERT INTO content_reading.passages(id,slug,author_id)
SELECT root,slug,md5('m25:author')::uuid FROM m25_timing_passages;

INSERT INTO content_reading.passage_versions(id,passage_id,version_no,title,visibility)
SELECT old_edition,root,1,'Historical timing passage ' || n,'PUBLIC' FROM m25_timing_passages;
INSERT INTO content_reading.paragraphs(passage_version_id,position,body)
SELECT old_edition,1,'Historical benchmark original' FROM m25_timing_passages;
UPDATE content_reading.passage_versions p SET state='FROZEN',frozen_at='2026-01-01 00:00+00'
FROM m25_timing_passages f WHERE p.id=f.old_edition;

INSERT INTO content_reading.passage_versions(id,passage_id,version_no,title,summary,topic_id,visibility,base_version_id)
SELECT edition,root,2,'Timing passage ' || n, CASE WHEN n%3=0 THEN repeat('Reading material. ',12) || 'End.' END,
       CASE WHEN n%2=0 THEN md5('m25:topic')::uuid END,
       CASE WHEN public_edition THEN 'PUBLIC' ELSE 'PRIVATE' END::content_reading.visibility,old_edition
FROM m25_timing_passages;
INSERT INTO content_reading.paragraphs(passage_version_id,position,heading,body)
SELECT f.edition,g.pos,CASE WHEN g.pos=1 THEN 'Timing heading' END,
       CASE WHEN f.n=1 THEN repeat(chr(233),8000) ELSE 'Benchmark original text' END
FROM m25_timing_passages f CROSS JOIN LATERAL generate_series(1,CASE WHEN f.n=1 THEN 32 ELSE 1 END) AS g(pos);
INSERT INTO content_reading.translations(paragraph_id,language,text)
SELECT p.id,lang,'Fixture translation sentinel'
FROM content_reading.paragraphs p CROSS JOIN (VALUES ('vi'),('fr')) AS language(lang)
WHERE p.passage_version_id=md5('m25:timing:passage-2:1')::uuid;

-- Build a valid Passage with exactly 524,288 canonical authored bytes.
DO $$
DECLARE
    edition constant uuid := md5('m25:timing:passage-2:1')::uuid;
    remaining bigint := 524288 - content_publisher.validate_passage(edition);
    paragraph record;
    increase integer;
BEGIN
    IF remaining < 0 OR remaining > 256000 THEN RAISE EXCEPTION 'Unexpected Passage timing seed length'; END IF;
    FOR paragraph IN SELECT id FROM content_reading.paragraphs WHERE passage_version_id=edition ORDER BY position LOOP
        EXIT WHEN remaining=0;
        increase := least(remaining,8000);
        UPDATE content_reading.paragraphs SET body=repeat(chr(30028),increase) || repeat(chr(233),8000-increase)
        WHERE id=paragraph.id;
        remaining := remaining - increase;
    END LOOP;
    IF remaining<>0 OR content_publisher.validate_passage(edition)<>524288 THEN
        RAISE EXCEPTION 'Largest Passage timing fixture has the wrong canonical length';
    END IF;
END
$$;

UPDATE content_reading.passage_versions p SET state='FROZEN',frozen_at='2026-02-01 00:00+00'::timestamptz + (f.n%31)*interval '1 second'
FROM m25_timing_passages f WHERE p.id=f.edition AND NOT f.draft_only;
UPDATE content_reading.passages p SET current_version_id=
    CASE WHEN f.archived OR f.withdrawn OR f.draft_only THEN NULL ELSE f.edition END,
    archived_at=CASE WHEN f.archived THEN '2026-03-01 00:00+00'::timestamptz END
FROM m25_timing_passages f WHERE p.id=f.root;
INSERT INTO content_reading.placement(passage_id,lesson_id,position)
SELECT root,md5('m25:timing:lesson:1')::uuid,n FROM m25_timing_passages;

-- 100 eligible cohorts with four cards each, plus stale pins on historical editions.
CREATE TEMP TABLE m25_timing_exercises ON COMMIT DROP AS
SELECT f.n,slot, f.root AS passage, CASE WHEN f.n<=100 THEN f.edition ELSE f.old_edition END AS pin,
       md5('m25:timing:exercise:' || f.n || ':' || slot)::uuid AS root,
       md5('m25:timing:exercise-edition:' || f.n || ':' || slot)::uuid AS edition,
       'm25-timing-exercise-' || lpad(f.n::text,5,'0') || '-' || slot AS slug
FROM m25_timing_passages f CROSS JOIN LATERAL generate_series(1, CASE WHEN f.n<=100 THEN 4 ELSE 1 END) AS slot
WHERE f.n<=100 OR (f.n BETWEEN 101 AND 200 AND f.public_edition AND NOT(f.archived OR f.withdrawn OR f.draft_only));

INSERT INTO content_reading.exercises(id,slug,passage_id,author_id)
SELECT root,slug,passage,md5('m25:author')::uuid FROM m25_timing_exercises;
INSERT INTO content_reading.exercise_versions(id,exercise_id,passage_id,passage_version_id,version_no,
                                             visibility,title,available_modes,exam_duration_seconds)
SELECT edition,root,passage,pin,1,'PUBLIC','Timing exercise ' || n || '/' || slot,
       CASE slot WHEN 1 THEN '{LEARNING}' WHEN 2 THEN '{EXAM}' ELSE '{LEARNING,EXAM}' END::content_reading.exercise_mode[],
       CASE WHEN slot<>1 THEN 120 END
FROM m25_timing_exercises;

CREATE TEMP TABLE m25_timing_questions ON COMMIT DROP AS
SELECT e.edition, group_number, q, md5('m25:timing:group:' || e.edition || ':' || group_number)::uuid AS group_id,
       md5('m25:timing:question:' || e.edition || ':' || group_number || ':' || q)::uuid AS question_id
FROM m25_timing_exercises e
CROSS JOIN LATERAL generate_series(1,CASE WHEN e.n=1 THEN 20 ELSE 1 END) AS group_number
CROSS JOIN LATERAL generate_series(1,CASE WHEN e.n=1 THEN 5 ELSE 1 END) AS q;
INSERT INTO content_reading.question_groups(id,exercise_version_id,position)
SELECT DISTINCT group_id,edition,group_number FROM m25_timing_questions;
INSERT INTO content_reading.questions(id,exercise_version_id,group_id,position,type,prompt,points)
SELECT question_id,edition,group_id,q,'TRUE_FALSE_NOT_GIVEN','Synthetic benchmark question',1 FROM m25_timing_questions;
INSERT INTO content_reading.marking(question_id,type,enum_value)
SELECT question_id,'TRUE_FALSE_NOT_GIVEN','TRUE' FROM m25_timing_questions;
INSERT INTO content_reading.explanations(question_id,explanation)
SELECT question_id,'x' FROM m25_timing_questions;

-- The 512 KiB Passage and four 384 KiB Exercises total exactly 2 MiB under V23.
DO $$
DECLARE
    passage_edition constant uuid := md5('m25:timing:passage-2:1')::uuid;
    total bigint := content_publisher.validate_passage(passage_edition);
    item record;
    question record;
    remaining bigint;
    increase integer;
    actual bigint;
BEGIN
    FOR item IN SELECT e.edition FROM m25_timing_exercises e WHERE e.n=1 ORDER BY e.slot LOOP
        remaining := 393216 - content_publisher.validate_exercise(item.edition, passage_edition);
        IF remaining < 0 OR remaining > 399900 THEN RAISE EXCEPTION 'Unexpected Exercise timing seed length'; END IF;
        FOR question IN SELECT question_id FROM m25_timing_questions q WHERE q.edition=item.edition ORDER BY group_number,q.q LOOP
            EXIT WHEN remaining=0;
            increase := least(remaining,3999);
            UPDATE content_reading.explanations SET explanation=repeat('x',1+increase) WHERE question_id=question.question_id;
            remaining := remaining-increase;
        END LOOP;
        actual := content_publisher.validate_exercise(item.edition, passage_edition);
        IF remaining<>0 OR actual<>393216 THEN RAISE EXCEPTION 'Exercise timing fixture has the wrong canonical length'; END IF;
        total := total + actual;
    END LOOP;
    IF total<>2097152 THEN RAISE EXCEPTION 'Timing bundle has the wrong canonical length'; END IF;
    RAISE NOTICE 'V23 validated fixture: 32-paragraph authored Passage 524288 bytes, 4 Exercises, aggregate % bytes', total;
END
$$;

UPDATE content_reading.exercise_versions v SET state='FROZEN',frozen_at='2026-02-02 00:00+00'::timestamptz + (e.n%31)*interval '1 second'
FROM m25_timing_exercises e WHERE v.id=e.edition;
UPDATE content_reading.exercises x SET current_version_id=e.edition FROM m25_timing_exercises e WHERE x.id=e.root;

ANALYZE content_catalog.course,content_catalog.course_level,content_catalog.reading_lesson,
    content_reading.passages,content_reading.passage_versions,content_reading.paragraphs,
    content_reading.topics,content_reading.placement,content_reading.exercises,content_reading.exercise_versions;

SELECT (SELECT count(*) FROM m25_timing_passages) AS passage_roots,
       (SELECT count(*) FROM m25_timing_exercises WHERE n<=100) AS eligible_exercise_cards,
       (SELECT count(*) FROM m25_timing_exercises WHERE n>100) AS stale_exercise_pins;

COMMIT;

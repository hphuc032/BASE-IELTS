-- Representative durable V22 rows for the disposable upgrade fixture.
DO $seed$
DECLARE
    author uuid;
    course uuid;
    passage uuid;
    draft uuid;
    paragraph uuid;
    exercise uuid;
    edition uuid;
    question_group uuid;
    question uuid;
BEGIN
    INSERT INTO identity.users(canonical_email, display_name, status, password_hash, verified_at, verification_method)
    VALUES ('m24-retained@fixture.invalid', 'Retained fixture author', 'ACTIVE', 'synthetic-fence-only',
        clock_timestamp(), 'MAILBOX_TOKEN') RETURNING id INTO author;
    INSERT INTO content_catalog.course(slug, title, display_order)
    VALUES ('m24-retained-course', 'Retained course', 1) RETURNING id INTO course;
    INSERT INTO content_reading.passages(slug, author_id)
    VALUES ('m24-retained-passage', author) RETURNING id INTO passage;
    INSERT INTO content_reading.passage_versions(passage_id, version_no, title, visibility)
    VALUES (passage, 1, 'Retained passage', 'PRIVATE') RETURNING id INTO draft;
    INSERT INTO content_reading.paragraphs(passage_version_id, position, body)
    VALUES (draft, 1, 'Retained excerpt source') RETURNING id INTO paragraph;
    UPDATE content_reading.passage_versions SET state='FROZEN', frozen_at=clock_timestamp() WHERE id=draft;
    UPDATE content_reading.passages SET current_version_id=draft WHERE id=passage;
    INSERT INTO content_reading.placement(passage_id) VALUES (passage);
    INSERT INTO content_reading.exercises(slug, passage_id, author_id)
    VALUES ('m24-retained-exercise', passage, author) RETURNING id INTO exercise;
    INSERT INTO content_reading.exercise_versions(exercise_id, passage_id, passage_version_id, version_no, title,
        visibility, available_modes) VALUES (exercise, passage, draft, 1, 'Retained exercise', 'PRIVATE', '{LEARNING}')
        RETURNING id INTO edition;
    INSERT INTO content_reading.question_groups(exercise_version_id, position)
    VALUES (edition, 1) RETURNING id INTO question_group;
    INSERT INTO content_reading.questions(exercise_version_id, group_id, position, type, prompt, points)
    VALUES (edition, question_group, 1, 'TRUE_FALSE_NOT_GIVEN', 'Retained question', 1) RETURNING id INTO question;
    INSERT INTO content_reading.evidence(exercise_version_id, question_id, passage_version_id, paragraph_id)
    VALUES (edition, question, draft, paragraph);
    INSERT INTO content_catalog.content_audit_events(actor_id, operation, entity_kind, course_id, passage_id,
        passage_version_id, placement_passage_id, exercise_id, exercise_version_id, revision, request_id)
    VALUES (author, 'CREATE', 'COURSE', course, NULL, NULL, NULL, NULL, NULL, 1, gen_random_uuid()),
           (author, 'CREATE', 'PASSAGE', NULL, passage, draft, NULL, NULL, NULL, 1, gen_random_uuid()),
           (author, 'SET_PLACEMENT', 'PLACEMENT', NULL, passage, NULL, passage, NULL, NULL, 1, gen_random_uuid()),
           (author, 'CREATE', 'EXERCISE', NULL, NULL, NULL, NULL, exercise, edition, 1, gen_random_uuid());
END;
$seed$;

BEGIN;
DO $verify$
DECLARE
    author uuid;
    passage uuid;
    passage_edition uuid;
    next_passage_edition uuid;
    exercise uuid;
    exercise_edition uuid;
    other_exercise uuid;
    other_exercise_edition uuid;
    operation uuid := gen_random_uuid();
    rollback_operation uuid := gen_random_uuid();
    fingerprint bytea := sha256(convert_to('fixture', 'UTF8'));
    committed_result jsonb;
BEGIN
    IF has_table_privilege('base_ielts_runtime', 'publication_fixture.receipts', 'INSERT')
        OR has_table_privilege('base_ielts_runtime', 'publication_fixture.receipts', 'SELECT')
        OR has_table_privilege('base_ielts_runtime', 'publication_fixture.receipt_members', 'INSERT')
        OR has_table_privilege('base_ielts_runtime', 'publication_fixture.receipt_members', 'SELECT') THEN
        RAISE EXCEPTION 'Runtime received direct receipt privileges';
    END IF;
    INSERT INTO identity.users (canonical_email, display_name)
        VALUES ('publication-' || gen_random_uuid() || '@fixture.invalid', 'Fixture') RETURNING id INTO author;
    INSERT INTO content_reading.passages (slug, author_id)
        VALUES ('m24-receipt-fixture', author) RETURNING id INTO passage;
    INSERT INTO content_reading.passage_versions (passage_id, version_no, title, visibility)
        VALUES (passage, 1, 'Fixture', 'PRIVATE') RETURNING id INTO passage_edition;
    BEGIN
        INSERT INTO publication_fixture.receipts
            (operation_id, actor_id, kind, passage_id, passage_version_id, encoder_version, intent_digest)
            VALUES (operation, author, 'PASSAGE', passage, passage_edition, 1, fingerprint);
        RAISE EXCEPTION 'Receipt accepted a draft Passage';
    EXCEPTION WHEN check_violation THEN NULL;
    END;

    UPDATE content_reading.passage_versions SET state = 'FROZEN', frozen_at = clock_timestamp() WHERE id = passage_edition;
    INSERT INTO content_reading.passage_versions (passage_id, version_no, title, visibility)
        VALUES (passage, 2, 'Successor', 'PRIVATE') RETURNING id INTO next_passage_edition;
    BEGIN
        UPDATE content_reading.passages SET current_version_id = next_passage_edition WHERE id = passage;
        RAISE EXCEPTION 'Pointer accepted a draft Passage';
    EXCEPTION WHEN check_violation THEN NULL;
    END;

    INSERT INTO content_reading.exercises (slug, passage_id, author_id)
        VALUES ('m24-exercise-fixture', passage, author) RETURNING id INTO exercise;
    INSERT INTO content_reading.exercise_versions
        (exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes)
        VALUES (exercise, passage, passage_edition, 1, 'Fixture', 'PRIVATE', '{LEARNING}')
        RETURNING id INTO exercise_edition;
    INSERT INTO publication_fixture.receipts
        (operation_id, actor_id, kind, passage_id, passage_version_id, encoder_version, intent_digest, member_count)
        VALUES (operation, author, 'PASSAGE', passage, passage_edition, 1, fingerprint, 1);
    BEGIN
        INSERT INTO publication_fixture.receipt_members VALUES (operation, passage_edition, exercise, exercise_edition);
        RAISE EXCEPTION 'Receipt member accepted a draft Exercise';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    UPDATE content_reading.exercise_versions SET state = 'FROZEN', frozen_at = clock_timestamp() WHERE id = exercise_edition;
    BEGIN
        INSERT INTO publication_fixture.receipt_members VALUES (operation, next_passage_edition, exercise, exercise_edition);
        RAISE EXCEPTION 'Receipt member accepted a different Passage edition';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    INSERT INTO publication_fixture.receipt_members VALUES (operation, passage_edition, exercise, exercise_edition);
    BEGIN
        INSERT INTO publication_fixture.receipts
            (operation_id, actor_id, kind, exercise_id, exercise_version_id, encoder_version, intent_digest)
            VALUES (operation, author, 'EXERCISE', exercise, exercise_edition, 1, fingerprint);
        RAISE EXCEPTION 'Global operation ID uniqueness was not enforced';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    BEGIN
        UPDATE publication_fixture.receipts SET encoder_version = 2 WHERE operation_id = operation;
        RAISE EXCEPTION 'Receipt accepted UPDATE';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        DELETE FROM publication_fixture.receipt_members WHERE operation_id = operation;
        RAISE EXCEPTION 'Receipt member accepted DELETE';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO publication_fixture.receipts
            (operation_id, actor_id, kind, exercise_id, exercise_version_id, encoder_version, intent_digest)
            VALUES (rollback_operation, author, 'EXERCISE', exercise, exercise_edition, 1, fingerprint);
        RAISE EXCEPTION 'Injected rollback' USING ERRCODE = 'P0002';
    EXCEPTION WHEN no_data_found THEN NULL;
    END;
    IF EXISTS (SELECT 1 FROM publication_fixture.receipts WHERE operation_id = rollback_operation)
        OR (SELECT count(*) FROM publication_fixture.receipts WHERE operation_id = operation) <> 1
        OR (SELECT count(*) FROM publication_fixture.receipt_members WHERE operation_id = operation) <> 1 THEN
        RAISE EXCEPTION 'Receipt rollback or successful publication failed';
    END IF;
    SET CONSTRAINTS ALL IMMEDIATE;
    UPDATE content_reading.passages SET current_version_id = passage_edition WHERE id = passage;
    committed_result := publication_fixture.receipt_result('PASSAGE', passage, operation, author);
    IF committed_result IS NULL OR committed_result->>'editionId' IS DISTINCT FROM passage_edition::text
        OR committed_result#>>'{bundle,0,editionId}' IS DISTINCT FROM exercise_edition::text
        OR committed_result - ARRAY['operationId','stableId','editionId','frozenAt','revision','bundle'] <> '{}'::jsonb
        OR publication_fixture.receipt_result('PASSAGE', passage, operation, gen_random_uuid()) IS NOT NULL
        OR publication_fixture.receipt_result('PASSAGE', gen_random_uuid(), operation, author) IS NOT NULL
        OR publication_fixture.receipt_result('PASSAGE', passage, gen_random_uuid(), author) IS NOT NULL THEN
        RAISE EXCEPTION 'Receipt result scope or field allowlist failed';
    END IF;
    UPDATE content_reading.passages SET current_version_id = NULL WHERE id = passage;
    IF publication_fixture.receipt_result('PASSAGE', passage, operation, author) IS DISTINCT FROM committed_result THEN
        RAISE EXCEPTION 'Historical receipt changed after pointer removal';
    END IF;
    IF publication_fixture.receipt_replay('PASSAGE', passage, operation, author, 1::smallint, fingerprint)
        IS DISTINCT FROM committed_result OR publication_fixture.receipt_replay('PASSAGE', passage, operation,
            gen_random_uuid(), 1::smallint, sha256(convert_to('changed', 'UTF8'))) IS NOT NULL THEN
        RAISE EXCEPTION 'Replay must return the original result only in the authorized scope';
    END IF;
    BEGIN
        PERFORM publication_fixture.receipt_replay('PASSAGE', passage, operation, author,
            1::smallint, sha256(convert_to('changed', 'UTF8')));
        RAISE EXCEPTION 'Visible changed intent did not conflict';
    EXCEPTION WHEN SQLSTATE 'RD012' THEN NULL;
    END;
    INSERT INTO content_reading.exercises (slug, passage_id, author_id)
        VALUES ('m24-exercise-other', passage, author) RETURNING id INTO other_exercise;
    INSERT INTO content_reading.exercise_versions
        (exercise_id, passage_id, passage_version_id, version_no, title, visibility, available_modes)
        VALUES (other_exercise, passage, passage_edition, 1, 'Other', 'PRIVATE', '{LEARNING}')
        RETURNING id INTO other_exercise_edition;
    UPDATE content_reading.exercise_versions SET state = 'FROZEN', frozen_at = clock_timestamp()
        WHERE id = other_exercise_edition;
    BEGIN
        INSERT INTO publication_fixture.receipt_members VALUES
            (operation, passage_edition, other_exercise, other_exercise_edition);
        RAISE EXCEPTION 'Receipt accepted an extra member';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO publication_fixture.receipts
            (operation_id, actor_id, kind, passage_id, passage_version_id, encoder_version, intent_digest, member_count)
            VALUES (gen_random_uuid(), author, 'PASSAGE', passage, passage_edition, 1, fingerprint, 1);
        RAISE EXCEPTION 'Receipt accepted an incomplete bundle';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    RAISE NOTICE 'M2.4 receipt storage verified exact frozen bundle, immutable membership, rollback and privilege denial';
END
$verify$;
ROLLBACK;

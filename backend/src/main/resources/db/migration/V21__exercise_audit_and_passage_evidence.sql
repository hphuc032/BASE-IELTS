-- Extend V17.3's append-only audit with the exact Exercise edition tuple.
ALTER TYPE content_catalog.catalog_entity ADD VALUE 'EXERCISE';

ALTER TABLE content_catalog.content_audit_events
    ADD COLUMN exercise_id uuid,
    ADD COLUMN exercise_version_id uuid,
    ADD CONSTRAINT exercise_audit_edition_fk FOREIGN KEY (exercise_id, exercise_version_id)
        REFERENCES content_reading.exercise_versions(exercise_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    DROP CONSTRAINT content_audit_target_ck,
    ADD CONSTRAINT content_audit_target_ck CHECK (
        (exercise_id IS NULL AND exercise_version_id IS NULL AND (
            (passage_id IS NULL AND passage_version_id IS NULL AND placement_passage_id IS NULL
             AND operation::text IN ('CREATE','EDIT','CHANGE_STATUS')
             AND ((entity_kind::text = 'COURSE' AND course_id IS NOT NULL AND level_id IS NULL AND lesson_id IS NULL)
               OR (entity_kind::text = 'LEVEL' AND course_id IS NULL AND level_id IS NOT NULL AND lesson_id IS NULL)
               OR (entity_kind::text = 'LESSON' AND course_id IS NULL AND level_id IS NULL AND lesson_id IS NOT NULL)))
            OR
            (course_id IS NULL AND level_id IS NULL AND lesson_id IS NULL AND passage_id IS NOT NULL
             AND ((entity_kind::text = 'PASSAGE' AND operation::text IN ('CREATE','CLONE','EDIT')
                   AND passage_version_id IS NOT NULL AND placement_passage_id IS NULL)
               OR (entity_kind::text = 'PLACEMENT' AND operation::text = 'SET_PLACEMENT'
                   AND passage_version_id IS NULL AND placement_passage_id IS NOT NULL
                   AND placement_passage_id = passage_id)))
        ))
        OR
        (entity_kind::text = 'EXERCISE' AND operation::text IN ('CREATE','CLONE','EDIT')
         AND exercise_id IS NOT NULL AND exercise_version_id IS NOT NULL
         AND course_id IS NULL AND level_id IS NULL AND lesson_id IS NULL
         AND passage_id IS NULL AND passage_version_id IS NULL AND placement_passage_id IS NULL)
    );

CREATE INDEX exercise_audit_root_idx ON content_catalog.content_audit_events
    (exercise_id, occurred_at, event_id) WHERE exercise_id IS NOT NULL;
CREATE INDEX exercise_audit_edition_idx ON content_catalog.content_audit_events
    (exercise_id, exercise_version_id) WHERE exercise_version_id IS NOT NULL;

-- Replace only the V17.3 helper body. Keep its signature, ownership and ACL.
CREATE OR REPLACE FUNCTION reading_staff.replace_paragraphs(edition uuid, paragraphs jsonb) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE affected bigint;
BEGIN
    -- mutate_passage holds the stable Passage lock before it calls this helper.
    IF EXISTS (
        SELECT 1
        FROM content_reading.paragraphs p
        WHERE p.passage_version_id = edition
          AND NOT EXISTS (
              SELECT 1 FROM jsonb_array_elements(paragraphs) retained
              WHERE (retained.value->>'paragraphId')::uuid = p.id
          )
          AND EXISTS (
              SELECT 1 FROM content_reading.evidence e
              WHERE e.passage_version_id = edition AND e.paragraph_id = p.id
          )
    ) THEN
        RAISE EXCEPTION 'Passage paragraph is referenced' USING ERRCODE = 'RD010';
    END IF;

    SET CONSTRAINTS content_reading.passage_paragraph_position_uk DEFERRED;
    WITH retained AS MATERIALIZED (
        SELECT (b.value->>'paragraphId')::uuid AS id, x.value->>'language' AS language
        FROM jsonb_array_elements(paragraphs) b
        CROSS JOIN LATERAL jsonb_array_elements(coalesce(b.value->'translations', '[]'::jsonb)) x
    )
    DELETE FROM content_reading.translations t USING content_reading.paragraphs p
        WHERE p.passage_version_id = edition AND t.paragraph_id = p.id
          AND NOT EXISTS (SELECT 1 FROM retained r WHERE r.id = p.id AND r.language = t.language);
    DELETE FROM content_reading.paragraphs p WHERE p.passage_version_id = edition AND NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(paragraphs) b WHERE (b.value->>'paragraphId')::uuid = p.id
    );
    INSERT INTO content_reading.paragraphs AS stored (id, passage_version_id, position, heading, body)
        SELECT (value->>'paragraphId')::uuid, edition, ordinality::integer, value->>'heading', value->>'content'
        FROM jsonb_array_elements(paragraphs) WITH ORDINALITY
        ON CONFLICT (id) DO UPDATE SET position = excluded.position, heading = excluded.heading, body = excluded.body
        WHERE stored.passage_version_id = edition;
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected <> jsonb_array_length(paragraphs) THEN
        RAISE EXCEPTION 'Passage paragraph unavailable' USING ERRCODE = 'RD003';
    END IF;
    INSERT INTO content_reading.translations AS stored (paragraph_id, language, text)
        SELECT (b.value->>'paragraphId')::uuid, x.value->>'language', x.value->>'text'
        FROM jsonb_array_elements(paragraphs) b
        CROSS JOIN LATERAL jsonb_array_elements(coalesce(b.value->'translations', '[]'::jsonb)) x
        ON CONFLICT (paragraph_id, language) DO UPDATE SET text = excluded.text
        WHERE stored.text IS DISTINCT FROM excluded.text;
    SET CONSTRAINTS content_reading.passage_paragraph_position_uk IMMEDIATE;
END;
$$;

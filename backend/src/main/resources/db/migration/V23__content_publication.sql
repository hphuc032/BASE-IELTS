-- PO-20. Private publication receipts, linked audit and scoped staff routines.
-- Runtime role provisioning and routine ownership transfer remain G02-gated.
CREATE SCHEMA content_publication;
REVOKE ALL ON SCHEMA content_publication FROM PUBLIC;

CREATE FUNCTION content_publication.intent_v1(
    kind text, root_id uuid, edition_id uuid, expected_revision bigint,
    expected_pointer uuid, authoritative_title text, bundle jsonb
) RETURNS bytea
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    title text;
    members text;
    member_count integer;
    unique_count integer;
BEGIN
    IF kind IS NULL OR kind NOT IN ('PASSAGE', 'EXERCISE')
       OR root_id IS NULL OR edition_id IS NULL OR expected_revision IS NULL OR expected_revision < 0
       OR authoritative_title IS NULL OR jsonb_typeof(bundle) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Invalid publication intent' USING ERRCODE = '22023';
    END IF;
    IF kind = 'EXERCISE' AND jsonb_array_length(bundle) <> 0 THEN
        RAISE EXCEPTION 'Exercise publication cannot contain a bundle' USING ERRCODE = '22023';
    END IF;
    IF EXISTS (
        SELECT 1 FROM jsonb_array_elements(bundle) AS member(item)
        WHERE jsonb_typeof(item) IS DISTINCT FROM 'object'
           OR item - ARRAY['stableId','editionId','expectedRevision'] <> '{}'::jsonb
           OR jsonb_typeof(item->'stableId') IS DISTINCT FROM 'string'
           OR jsonb_typeof(item->'editionId') IS DISTINCT FROM 'string'
           OR jsonb_typeof(item->'expectedRevision') IS DISTINCT FROM 'number'
           OR item->>'stableId' !~ '^[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}$'
           OR item->>'editionId' !~ '^[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}$'
           OR item->>'expectedRevision' !~ '^[0-9]+$'
    ) THEN
        RAISE EXCEPTION 'Invalid publication bundle member' USING ERRCODE = '22023';
    END IF;

    SELECT count(*), count(DISTINCT stable_id),
           coalesce(string_agg(stable_id::text || '/' || member_edition::text || '/' || revision::text || chr(10),
                               '' ORDER BY stable_id), '')
      INTO member_count, unique_count, members
      FROM (
        SELECT (item->>'stableId')::uuid AS stable_id,
               (item->>'editionId')::uuid AS member_edition,
               (item->>'expectedRevision')::bigint AS revision
        FROM jsonb_array_elements(bundle) AS member(item)
      ) AS ordered_members;

    IF member_count <> unique_count THEN
        RAISE EXCEPTION 'Duplicate publication bundle member' USING ERRCODE = '22023';
    END IF;

    title := normalize(authoritative_title, NFC);
    RETURN convert_to(
        'base-ielts-publication-v1' || chr(10) || kind || chr(10) || root_id::text || chr(10)
        || edition_id::text || chr(10) || expected_revision::text || chr(10)
        || coalesce(expected_pointer::text, '-') || chr(10)
        || octet_length(convert_to(title, 'UTF8'))::text || ':' || title || chr(10)
        || member_count::text || chr(10) || members, 'UTF8');
END
$$;

REVOKE ALL ON FUNCTION content_publication.intent_v1(text, uuid, uuid, bigint, uuid, text, jsonb) FROM PUBLIC;

CREATE TABLE content_publication.receipts (
    operation_id uuid PRIMARY KEY,
    actor_id uuid NOT NULL REFERENCES identity.users (id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    kind text NOT NULL CHECK (kind IN ('PASSAGE', 'EXERCISE')),
    passage_id uuid,
    passage_version_id uuid,
    exercise_id uuid,
    exercise_version_id uuid,
    encoder_version smallint NOT NULL CHECK (encoder_version > 0),
    intent_digest bytea NOT NULL CHECK (octet_length(intent_digest) = 32),
    member_count integer NOT NULL DEFAULT 0 CHECK (member_count BETWEEN 0 AND 4),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (operation_id, passage_version_id),
    FOREIGN KEY (passage_id, passage_version_id) REFERENCES content_reading.passage_versions (passage_id, id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (exercise_id, exercise_version_id) REFERENCES content_reading.exercise_versions (exercise_id, id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CHECK (
        (kind = 'PASSAGE' AND passage_id IS NOT NULL AND passage_version_id IS NOT NULL
            AND exercise_id IS NULL AND exercise_version_id IS NULL)
        OR (kind = 'EXERCISE' AND exercise_id IS NOT NULL AND exercise_version_id IS NOT NULL
            AND passage_id IS NULL AND passage_version_id IS NULL AND member_count = 0)
    )
);

CREATE TABLE content_publication.receipt_members (
    operation_id uuid NOT NULL,
    passage_version_id uuid NOT NULL,
    exercise_id uuid NOT NULL,
    exercise_version_id uuid NOT NULL,
    PRIMARY KEY (operation_id, exercise_id),
    FOREIGN KEY (operation_id, passage_version_id) REFERENCES content_publication.receipts (operation_id, passage_version_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (exercise_id, exercise_version_id) REFERENCES content_reading.exercise_versions (exercise_id, id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (exercise_version_id, passage_version_id) REFERENCES content_reading.exercise_versions (id, passage_version_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE FUNCTION content_publication.immutable_receipt() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    RAISE EXCEPTION 'Publication receipts are append-only' USING ERRCODE = '23514';
END
$guard$;

CREATE FUNCTION content_publication.require_frozen_receipt_edition() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    IF TG_TABLE_NAME = 'receipts' THEN
        IF NEW.passage_id IS NOT NULL THEN
            IF NOT EXISTS (
                SELECT 1 FROM content_reading.passage_versions
                WHERE id = NEW.passage_version_id AND passage_id = NEW.passage_id AND state = 'FROZEN'
            ) THEN
                RAISE EXCEPTION 'Receipt requires a frozen Passage edition' USING ERRCODE = '23514';
            END IF;
            RETURN NEW;
        END IF;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM content_reading.exercise_versions
        WHERE id = NEW.exercise_version_id AND exercise_id = NEW.exercise_id AND state = 'FROZEN'
    ) THEN
        RAISE EXCEPTION 'Receipt requires a frozen Exercise edition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$guard$;

CREATE FUNCTION content_publication.require_complete_receipt() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM content_publication.receipts AS receipt
        WHERE receipt.operation_id = NEW.operation_id
          AND receipt.member_count = (
              SELECT count(*) FROM content_publication.receipt_members AS member
              WHERE member.operation_id = receipt.operation_id
          )
    ) THEN
        RAISE EXCEPTION 'Publication receipt membership is incomplete or has changed' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END
$guard$;

CREATE TRIGGER immutable_receipt BEFORE UPDATE OR DELETE ON content_publication.receipts
    FOR EACH ROW EXECUTE FUNCTION content_publication.immutable_receipt();
CREATE TRIGGER immutable_receipt_member BEFORE UPDATE OR DELETE ON content_publication.receipt_members
    FOR EACH ROW EXECUTE FUNCTION content_publication.immutable_receipt();
CREATE TRIGGER receipt_frozen_edition BEFORE INSERT ON content_publication.receipts
    FOR EACH ROW EXECUTE FUNCTION content_publication.require_frozen_receipt_edition();
CREATE TRIGGER receipt_member_frozen_edition BEFORE INSERT ON content_publication.receipt_members
    FOR EACH ROW EXECUTE FUNCTION content_publication.require_frozen_receipt_edition();
CREATE CONSTRAINT TRIGGER receipt_complete AFTER INSERT ON content_publication.receipts
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION content_publication.require_complete_receipt();
CREATE CONSTRAINT TRIGGER receipt_members_complete AFTER INSERT ON content_publication.receipt_members
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION content_publication.require_complete_receipt();

-- Internal projection. Its caller must authorize the reader and hold the account fence.
CREATE FUNCTION content_publication.receipt_result(
    requested_kind text, requested_root uuid, requested_operation uuid, requesting_actor uuid
) RETURNS jsonb
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $result$
    WITH exact_receipt AS (
        SELECT receipt.operation_id, coalesce(receipt.passage_id, receipt.exercise_id) AS stable_id,
            coalesce(p.id, e.id) AS edition_id, coalesce(p.frozen_at, e.frozen_at) AS frozen_at,
            coalesce(p.revision, e.revision) AS revision, receipt.member_count
        FROM content_publication.receipts AS receipt
        LEFT JOIN content_reading.passage_versions AS p
            ON (p.passage_id, p.id) = (receipt.passage_id, receipt.passage_version_id)
        LEFT JOIN content_reading.exercise_versions AS e
            ON (e.exercise_id, e.id) = (receipt.exercise_id, receipt.exercise_version_id)
        WHERE receipt.operation_id = requested_operation AND receipt.actor_id = requesting_actor
            AND receipt.kind = requested_kind
            AND coalesce(receipt.passage_id, receipt.exercise_id) = requested_root
    )
    SELECT jsonb_build_object('operationId', receipt.operation_id, 'stableId', receipt.stable_id,
               'editionId', receipt.edition_id, 'frozenAt', receipt.frozen_at, 'revision', receipt.revision)
        || CASE WHEN receipt.member_count > 0 THEN jsonb_build_object('bundle', (
            SELECT jsonb_agg(jsonb_build_object('stableId', member.exercise_id, 'editionId', v.id,
                   'frozenAt', v.frozen_at, 'revision', v.revision) ORDER BY member.exercise_id)
            FROM content_publication.receipt_members AS member
            JOIN content_reading.exercise_versions AS v
              ON (v.exercise_id, v.id) = (member.exercise_id, member.exercise_version_id)
            WHERE member.operation_id = receipt.operation_id
        )) ELSE '{}'::jsonb END
    FROM exact_receipt AS receipt
$result$;

CREATE FUNCTION content_publication.receipt_replay(
    requested_kind text, requested_root uuid, requested_operation uuid, requesting_actor uuid,
    requested_encoder_version smallint, requested_digest bytea
) RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = pg_catalog, pg_temp AS $replay$
DECLARE
    stored_version smallint;
    stored_digest bytea;
BEGIN
    SELECT receipt.encoder_version, receipt.intent_digest INTO stored_version, stored_digest
    FROM content_publication.receipts AS receipt
    WHERE receipt.operation_id = requested_operation AND receipt.actor_id = requesting_actor
      AND receipt.kind = requested_kind
      AND coalesce(receipt.passage_id, receipt.exercise_id) = requested_root;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    IF stored_version IS DISTINCT FROM requested_encoder_version
       OR stored_digest IS DISTINCT FROM requested_digest THEN
        RAISE EXCEPTION 'Publication operation conflict' USING ERRCODE = 'RD012';
    END IF;
    RETURN content_publication.receipt_result(requested_kind, requested_root, requested_operation, requesting_actor);
END
$replay$;

REVOKE ALL ON content_publication.receipts, content_publication.receipt_members FROM PUBLIC;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA content_publication FROM PUBLIC;

ALTER TYPE content_catalog.catalog_action ADD VALUE 'PUBLISH';
ALTER TYPE content_catalog.catalog_action ADD VALUE 'WITHDRAW';
ALTER TYPE content_catalog.catalog_action ADD VALUE 'ARCHIVE';

CREATE SCHEMA content_publisher;
CREATE SCHEMA publication_staff;
REVOKE ALL ON SCHEMA content_publisher, publication_staff FROM PUBLIC;

ALTER TABLE content_catalog.content_audit_events
    ADD COLUMN publication_operation_id uuid UNIQUE
        REFERENCES content_publication.receipts(operation_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    ADD CONSTRAINT publication_exercise_audit_root_fk FOREIGN KEY (exercise_id)
        REFERENCES content_reading.exercises(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    DROP CONSTRAINT content_audit_target_ck,
    ADD CONSTRAINT content_audit_target_ck CHECK (
        (publication_operation_id IS NULL AND (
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
        ))
        OR
        (course_id IS NULL AND level_id IS NULL AND lesson_id IS NULL AND placement_passage_id IS NULL
         AND ((operation::text = 'PUBLISH' AND publication_operation_id IS NOT NULL)
              OR (operation::text IN ('WITHDRAW', 'ARCHIVE') AND publication_operation_id IS NULL))
         AND ((entity_kind::text = 'PASSAGE' AND passage_id IS NOT NULL
                 AND exercise_id IS NULL AND exercise_version_id IS NULL
                 AND (operation::text <> 'PUBLISH' OR passage_version_id IS NOT NULL))
              OR (entity_kind::text = 'EXERCISE' AND exercise_id IS NOT NULL
                 AND passage_id IS NULL AND passage_version_id IS NULL
                 AND (operation::text <> 'PUBLISH' OR exercise_version_id IS NOT NULL))))
    );

CREATE FUNCTION content_publication.require_audit_receipt_link() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF NEW.publication_operation_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM content_publication.receipts AS receipt
        WHERE receipt.operation_id = NEW.publication_operation_id
          AND NEW.request_id = receipt.operation_id
          AND NEW.actor_id = receipt.actor_id
          AND NEW.entity_kind::text = receipt.kind
          AND NEW.passage_id IS NOT DISTINCT FROM receipt.passage_id
          AND NEW.passage_version_id IS NOT DISTINCT FROM receipt.passage_version_id
          AND NEW.exercise_id IS NOT DISTINCT FROM receipt.exercise_id
          AND NEW.exercise_version_id IS NOT DISTINCT FROM receipt.exercise_version_id
    ) THEN
        RAISE EXCEPTION 'Publication audit receipt mismatch' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER publication_audit_link_guard BEFORE INSERT ON content_catalog.content_audit_events
    FOR EACH ROW EXECUTE FUNCTION content_publication.require_audit_receipt_link();

CREATE FUNCTION content_publication.require_receipt_audit() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM content_catalog.content_audit_events
        WHERE publication_operation_id = NEW.operation_id
    ) THEN
        RAISE EXCEPTION 'Publication receipt requires linked audit' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER receipt_audit_complete AFTER INSERT ON content_publication.receipts
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION content_publication.require_receipt_audit();

CREATE FUNCTION content_publisher.require_writer(actor uuid, security_revision bigint) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF session_user <> 'content_publisher_writer' OR current_user <> 'content_publication_writer_owner' THEN
        RAISE EXCEPTION 'Publication role denied' USING ERRCODE = 'RD002';
    END IF;
    IF NOT coalesce(account_fence_routines."lockAndCheckActor"(actor, security_revision), false) THEN
        RAISE EXCEPTION 'Publication session inactive' USING ERRCODE = 'RD008';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM identity.user_roles AS ur JOIN identity.roles AS r ON r.id = ur.role_id
        WHERE ur.user_id = actor AND r.code = 'ADMIN'
    ) OR NOT EXISTS (
        SELECT 1 FROM content_catalog.content_capability_grants AS g
        WHERE g.grantee_id = actor AND g.scope = 'GLOBAL' AND g.revoked_at IS NULL
          AND g.capability = 'CONTENT_PUBLISH'
    ) THEN
        RAISE EXCEPTION 'Publication capability denied' USING ERRCODE = 'RD002';
    END IF;
END;
$$;

CREATE FUNCTION content_publisher.check_writer(actor uuid, security_revision bigint) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM content_publisher.require_writer(actor, security_revision);
    RETURN true;
END;
$$;

CREATE FUNCTION publication_staff.check_reader(actor uuid, security_revision bigint) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF current_user <> 'content_publication_reader_owner' OR session_user <> 'content_staff_reader' THEN
        RAISE EXCEPTION 'Publication role denied' USING ERRCODE = 'RD002';
    END IF;
    RETURN reading_staff.check_reader(actor, security_revision);
END;
$$;

CREATE FUNCTION content_publication.intent_digest(
    kind text, root uuid, edition uuid, expected_revision bigint, bundle jsonb, authoritative_title text
) RETURNS bytea
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF expected_revision IS NULL THEN
        RAISE EXCEPTION 'Publication revision required' USING ERRCODE = 'RD005';
    ELSIF expected_revision <= 0 THEN
        RAISE EXCEPTION 'Invalid publication revision' USING ERRCODE = 'RD007';
    END IF;
    IF jsonb_typeof(bundle) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    -- Reject a fifth member before inspecting member fields or taking any content-root locks.
    IF jsonb_array_length(bundle) > 4 OR octet_length(bundle::text) > 786432 THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    RETURN sha256(content_publication.intent_v1(kind, root, edition, expected_revision, NULL, authoritative_title, bundle));
EXCEPTION WHEN invalid_parameter_value OR numeric_value_out_of_range OR invalid_text_representation THEN
    RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
END;
$$;

CREATE FUNCTION content_publication.title_for_intent(kind text, root uuid, edition uuid) RETURNS text
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp AS $$
    SELECT title FROM content_reading.passage_versions
    WHERE kind = 'PASSAGE' AND (passage_id, id) = (root, edition)
    UNION ALL
    SELECT title FROM content_reading.exercise_versions
    WHERE kind = 'EXERCISE' AND (exercise_id, id) = (root, edition)
$$;

CREATE FUNCTION content_publication.bundle_members(bundle jsonb)
RETURNS TABLE(root uuid, edition uuid, revision bigint)
LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
    SELECT (entry->>'stableId')::uuid, (entry->>'editionId')::uuid, (entry->>'expectedRevision')::bigint
    FROM jsonb_array_elements(bundle) AS member(entry)
$$;

CREATE FUNCTION content_publication.bundle_in_scope(passage_root uuid, bundle jsonb) RETURNS boolean
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp AS $bundle_scope$
    SELECT NOT EXISTS (
        SELECT 1 FROM content_publication.bundle_members(bundle) AS m
        WHERE NOT EXISTS (
            SELECT 1 FROM content_reading.exercises AS e
            JOIN content_reading.exercise_versions AS v ON v.exercise_id = e.id
            WHERE e.id = m.root AND e.passage_id = passage_root AND v.id = m.edition
        )
    )
$bundle_scope$;

CREATE FUNCTION content_publisher.validate_passage(edition uuid) RETURNS bigint
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    version_row record;
    paragraphs jsonb;
    graph_bytes bigint;
BEGIN
    SELECT title, summary, instructions, topic_id, visibility INTO STRICT version_row
    FROM content_reading.passage_versions WHERE id = edition;
    -- Probe one row across each accepted authoring cardinality before aggregating content.
    IF EXISTS (
        SELECT 1 FROM content_reading.paragraphs WHERE passage_version_id = edition OFFSET 32 LIMIT 1
    ) OR EXISTS (
        SELECT 1 FROM content_reading.paragraphs AS paragraph
        WHERE paragraph.passage_version_id = edition AND EXISTS (
            SELECT 1 FROM content_reading.translations
            WHERE paragraph_id = paragraph.id OFFSET 2 LIMIT 1
        )
    ) THEN
        RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
    END IF;
    IF NOT reading_staff.valid_text(to_jsonb(version_row.title), 160, true, false)
       OR NOT reading_staff.valid_text(to_jsonb(version_row.summary), 1000, false, true)
       OR NOT reading_staff.valid_text(to_jsonb(version_row.instructions), 2000, false, true)
       OR EXISTS (
           SELECT 1 FROM (
               SELECT position, row_number() OVER (ORDER BY position) AS required_position
               FROM content_reading.paragraphs WHERE passage_version_id = edition
           ) AS ordered WHERE position <> required_position
       ) THEN
        RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
    END IF;
    SELECT coalesce(jsonb_agg(jsonb_build_object('paragraphId', paragraph.id,
        'heading', paragraph.heading, 'content', paragraph.body, 'translations', coalesce(translation.items, '[]'::jsonb))
        ORDER BY paragraph.position), '[]'::jsonb)
    INTO paragraphs
    FROM content_reading.paragraphs AS paragraph
    CROSS JOIN LATERAL (
        SELECT jsonb_agg(jsonb_build_object('language', t.language, 'text', t.text) ORDER BY t.language) AS items
        FROM content_reading.translations AS t WHERE t.paragraph_id = paragraph.id
    ) AS translation
    WHERE paragraph.passage_version_id = edition;
    graph_bytes := exercise_staff.compact_size(jsonb_build_object(
        'title', version_row.title, 'summary', version_row.summary, 'instructions', version_row.instructions,
        'topicId', version_row.topic_id, 'visibility', version_row.visibility, 'paragraphs', paragraphs));
    IF jsonb_array_length(paragraphs) = 0 OR NOT reading_staff.valid_paragraphs(paragraphs)
       OR graph_bytes > 524288 THEN
        RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
    END IF;
    RETURN graph_bytes;
END;
$$;

CREATE FUNCTION content_publisher.validate_exercise(edition uuid, bundled_passage uuid) RETURNS bigint
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    version_row record;
    graph jsonb;
    graph_bytes bigint;
BEGIN
    SELECT title, summary, visibility, available_modes, exam_duration_seconds, passage_version_id INTO STRICT version_row
    FROM content_reading.exercise_versions WHERE id = edition;
    IF version_row.available_modes NOT IN ('{LEARNING}'::content_reading.exercise_mode[],
        '{EXAM}'::content_reading.exercise_mode[], '{LEARNING,EXAM}'::content_reading.exercise_mode[]) THEN
        RAISE EXCEPTION 'INVALID_AVAILABLE_MODES' USING ERRCODE = 'RD016';
    END IF;
    IF ('EXAM' = ANY(version_row.available_modes)
        AND (version_row.exam_duration_seconds IS NULL OR version_row.exam_duration_seconds NOT BETWEEN 1 AND 86400))
       OR (NOT ('EXAM' = ANY(version_row.available_modes)) AND version_row.exam_duration_seconds IS NOT NULL) THEN
        RAISE EXCEPTION 'INVALID_EXAM_DURATION' USING ERRCODE = 'RD017';
    END IF;
    IF (bundled_passage IS NOT NULL AND version_row.passage_version_id <> bundled_passage)
       OR (bundled_passage IS NULL AND NOT EXISTS (
            SELECT 1 FROM content_reading.passage_versions
            WHERE id = version_row.passage_version_id AND state = 'FROZEN'
       )) THEN
        RAISE EXCEPTION 'PASSAGE_EDITION_NOT_FROZEN' USING ERRCODE = 'RD020';
    END IF;
    IF EXISTS (
        SELECT 1 FROM content_reading.evidence AS e
        LEFT JOIN content_reading.paragraphs AS p ON (p.passage_version_id, p.id) = (e.passage_version_id, e.paragraph_id)
        WHERE e.exercise_version_id = edition
          AND (e.passage_version_id <> version_row.passage_version_id OR p.id IS NULL)
    ) THEN
        RAISE EXCEPTION 'INVALID_EVIDENCE' USING ERRCODE = 'RD018';
    END IF;
    IF EXISTS (
        SELECT 1 FROM content_reading.questions AS q
        LEFT JOIN content_reading.explanations AS x ON x.question_id = q.id
        WHERE q.exercise_version_id = edition AND x.question_id IS NULL
    ) THEN
        RAISE EXCEPTION 'EXPLANATION_REQUIRED' USING ERRCODE = 'RD019';
    END IF;
    IF EXISTS (
        SELECT 1 FROM content_reading.questions AS q
        LEFT JOIN content_reading.marking AS m ON m.question_id = q.id
        WHERE q.exercise_version_id = edition AND m.question_id IS NULL
    ) OR EXISTS (
        SELECT 1 FROM content_reading.question_groups AS g
        WHERE g.exercise_version_id = edition AND NOT EXISTS (
            SELECT 1 FROM content_reading.questions WHERE group_id = g.id
        )
    ) OR EXISTS (
        SELECT 1 FROM (
            SELECT position, row_number() OVER (ORDER BY position) AS required_position
            FROM content_reading.question_groups WHERE exercise_version_id = edition
            UNION ALL
            SELECT position, row_number() OVER (PARTITION BY group_id ORDER BY position)
            FROM content_reading.questions WHERE exercise_version_id = edition
            UNION ALL
            SELECT o.position, row_number() OVER (PARTITION BY o.question_id ORDER BY o.position)
            FROM content_reading.options AS o
            JOIN content_reading.questions AS q ON q.id = o.question_id WHERE q.exercise_version_id = edition
        ) AS ordered WHERE position <> required_position
    ) THEN
        RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
    END IF;
    graph := exercise_staff.draft_graph(edition, false);
    graph_bytes := exercise_staff.compact_size(jsonb_strip_nulls(jsonb_build_object(
        'title', version_row.title, 'summary', version_row.summary, 'visibility', version_row.visibility,
        'passageVersionId', version_row.passage_version_id, 'availableModes', version_row.available_modes,
        'examDurationSeconds', version_row.exam_duration_seconds, 'groups', graph)));
    IF jsonb_array_length(graph) = 0 OR NOT exercise_staff.valid_graph(graph)
       OR NOT exercise_staff.valid_text(to_jsonb(version_row.title), 160, true, false)
       OR NOT exercise_staff.valid_text(to_jsonb(version_row.summary), 1000, false, true)
       OR graph_bytes > 524288 THEN
        RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
    END IF;
    RETURN graph_bytes;
END;
$$;

CREATE FUNCTION content_publisher.publish(
    kind text, root uuid, edition uuid, expected_revision bigint, operation uuid, bundle jsonb,
    actor uuid, security_revision bigint
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $publish$
DECLARE
    passage_root uuid;
    root_archived timestamptz;
    passage_archived timestamptz;
    selected_revision bigint;
    selected_state content_reading.version_state;
    selected_title text;
    member_row record;
    member_state record;
    digest bytea;
    existing_result jsonb;
    frozen_at_value timestamptz;
    bundle_bytes bigint;
BEGIN
    PERFORM content_publisher.require_writer(actor, security_revision);
    IF operation IS NULL THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    PERFORM content_publication.intent_digest(kind, root, edition, 1, bundle, '');
    IF EXISTS (SELECT 1 FROM content_publication.bundle_members(bundle) AS m WHERE m.revision < 1) THEN
        RAISE EXCEPTION 'Invalid publication revision' USING ERRCODE = 'RD007';
    END IF;

    IF kind = 'PASSAGE' THEN
        passage_root := root;
    ELSE
        SELECT e.passage_id INTO passage_root FROM content_reading.exercises AS e WHERE e.id = root;
    END IF;
    SELECT p.archived_at INTO passage_archived FROM content_reading.passages AS p
    WHERE p.id = passage_root FOR NO KEY UPDATE OF p;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    END IF;

    IF kind = 'EXERCISE' THEN
        SELECT e.archived_at INTO root_archived FROM content_reading.exercises AS e
        WHERE e.id = root AND e.passage_id = passage_root FOR NO KEY UPDATE OF e;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
        END IF;
    ELSE
        root_archived := passage_archived;
        PERFORM e.id FROM content_reading.exercises AS e
        JOIN content_publication.bundle_members(bundle) AS m ON m.root = e.id
        WHERE e.passage_id = passage_root ORDER BY e.id FOR NO KEY UPDATE OF e;
    END IF;

    selected_title := content_publication.title_for_intent(kind, root, edition);
    IF selected_title IS NULL OR NOT content_publication.bundle_in_scope(passage_root, bundle) THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    END IF;
    existing_result := content_publication.receipt_result(kind, root, operation, actor);
    IF existing_result IS NOT NULL THEN
        digest := content_publication.intent_digest(kind, root, edition, expected_revision, bundle, selected_title);
        RETURN content_publication.receipt_replay(kind, root, operation, actor, 1::smallint, digest);
    END IF;
    IF EXISTS (SELECT 1 FROM content_publication.receipts AS r WHERE r.operation_id = operation) THEN
        RAISE EXCEPTION 'Publication outcome must be resolved' USING ERRCODE = 'RD015';
    END IF;
    IF root_archived IS NOT NULL OR passage_archived IS NOT NULL THEN
        RAISE EXCEPTION 'INVALID_PUBLISH_STATE' USING ERRCODE = 'RD014';
    END IF;

    IF kind = 'PASSAGE' THEN
        SELECT v.state, v.revision INTO selected_state, selected_revision
        FROM content_reading.passage_versions AS v WHERE (v.passage_id, v.id) = (root, edition);
    ELSE
        SELECT v.state, v.revision INTO selected_state, selected_revision
        FROM content_reading.exercise_versions AS v WHERE (v.exercise_id, v.id) = (root, edition);
    END IF;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    ELSIF selected_state <> 'DRAFT' THEN
        RAISE EXCEPTION 'INVALID_PUBLISH_STATE' USING ERRCODE = 'RD014';
    ELSIF expected_revision IS NULL THEN
        RAISE EXCEPTION 'Publication revision required' USING ERRCODE = 'RD005';
    ELSIF expected_revision <= 0 THEN
        RAISE EXCEPTION 'Invalid publication revision' USING ERRCODE = 'RD007';
    ELSIF selected_revision <> expected_revision THEN
        RAISE EXCEPTION 'Stale publication revision' USING ERRCODE = 'RD006';
    END IF;

    IF kind = 'PASSAGE' THEN
        bundle_bytes := content_publisher.validate_passage(edition);
        FOR member_row IN SELECT * FROM content_publication.bundle_members(bundle) AS m ORDER BY m.root LOOP
            SELECT e.archived_at, v.passage_version_id, v.state, v.revision INTO member_state
            FROM content_reading.exercises AS e JOIN content_reading.exercise_versions AS v ON v.exercise_id = e.id
            WHERE e.id = member_row.root AND e.passage_id = passage_root AND v.id = member_row.edition;
            IF NOT FOUND THEN
                RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
            ELSIF member_state.archived_at IS NOT NULL OR member_state.state <> 'DRAFT' THEN
                RAISE EXCEPTION 'INVALID_PUBLISH_STATE' USING ERRCODE = 'RD014';
            ELSIF member_state.revision <> member_row.revision THEN
                RAISE EXCEPTION 'Stale publication revision' USING ERRCODE = 'RD006';
            END IF;
            bundle_bytes := bundle_bytes + content_publisher.validate_exercise(member_row.edition, edition);
            IF bundle_bytes > 2097152 THEN
                RAISE EXCEPTION 'INVALID_GRAPH' USING ERRCODE = 'RD021';
            END IF;
        END LOOP;
    ELSE
        PERFORM content_publisher.validate_exercise(edition, NULL);
    END IF;

    digest := content_publication.intent_digest(kind, root, edition, expected_revision, bundle, selected_title);
    frozen_at_value := clock_timestamp();
    IF kind = 'PASSAGE' THEN
        UPDATE content_reading.passage_versions AS v
        SET state = 'FROZEN', frozen_at = frozen_at_value WHERE v.id = edition;
        FOR member_row IN SELECT * FROM content_publication.bundle_members(bundle) AS m ORDER BY m.root LOOP
            UPDATE content_reading.exercise_versions AS v
            SET state = 'FROZEN', frozen_at = frozen_at_value WHERE v.id = member_row.edition;
        END LOOP;
        UPDATE content_reading.passages AS p SET current_version_id = edition WHERE p.id = root;
        FOR member_row IN SELECT * FROM content_publication.bundle_members(bundle) AS m ORDER BY m.root LOOP
            UPDATE content_reading.exercises AS e SET current_version_id = member_row.edition WHERE e.id = member_row.root;
        END LOOP;
    ELSE
        UPDATE content_reading.exercise_versions AS v
        SET state = 'FROZEN', frozen_at = frozen_at_value WHERE v.id = edition;
        UPDATE content_reading.exercises AS e SET current_version_id = edition WHERE e.id = root;
    END IF;

    INSERT INTO content_publication.receipts(operation_id, actor_id, kind, passage_id, passage_version_id,
        exercise_id, exercise_version_id, encoder_version, intent_digest, member_count)
    VALUES (operation, actor, kind, CASE kind WHEN 'PASSAGE' THEN root END, CASE kind WHEN 'PASSAGE' THEN edition END,
        CASE kind WHEN 'EXERCISE' THEN root END, CASE kind WHEN 'EXERCISE' THEN edition END,
        1, digest, jsonb_array_length(bundle))
    ON CONFLICT (operation_id) DO NOTHING;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Publication outcome must be resolved' USING ERRCODE = 'RD015';
    END IF;
    INSERT INTO content_publication.receipt_members(operation_id, passage_version_id, exercise_id, exercise_version_id)
    SELECT publish.operation, publish.edition, m.root, m.edition
    FROM content_publication.bundle_members(bundle) AS m ORDER BY m.root;

    INSERT INTO content_catalog.content_audit_events(actor_id, operation, entity_kind, passage_id, passage_version_id,
        exercise_id, exercise_version_id, revision, request_id, publication_operation_id)
    VALUES (actor, 'PUBLISH', kind::content_catalog.catalog_entity, CASE kind WHEN 'PASSAGE' THEN root END,
        CASE kind WHEN 'PASSAGE' THEN edition END, CASE kind WHEN 'EXERCISE' THEN root END,
        CASE kind WHEN 'EXERCISE' THEN edition END, selected_revision, operation, operation);

    SET CONSTRAINTS content_publication.receipt_complete, content_publication.receipt_members_complete,
        content_publication.receipt_audit_complete IMMEDIATE;
    SET CONSTRAINTS content_publication.receipt_complete, content_publication.receipt_members_complete,
        content_publication.receipt_audit_complete DEFERRED;
    RETURN content_publication.receipt_result(kind, root, operation, actor);
END;
$publish$;

CREATE FUNCTION content_publisher.set_withdrawal(
    kind text, root uuid, expected_current uuid, actor uuid, security_revision bigint, archive_root boolean
) RETURNS void LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $withdraw$
DECLARE
    passage_root uuid;
    old_current uuid;
    archived timestamptz;
    old_revision bigint;
BEGIN
    PERFORM content_publisher.require_writer(actor, security_revision);
    IF kind IS NULL OR kind NOT IN ('PASSAGE', 'EXERCISE') OR root IS NULL THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    IF kind = 'PASSAGE' THEN
        passage_root := root;
    ELSE
        SELECT e.passage_id INTO passage_root FROM content_reading.exercises AS e WHERE e.id = root;
    END IF;
    SELECT p.current_version_id, p.archived_at INTO old_current, archived
    FROM content_reading.passages AS p WHERE p.id = passage_root FOR NO KEY UPDATE OF p;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    END IF;
    IF kind = 'EXERCISE' THEN
        SELECT e.current_version_id, e.archived_at INTO old_current, archived
        FROM content_reading.exercises AS e WHERE e.id = root AND e.passage_id = passage_root FOR NO KEY UPDATE OF e;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
        END IF;
    END IF;
    IF old_current IS DISTINCT FROM expected_current THEN
        RAISE EXCEPTION 'Stale publication pointer' USING ERRCODE = 'RD013';
    END IF;
    IF old_current IS NULL AND (NOT archive_root OR archived IS NOT NULL) THEN
        RETURN;
    END IF;

    IF kind = 'PASSAGE' THEN
        SELECT v.revision INTO old_revision FROM content_reading.passage_versions AS v WHERE v.id = old_current;
        UPDATE content_reading.passages AS p SET current_version_id = NULL,
            archived_at = CASE WHEN archive_root THEN coalesce(archived, clock_timestamp()) ELSE archived END
        WHERE p.id = root;
    ELSE
        SELECT v.revision INTO old_revision FROM content_reading.exercise_versions AS v WHERE v.id = old_current;
        UPDATE content_reading.exercises AS e SET current_version_id = NULL,
            archived_at = CASE WHEN archive_root THEN coalesce(archived, clock_timestamp()) ELSE archived END
        WHERE e.id = root;
    END IF;
    INSERT INTO content_catalog.content_audit_events(actor_id, operation, entity_kind, passage_id, passage_version_id,
        exercise_id, exercise_version_id, revision, request_id)
    VALUES (actor, (CASE WHEN archive_root THEN 'ARCHIVE' ELSE 'WITHDRAW' END)::content_catalog.catalog_action,
        kind::content_catalog.catalog_entity, CASE kind WHEN 'PASSAGE' THEN root END,
        CASE kind WHEN 'PASSAGE' THEN old_current END, CASE kind WHEN 'EXERCISE' THEN root END,
        CASE kind WHEN 'EXERCISE' THEN old_current END, coalesce(old_revision, 1), gen_random_uuid());
END;
$withdraw$;

CREATE FUNCTION content_publisher.withdraw(kind text, root uuid, expected_current uuid, actor uuid, security_revision bigint)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
    SELECT content_publisher.set_withdrawal(kind, root, expected_current, actor, security_revision, false)
$$;

CREATE FUNCTION content_publisher.archive(kind text, root uuid, expected_current uuid, actor uuid, security_revision bigint)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
    SELECT content_publisher.set_withdrawal(kind, root, expected_current, actor, security_revision, true)
$$;

CREATE FUNCTION publication_staff.history(
    kind text, root uuid, page integer, size integer, actor uuid, security_revision bigint
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $history$
DECLARE result jsonb;
BEGIN
    PERFORM publication_staff.check_reader(actor, security_revision);
    IF kind IS NULL OR kind NOT IN ('PASSAGE', 'EXERCISE') OR root IS NULL
       OR page IS NULL OR page NOT BETWEEN 0 AND 99 OR size IS NULL OR size NOT BETWEEN 1 AND 50 THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    WITH target AS (
        SELECT p.current_version_id FROM content_reading.passages AS p WHERE kind = 'PASSAGE' AND p.id = root
        UNION ALL
        SELECT e.current_version_id FROM content_reading.exercises AS e WHERE kind = 'EXERCISE' AND e.id = root
    ), frozen AS (
        SELECT v.id, v.frozen_at FROM content_reading.passage_versions AS v
        WHERE kind = 'PASSAGE' AND v.passage_id = root AND v.state = 'FROZEN'
        UNION ALL
        SELECT v.id, v.frozen_at FROM content_reading.exercise_versions AS v
        WHERE kind = 'EXERCISE' AND v.exercise_id = root AND v.state = 'FROZEN'
    ), selected AS (
        SELECT * FROM frozen ORDER BY frozen_at DESC, id DESC LIMIT size OFFSET (page * size)
    ), counted AS (
        SELECT count(*) AS total FROM frozen
    )
    SELECT jsonb_build_object('data', coalesce((
        SELECT jsonb_agg(jsonb_build_object('editionId', s.id, 'frozenAt', s.frozen_at,
            'isCurrent', coalesce(s.id = target.current_version_id, false)) ORDER BY s.frozen_at DESC, s.id DESC)
        FROM selected AS s), '[]'::jsonb),
        'page', jsonb_build_object('number', page, 'size', size, 'totalElements', counted.total,
            'totalPages', (counted.total + size - 1) / size))
    INTO result FROM target CROSS JOIN counted;
    IF result IS NULL THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    END IF;
    RETURN result;
END;
$history$;

CREATE FUNCTION publication_staff.publication_outcome(
    kind text, root uuid, operation uuid, actor uuid, security_revision bigint
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $$
DECLARE result jsonb;
BEGIN
    PERFORM publication_staff.check_reader(actor, security_revision);
    IF kind IS NULL OR kind NOT IN ('PASSAGE', 'EXERCISE') OR root IS NULL OR operation IS NULL THEN
        RAISE EXCEPTION 'Invalid publication input' USING ERRCODE = 'RD001';
    END IF;
    result := content_publication.receipt_result(kind, root, operation, actor);
    IF result IS NULL THEN
        RAISE EXCEPTION 'Publication result unavailable' USING ERRCODE = 'RD003';
    END IF;
    RETURN jsonb_build_object('operationId', operation, 'outcome', 'COMMITTED', 'result', result);
END;
$$;

CREATE FUNCTION publication_staff.replay(
    kind text, root uuid, edition uuid, expected_revision bigint, operation uuid, bundle jsonb,
    actor uuid, security_revision bigint
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $$
DECLARE
    digest bytea;
    selected_title text;
BEGIN
    PERFORM publication_staff.check_reader(actor, security_revision);
    IF NOT EXISTS (
        SELECT 1 FROM content_catalog.content_capability_grants AS g
        WHERE g.grantee_id = actor AND g.scope = 'GLOBAL' AND g.revoked_at IS NULL
          AND g.capability = 'CONTENT_PUBLISH'
    ) THEN
        RAISE EXCEPTION 'Publication capability denied' USING ERRCODE = 'RD002';
    END IF;
    PERFORM content_publication.intent_digest(kind, root, edition, 1, bundle, '');
    selected_title := content_publication.title_for_intent(kind, root, edition);
    IF selected_title IS NULL OR NOT content_publication.bundle_in_scope(root, bundle) THEN
        RAISE EXCEPTION 'Publication target unavailable' USING ERRCODE = 'RD003';
    END IF;
    IF content_publication.receipt_result(kind, root, operation, actor) IS NULL THEN
        RAISE EXCEPTION 'Publication result unavailable' USING ERRCODE = 'RD003';
    END IF;
    digest := content_publication.intent_digest(kind, root, edition, expected_revision, bundle, selected_title);
    RETURN content_publication.receipt_replay(kind, root, operation, actor, 1::smallint, digest);
END;
$$;

REVOKE ALL ON ALL FUNCTIONS IN SCHEMA content_publication, content_publisher, publication_staff FROM PUBLIC;

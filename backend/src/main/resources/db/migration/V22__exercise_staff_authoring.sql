-- Private Exercise draft authoring. Runtime role provisioning remains G02-gated.
-- HTTP enforces compact canonical bytes. The SQL ceiling independently bounds JSONB textual expansion.
CREATE SCHEMA exercise_staff;
REVOKE ALL ON SCHEMA exercise_staff FROM PUBLIC;

CREATE FUNCTION exercise_staff.require_access(actor uuid, expected bigint, editing boolean) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF editing IS NULL
       OR (editing AND (session_user <> 'content_author_writer' OR current_user <> 'content_exercise_writer_owner'))
       OR (NOT editing AND (session_user <> 'content_staff_reader' OR current_user <> 'content_exercise_reader_owner')) THEN
        RAISE EXCEPTION 'Exercise role denied' USING ERRCODE = 'RD002';
    END IF;
    IF editing THEN
        PERFORM reading_staff.check_writer(actor, expected);
    ELSE
        PERFORM reading_staff.check_reader(actor, expected);
    END IF;
END;
$$;

-- PostgreSQL JSONB text emits one structural space after each colon and comma.
-- Subtract only these formatter spaces; writing whitespace and escapes inside strings is counted.
CREATE FUNCTION exercise_staff.compact_size(payload jsonb) RETURNS bigint
LANGUAGE sql IMMUTABLE STRICT SET search_path = pg_catalog, pg_temp AS $$
    WITH RECURSIVE containers(node) AS (
        SELECT payload
        UNION ALL
        SELECT child.node FROM containers c
        CROSS JOIN LATERAL (
            SELECT value FROM jsonb_each(CASE jsonb_typeof(c.node) WHEN 'object' THEN c.node ELSE '{}'::jsonb END)
            UNION ALL
            SELECT value FROM jsonb_array_elements(
                CASE jsonb_typeof(c.node) WHEN 'array' THEN c.node ELSE '[]'::jsonb END)
        ) child(node)
        WHERE jsonb_typeof(child.node) IN ('array','object')
    )
    SELECT octet_length(payload::text) - coalesce(sum(CASE jsonb_typeof(node)
        WHEN 'object' THEN greatest(2 * (SELECT count(*) FROM jsonb_object_keys(node)) - 1, 0)
        WHEN 'array' THEN greatest(jsonb_array_length(node) - 1, 0)
        ELSE 0
    END), 0)::bigint
    FROM containers
$$;

CREATE FUNCTION exercise_staff.valid_text(input jsonb, maximum integer, required boolean, multiline boolean)
RETURNS boolean LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    value text;
    whitespace constant text := U&'\0009\000A\000B\000C\000D\0020\0085\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000';
BEGIN
    IF input IS NULL OR input = 'null'::jsonb THEN RETURN NOT required; END IF;
    IF jsonb_typeof(input) <> 'string' THEN RETURN false; END IF;
    value := input #>> '{}';
    RETURN char_length(value) BETWEEN 1 AND maximum AND value = btrim(value, whitespace)
        AND value IS NFC NORMALIZED
        AND (CASE WHEN multiline THEN translate(value, E'\n\t', '') ELSE value END)
            !~ U&'[\0001-\001F\007F-\009F]';
END;
$$;

CREATE FUNCTION exercise_staff.valid_text_marking(marking jsonb, maximum_words integer) RETURNS boolean
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    variant jsonb;
    collapsed text;
    variants text[] := '{}';
    whitespace_pattern constant text := U&'[\0009-\000D\0020\0085\00A0\1680\2000-\200A\2028\2029\202F\205F\3000]+';
BEGIN
    IF marking - ARRAY['caseSensitive','acceptedAnswers'] <> '{}'::jsonb
       OR jsonb_typeof(marking->'caseSensitive') IS DISTINCT FROM 'boolean'
       OR jsonb_typeof(marking->'acceptedAnswers') IS DISTINCT FROM 'array' THEN RETURN false; END IF;
    IF jsonb_array_length(marking->'acceptedAnswers') NOT BETWEEN 1 AND 12 THEN RETURN false; END IF;
    FOR variant IN SELECT value FROM jsonb_array_elements(marking->'acceptedAnswers')
    LOOP
        IF NOT exercise_staff.valid_text(variant, 2000, true, false) THEN RETURN false; END IF;
        collapsed := regexp_replace(variant #>> '{}', whitespace_pattern, ' ', 'g');
        IF cardinality(string_to_array(collapsed, ' ')) > maximum_words THEN RETURN false; END IF;
        IF NOT (marking->>'caseSensitive')::boolean THEN
            collapsed := lower(collapsed COLLATE pg_catalog.pg_c_utf8);
        END IF;
        IF collapsed = ANY(variants) THEN RETURN false; END IF;
        variants := array_append(variants, collapsed);
    END LOOP;
    RETURN true;
END;
$$;

CREATE FUNCTION exercise_staff.valid_question(question jsonb) RETURNS boolean
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    kind text := question->>'type';
    tokens jsonb;
    candidate jsonb;
    max_words integer;
    marks jsonb := question->'marking';
BEGIN
    IF jsonb_typeof(question) <> 'object'
       OR question - ARRAY['type','prompt','instructions','points','options','maxWords','marking','explanation','evidence']
           <> '{}'::jsonb
       OR coalesce(kind, '') NOT IN ('MULTIPLE_CHOICE_SINGLE','TRUE_FALSE_NOT_GIVEN','YES_NO_NOT_GIVEN',
                                      'SHORT_ANSWER','SENTENCE_COMPLETION')
       OR NOT exercise_staff.valid_text(question->'prompt', 2000, true, true)
       OR NOT exercise_staff.valid_text(question->'instructions', 2000, false, true)
       OR NOT exercise_staff.valid_text(question->'explanation', 4000, false, true)
       OR jsonb_typeof(question->'points') IS DISTINCT FROM 'number' THEN RETURN false; END IF;
    IF (question->>'points')::numeric NOT BETWEEN 0.01 AND 100 OR
       scale(trim_scale((question->>'points')::numeric)) > 2 THEN RETURN false; END IF;

    IF kind IN ('SHORT_ANSWER','SENTENCE_COMPLETION') THEN
        IF jsonb_typeof(question->'maxWords') IS DISTINCT FROM 'number'
           OR question->>'maxWords' !~ '^[0-9]{1,2}$' THEN RETURN false; END IF;
        max_words := (question->>'maxWords')::integer;
        IF max_words NOT BETWEEN 1 AND 50 THEN RETURN false; END IF;
        IF kind = 'SENTENCE_COMPLETION' AND regexp_count(question->>'prompt', '_{3,}') <> 1 THEN
            RETURN false;
        END IF;
    ELSIF question ? 'maxWords' THEN RETURN false;
    END IF;

    IF kind = 'MULTIPLE_CHOICE_SINGLE' THEN
        tokens := question->'options';
        IF jsonb_typeof(tokens) IS DISTINCT FROM 'array' THEN RETURN false; END IF;
        IF jsonb_array_length(tokens) NOT BETWEEN 2 AND 6 THEN RETURN false; END IF;
        FOR candidate IN SELECT value FROM jsonb_array_elements(tokens)
        LOOP
            IF jsonb_typeof(candidate) <> 'object' OR candidate - ARRAY['key','content'] <> '{}'::jsonb
               OR NOT exercise_staff.valid_text(candidate->'key', 24, true, false)
               OR candidate->>'key' !~ '^[a-z0-9]+(-[a-z0-9]+)*$'
               OR NOT exercise_staff.valid_text(candidate->'content', 1000, true, false) THEN RETURN false; END IF;
        END LOOP;
        IF EXISTS (SELECT 1 FROM jsonb_array_elements(tokens) o GROUP BY o.value->>'key' HAVING count(*) > 1)
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(tokens) o GROUP BY o.value->>'content' HAVING count(*) > 1) THEN
            RETURN false;
        END IF;
    ELSIF question ? 'options' THEN RETURN false;
    END IF;

    IF marks IS NOT NULL AND marks <> 'null'::jsonb THEN
        IF jsonb_typeof(marks) <> 'object' THEN RETURN false; END IF;
        IF kind = 'MULTIPLE_CHOICE_SINGLE' THEN
            IF marks - 'correctOptionKey' <> '{}'::jsonb
               OR NOT exercise_staff.valid_text(marks->'correctOptionKey', 24, true, false)
               OR NOT EXISTS (SELECT 1 FROM jsonb_array_elements(tokens) o WHERE o.value->>'key' = marks->>'correctOptionKey') THEN
                RETURN false;
            END IF;
        ELSIF kind IN ('TRUE_FALSE_NOT_GIVEN','YES_NO_NOT_GIVEN') THEN
            IF marks - 'value' <> '{}'::jsonb OR jsonb_typeof(marks->'value') IS DISTINCT FROM 'string'
               OR (kind = 'TRUE_FALSE_NOT_GIVEN' AND marks->>'value' NOT IN ('TRUE','FALSE','NOT_GIVEN'))
               OR (kind = 'YES_NO_NOT_GIVEN' AND marks->>'value' NOT IN ('YES','NO','NOT_GIVEN')) THEN RETURN false; END IF;
        ELSIF NOT exercise_staff.valid_text_marking(marks, max_words) THEN RETURN false;
        END IF;
    END IF;

    tokens := coalesce(nullif(question->'evidence', 'null'::jsonb), '[]'::jsonb);
    IF jsonb_typeof(tokens) <> 'array' THEN RETURN false; END IF;
    FOR candidate IN SELECT value FROM jsonb_array_elements(tokens)
    LOOP
        IF jsonb_typeof(candidate) <> 'object' OR candidate - ARRAY['paragraphId','locator'] <> '{}'::jsonb
           OR jsonb_typeof(candidate->'paragraphId') IS DISTINCT FROM 'string'
           OR candidate->>'paragraphId' !~ '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$'
           OR NOT exercise_staff.valid_text(candidate->'locator', 240, false, false) THEN RETURN false; END IF;
    END LOOP;
    RETURN NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(tokens) e
        GROUP BY (e.value->>'paragraphId')::uuid, e.value->>'locator' HAVING count(*) > 1
    );
END;
$$;

CREATE FUNCTION exercise_staff.valid_graph(groups jsonb) RETURNS boolean
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    group_item jsonb;
    question jsonb;
    questions integer := 0;
    total_points numeric := 0;
BEGIN
    IF jsonb_typeof(groups) IS DISTINCT FROM 'array' THEN RETURN false; END IF;
    IF jsonb_array_length(groups) > 20 THEN RETURN false; END IF;
    FOR group_item IN SELECT value FROM jsonb_array_elements(groups)
    LOOP
        IF jsonb_typeof(group_item) <> 'object'
           OR group_item - ARRAY['instructions','questions'] <> '{}'::jsonb
           OR NOT exercise_staff.valid_text(group_item->'instructions', 2000, false, true)
           OR jsonb_typeof(group_item->'questions') IS DISTINCT FROM 'array' THEN RETURN false; END IF;
        questions := questions + jsonb_array_length(group_item->'questions');
        IF questions > 100 THEN RETURN false; END IF;
        FOR question IN SELECT value FROM jsonb_array_elements(group_item->'questions')
        LOOP
            IF NOT exercise_staff.valid_question(question) THEN RETURN false; END IF;
            total_points := total_points + (question->>'points')::numeric;
            IF total_points > 100 THEN RETURN false; END IF;
        END LOOP;
    END LOOP;
    RETURN true;
END;
$$;


CREATE FUNCTION exercise_staff.check_reader(actor uuid, expected bigint) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, false);
    RETURN true;
END;
$$;

CREATE FUNCTION exercise_staff.check_writer(actor uuid, expected bigint) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, true);
    RETURN true;
END;
$$;

CREATE FUNCTION exercise_staff.check_access(actor uuid, expected bigint, editing boolean) RETURNS boolean
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF editing IS NULL THEN RAISE EXCEPTION 'Exercise role denied' USING ERRCODE = 'RD002'; END IF;
    IF editing THEN RETURN exercise_staff.check_writer(actor, expected); END IF;
    RETURN exercise_staff.check_reader(actor, expected);
END;
$$;

CREATE FUNCTION exercise_staff.clear_graph(edition uuid) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    DELETE FROM content_reading.evidence WHERE exercise_version_id = edition;
    DELETE FROM content_reading.marking m USING content_reading.questions q
     WHERE q.exercise_version_id = edition AND m.question_id = q.id;
    DELETE FROM content_reading.explanations x USING content_reading.questions q
     WHERE q.exercise_version_id = edition AND x.question_id = q.id;
    DELETE FROM content_reading.options o USING content_reading.questions q
     WHERE q.exercise_version_id = edition AND o.question_id = q.id;
    DELETE FROM content_reading.questions WHERE exercise_version_id = edition;
    DELETE FROM content_reading.question_groups WHERE exercise_version_id = edition;
END;
$$;

CREATE FUNCTION exercise_staff.insert_graph(edition uuid, passage_edition uuid, groups jsonb) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    normalized_groups jsonb;
    normalized_questions jsonb;
BEGIN
    -- The caller holds the stable Passage lock. The exact Evidence FKs remain a backstop.
    IF EXISTS (
        SELECT 1 FROM jsonb_array_elements(groups) g(value)
        CROSS JOIN LATERAL jsonb_array_elements(g.value->'questions') q(value)
        CROSS JOIN LATERAL jsonb_array_elements(coalesce(nullif(q.value->'evidence', 'null'::jsonb), '[]'::jsonb)) e(value)
        WHERE NOT EXISTS (
            SELECT 1 FROM content_reading.paragraphs p
            WHERE p.passage_version_id = passage_edition AND p.id = (e.value->>'paragraphId')::uuid
        )
    ) THEN
        RAISE EXCEPTION 'Exercise Evidence is outside the pinned Passage edition' USING ERRCODE = 'RD011';
    END IF;
    SELECT coalesce(jsonb_agg(g.value || jsonb_build_object('id', gen_random_uuid(), 'position', g.ordinality)
                             ORDER BY g.ordinality), '[]'::jsonb)
    INTO normalized_groups FROM jsonb_array_elements(groups) WITH ORDINALITY g(value, ordinality);
    SELECT coalesce(jsonb_agg(q.value || jsonb_build_object('id', gen_random_uuid(), 'groupId', g.value->'id',
                                                            'position', q.ordinality)), '[]'::jsonb)
    INTO normalized_questions FROM jsonb_array_elements(normalized_groups) g(value)
    CROSS JOIN LATERAL jsonb_array_elements(g.value->'questions') WITH ORDINALITY q(value, ordinality);

    INSERT INTO content_reading.question_groups(id, exercise_version_id, position, instructions)
    SELECT (value->>'id')::uuid, edition, (value->>'position')::integer, value->>'instructions'
    FROM jsonb_array_elements(normalized_groups);

    INSERT INTO content_reading.questions(id, exercise_version_id, group_id, position, type, prompt,
                                           instructions, points, max_words)
    SELECT (value->>'id')::uuid, edition, (value->>'groupId')::uuid, (value->>'position')::integer,
           (value->>'type')::content_reading.question_type, value->>'prompt', value->>'instructions',
           (value->>'points')::numeric, (value->>'maxWords')::integer
    FROM jsonb_array_elements(normalized_questions);

    INSERT INTO content_reading.options(question_id, position, key, content)
    SELECT (q.value->>'id')::uuid, o.position::integer, o.value->>'key', o.value->>'content'
    FROM jsonb_array_elements(normalized_questions) q(value)
    CROSS JOIN LATERAL jsonb_array_elements(coalesce(nullif(q.value->'options','null'::jsonb), '[]'::jsonb))
        WITH ORDINALITY o(value, position);

    INSERT INTO content_reading.marking(question_id, type, correct_option_id, enum_value, accepted_answers, case_sensitive)
    SELECT (q.value->>'id')::uuid, (q.value->>'type')::content_reading.question_type, o.id,
           (q.value->'marking'->>'value')::content_reading.classification_answer,
           q.value->'marking'->'acceptedAnswers', (q.value->'marking'->>'caseSensitive')::boolean
    FROM jsonb_array_elements(normalized_questions) q(value)
    LEFT JOIN content_reading.options o
        ON o.question_id = (q.value->>'id')::uuid AND o.key = q.value->'marking'->>'correctOptionKey'
    WHERE jsonb_typeof(q.value->'marking') = 'object';

    INSERT INTO content_reading.explanations(question_id, explanation)
    SELECT (value->>'id')::uuid, value->>'explanation'
    FROM jsonb_array_elements(normalized_questions) WHERE value->>'explanation' IS NOT NULL;

    INSERT INTO content_reading.evidence(exercise_version_id, question_id, passage_version_id, paragraph_id, locator)
    SELECT edition, (q.value->>'id')::uuid, passage_edition, (e.value->>'paragraphId')::uuid, e.value->>'locator'
    FROM jsonb_array_elements(normalized_questions) q(value)
    CROSS JOIN LATERAL jsonb_array_elements(coalesce(nullif(q.value->'evidence', 'null'::jsonb), '[]'::jsonb)) e(value);
EXCEPTION
    WHEN invalid_text_representation OR invalid_parameter_value OR numeric_value_out_of_range
         OR not_null_violation OR check_violation OR unique_violation THEN
        RAISE EXCEPTION 'Invalid Exercise graph' USING ERRCODE = 'RD001';
END;
$$;

-- Explicit private draft graph. The preview uses a different projector and never reads this helper.
CREATE FUNCTION exercise_staff.draft_graph(edition uuid, identity_fields boolean) RETURNS jsonb
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp AS $$
    SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('instructions', g.instructions, 'questions', questions.items,
        'id', CASE WHEN identity_fields THEN g.id END, 'position', CASE WHEN identity_fields THEN g.position END)) ORDER BY g.position), '[]'::jsonb)
    FROM content_reading.question_groups g
    CROSS JOIN LATERAL (
        SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
            'id', CASE WHEN identity_fields THEN q.id END, 'position', CASE WHEN identity_fields THEN q.position END, 'type', q.type, 'prompt', q.prompt, 'instructions', q.instructions,
            'points', q.points, 'maxWords', q.max_words, 'explanation', x.explanation,
            'options', CASE WHEN q.type::text = 'MULTIPLE_CHOICE_SINGLE' THEN options.items END,
            'marking', CASE
                WHEN m.correct_option_id IS NOT NULL THEN jsonb_build_object('correctOptionKey', correct.key)
                WHEN m.enum_value IS NOT NULL THEN jsonb_build_object('value', m.enum_value)
                WHEN m.accepted_answers IS NOT NULL THEN jsonb_build_object('acceptedAnswers', m.accepted_answers,
                                                                           'caseSensitive', m.case_sensitive)
            END, 'evidence', CASE WHEN identity_fields OR evidence.items <> '[]'::jsonb THEN evidence.items END)) ORDER BY q.position), '[]'::jsonb) AS items
        FROM content_reading.questions q
        LEFT JOIN content_reading.marking m ON m.question_id = q.id
        LEFT JOIN content_reading.options correct ON correct.id = m.correct_option_id AND correct.question_id = q.id
        LEFT JOIN content_reading.explanations x ON x.question_id = q.id
        CROSS JOIN LATERAL (
            SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('id', CASE WHEN identity_fields THEN o.id END,
                'position', CASE WHEN identity_fields THEN o.position END, 'key', o.key, 'content', o.content)) ORDER BY o.position), '[]'::jsonb) AS items
            FROM content_reading.options o WHERE o.question_id = q.id
        ) options
        CROSS JOIN LATERAL (
            SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('paragraphId', e.paragraph_id,
                                                                            'locator', e.locator))
                                       ORDER BY e.paragraph_id, e.locator), '[]'::jsonb) AS items
            FROM content_reading.evidence e WHERE e.exercise_version_id = edition AND e.question_id = q.id
        ) evidence
        WHERE q.exercise_version_id = edition AND q.group_id = g.id
    ) questions
    WHERE g.exercise_version_id = edition
$$;

CREATE FUNCTION exercise_staff.preview_graph(edition uuid) RETURNS jsonb
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp AS $$
    SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('instructions', g.instructions,
                                        'questions', questions.items)) ORDER BY g.position), '[]'::jsonb)
    FROM content_reading.question_groups g
    CROSS JOIN LATERAL (
        SELECT coalesce(jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
            'type', q.type, 'prompt', q.prompt, 'instructions', q.instructions,
            'maxWords', q.max_words, 'options', options.items)) ORDER BY q.position), '[]'::jsonb) AS items
        FROM content_reading.questions q
        CROSS JOIN LATERAL (
            SELECT coalesce(jsonb_agg(jsonb_build_object('content', o.content) ORDER BY o.position), '[]'::jsonb) AS items
            FROM content_reading.options o WHERE o.question_id = q.id
        ) options
        WHERE q.exercise_version_id = edition AND q.group_id = g.id
    ) questions
    WHERE g.exercise_version_id = edition
$$;

CREATE FUNCTION exercise_staff.materialize_draft(exercise uuid, edition uuid) RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = pg_catalog, pg_temp AS $$
DECLARE projection jsonb;
BEGIN
    SELECT jsonb_build_object('stableId', x.id, 'editionId', v.id, 'slug', x.slug,
                              'versionNumber', v.version_no, 'revision', v.revision, 'state', v.state,
                              'passageId', v.passage_id, 'passageVersionId', v.passage_version_id,
                              'title', v.title, 'summary', v.summary, 'visibility', v.visibility,
                              'availableModes', v.available_modes, 'examDurationSeconds', v.exam_duration_seconds,
                              'groups', exercise_staff.draft_graph(v.id, true))
      INTO projection
    FROM content_reading.exercise_versions v JOIN content_reading.exercises x ON x.id = v.exercise_id
    WHERE x.id = exercise AND v.id = edition AND v.state = 'DRAFT';
    IF NOT FOUND THEN RAISE EXCEPTION 'Exercise draft unavailable' USING ERRCODE = 'RD003'; END IF;
    IF octet_length(projection::text) > 786432 THEN
        RAISE EXCEPTION 'Exercise projection exceeds the response budget' USING ERRCODE = 'RD001';
    END IF;
    RETURN projection;
END;
$$;

CREATE FUNCTION exercise_staff.get_draft(actor uuid, expected bigint, exercise uuid, edition uuid) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, false);
    RETURN exercise_staff.materialize_draft(exercise, edition);
END;
$$;

CREATE FUNCTION exercise_staff.get_preview(actor uuid, expected bigint, exercise uuid, edition uuid) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE projection jsonb;
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, false);
    SELECT jsonb_build_object('revision', v.revision, 'preview', jsonb_build_object('draft', true, 'title', v.title, 'summary', v.summary,
                              'availableModes', v.available_modes, 'examDurationSeconds', v.exam_duration_seconds,
                              'groups', exercise_staff.preview_graph(v.id)))
      INTO projection
    FROM content_reading.exercise_versions v
    WHERE v.exercise_id = exercise AND v.id = edition AND v.state = 'DRAFT';
    IF NOT FOUND THEN RAISE EXCEPTION 'Exercise draft unavailable' USING ERRCODE = 'RD003'; END IF;
    IF octet_length(projection::text) > 786432 THEN
        RAISE EXCEPTION 'Exercise projection exceeds the response budget' USING ERRCODE = 'RD001';
    END IF;
    RETURN projection;
END;
$$;

CREATE FUNCTION exercise_staff.mutate_exercise(action text, actor uuid, expected bigint, exercise uuid, edition uuid,
                                              payload jsonb, expected_revision bigint, request_id uuid)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    root_id uuid;
    pin_id uuid;
    base_id uuid;
    uuid_pattern constant text := '^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$';
    root_archived boolean;
    exercise_archived boolean;
    base record;
    current_revision bigint;
    edition_state content_reading.version_state;
    modes content_reading.exercise_mode[];
    duration integer;
    graph jsonb;
    projection jsonb;
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, true);
    IF action IS NULL OR action NOT IN ('CREATE','CLONE','EDIT') OR request_id IS NULL
       OR jsonb_typeof(payload) IS DISTINCT FROM 'object' OR octet_length(payload::text) > 786432 THEN
        RAISE EXCEPTION 'Invalid Exercise command' USING ERRCODE = 'RD001';
    END IF;
    IF exercise_staff.compact_size(payload) > 524288 THEN
        RAISE EXCEPTION 'Invalid Exercise command' USING ERRCODE = 'RD001';
    END IF;

    BEGIN
        IF action = 'CREATE' THEN
            IF exercise IS NOT NULL OR edition IS NOT NULL OR payload - ARRAY['slug','title','passageId',
                 'passageVersionId','availableModes','examDurationSeconds'] <> '{}'::jsonb
               OR NOT exercise_staff.valid_text(payload->'slug', 80, true, false)
               OR payload->>'slug' !~ '^[a-z0-9]+(-[a-z0-9]+)*$' THEN
                RAISE EXCEPTION 'Invalid Exercise creation' USING ERRCODE = 'RD001';
            END IF;
            IF coalesce(payload->>'passageId', '') !~ uuid_pattern THEN
                RAISE EXCEPTION 'Invalid Passage identity' USING ERRCODE = 'RD001';
            END IF;
            root_id := (payload->>'passageId')::uuid;
        ELSIF action = 'CLONE' THEN
            IF exercise IS NULL OR edition IS NOT NULL OR payload - 'baseVersionId' <> '{}'::jsonb THEN
                RAISE EXCEPTION 'Invalid Exercise clone' USING ERRCODE = 'RD001';
            END IF;
            IF coalesce(payload->>'baseVersionId', '') !~ uuid_pattern THEN
                RAISE EXCEPTION 'Invalid Exercise base' USING ERRCODE = 'RD001';
            END IF;
            base_id := (payload->>'baseVersionId')::uuid;
        ELSE
            IF exercise IS NULL OR edition IS NULL OR payload - ARRAY['title','summary','visibility','passageVersionId',
                  'availableModes','examDurationSeconds','groups'] <> '{}'::jsonb
               OR NOT exercise_staff.valid_text(payload->'summary', 1000, false, true)
               OR coalesce(payload->>'visibility', '') NOT IN ('PRIVATE','PUBLIC')
               OR NOT exercise_staff.valid_graph(payload->'groups') THEN
                RAISE EXCEPTION 'Invalid Exercise draft' USING ERRCODE = 'RD001';
            END IF;
            graph := payload->'groups';
        END IF;
        IF action <> 'CLONE' THEN
            IF NOT exercise_staff.valid_text(payload->'title', 160, true, false)
               OR coalesce(payload->'availableModes', 'null'::jsonb) NOT IN
                  ('["LEARNING"]'::jsonb, '["EXAM"]'::jsonb, '["LEARNING","EXAM"]'::jsonb)
               OR (payload->>'examDurationSeconds' IS NOT NULL AND
                   (jsonb_typeof(payload->'examDurationSeconds') <> 'number'
                    OR payload->>'examDurationSeconds' !~ '^[0-9]{1,5}$')) THEN
                RAISE EXCEPTION 'Invalid Exercise modes or title' USING ERRCODE = 'RD001';
            END IF;
            SELECT array_agg(entry.value::content_reading.exercise_mode ORDER BY entry.position) INTO modes
            FROM jsonb_array_elements_text(payload->'availableModes') WITH ORDINALITY entry(value, position);
            duration := (payload->>'examDurationSeconds')::integer;
            IF ('EXAM'::content_reading.exercise_mode = ANY(modes) AND (duration IS NULL OR duration NOT BETWEEN 1 AND 86400))
               OR (NOT ('EXAM'::content_reading.exercise_mode = ANY(modes)) AND duration IS NOT NULL) THEN
                RAISE EXCEPTION 'Invalid Exercise duration' USING ERRCODE = 'RD001';
            END IF;
            IF coalesce(payload->>'passageVersionId', '') !~ uuid_pattern THEN
                RAISE EXCEPTION 'Invalid Passage edition' USING ERRCODE = 'RD001';
            END IF;
            pin_id := (payload->>'passageVersionId')::uuid;
        END IF;
    EXCEPTION WHEN invalid_text_representation OR invalid_parameter_value OR numeric_value_out_of_range THEN
        RAISE EXCEPTION 'Invalid Exercise input' USING ERRCODE = 'RD001';
    END;

    IF action <> 'CREATE' THEN
        -- Discover immutable family identity without taking an Exercise lock.
        SELECT x.passage_id INTO root_id FROM content_reading.exercises x WHERE x.id = exercise;
        IF NOT FOUND THEN RAISE EXCEPTION 'Exercise unavailable' USING ERRCODE = 'RD003'; END IF;
    END IF;
    -- Match V17.3's Passage lock even for pin-preserving edits.
    SELECT p.archived_at IS NOT NULL INTO root_archived
    FROM content_reading.passages p WHERE p.id = root_id FOR NO KEY UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Passage unavailable' USING ERRCODE = 'RD003'; END IF;

    IF action <> 'CREATE' THEN
        SELECT x.archived_at IS NOT NULL INTO exercise_archived
        FROM content_reading.exercises x WHERE x.id = exercise AND x.passage_id = root_id FOR NO KEY UPDATE;
        IF NOT FOUND THEN RAISE EXCEPTION 'Exercise unavailable' USING ERRCODE = 'RD003'; END IF;
        IF action = 'CLONE' THEN
            SELECT v.state, v.passage_version_id, v.visibility, v.title, v.summary,
                   v.available_modes, v.exam_duration_seconds INTO base FROM content_reading.exercise_versions v
            WHERE v.exercise_id = exercise AND v.id = base_id;
            IF NOT FOUND THEN RAISE EXCEPTION 'Exercise base unavailable' USING ERRCODE = 'RD003'; END IF;
            IF base.state <> 'FROZEN' OR EXISTS (
                SELECT 1 FROM content_reading.exercise_versions v WHERE v.exercise_id = exercise AND v.state = 'DRAFT'
            ) THEN
                RAISE EXCEPTION 'Cannot clone Exercise edition' USING ERRCODE = 'RD004';
            END IF;
            pin_id := base.passage_version_id;
            graph := exercise_staff.draft_graph(base_id, false);
            IF octet_length(graph::text) > 786432
               OR exercise_staff.compact_size(jsonb_strip_nulls(jsonb_build_object(
                    'title', base.title, 'summary', base.summary, 'visibility', base.visibility,
                    'passageVersionId', pin_id, 'availableModes', base.available_modes,
                    'examDurationSeconds', base.exam_duration_seconds, 'groups', graph))) > 524288
               OR NOT exercise_staff.valid_graph(graph) THEN
                RAISE EXCEPTION 'Exercise base exceeds the authoring budget' USING ERRCODE = 'RD001';
            END IF;
        ELSE
            SELECT v.revision, v.state INTO current_revision, edition_state FROM content_reading.exercise_versions v
            WHERE v.exercise_id = exercise AND v.id = edition FOR UPDATE;
            IF NOT FOUND THEN RAISE EXCEPTION 'Exercise draft unavailable' USING ERRCODE = 'RD003'; END IF;
        END IF;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM content_reading.passage_versions v WHERE v.passage_id = root_id AND v.id = pin_id) THEN
        RAISE EXCEPTION 'Passage edition unavailable' USING ERRCODE = 'RD003';
    END IF;
    IF root_archived OR exercise_archived OR (action = 'EDIT' AND edition_state <> 'DRAFT') THEN
        RAISE EXCEPTION 'Exercise draft unavailable for changes' USING ERRCODE = 'RD004';
    END IF;

    IF action = 'CREATE' THEN
        INSERT INTO content_reading.exercises(slug, passage_id, author_id) VALUES (payload->>'slug', root_id, actor)
        ON CONFLICT (slug) DO NOTHING RETURNING id INTO exercise;
        IF exercise IS NULL THEN RAISE EXCEPTION 'Exercise slug unavailable' USING ERRCODE = 'RD009'; END IF;
        INSERT INTO content_reading.exercise_versions(exercise_id, passage_id, passage_version_id, version_no,
                                                      visibility, title, available_modes, exam_duration_seconds)
        VALUES (exercise, root_id, pin_id, 1, 'PRIVATE', payload->>'title', modes, duration)
        RETURNING id, revision INTO edition, current_revision;
    ELSIF action = 'CLONE' THEN
        INSERT INTO content_reading.exercise_versions(exercise_id, passage_id, passage_version_id, version_no,
                              visibility, title, summary, available_modes, exam_duration_seconds, base_version_id)
        VALUES (exercise, root_id, pin_id, (SELECT max(v.version_no) + 1 FROM content_reading.exercise_versions v
                                           WHERE v.exercise_id = exercise),
                base.visibility, base.title, base.summary, base.available_modes, base.exam_duration_seconds, base_id)
        RETURNING id, revision INTO edition, current_revision;
        PERFORM exercise_staff.insert_graph(edition, pin_id, graph);
    ELSE
        PERFORM reading_staff.require_revision(current_revision, expected_revision);
        PERFORM exercise_staff.clear_graph(edition);
        UPDATE content_reading.exercise_versions v SET passage_version_id = pin_id, title = payload->>'title',
            summary = payload->>'summary', visibility = (payload->>'visibility')::content_reading.visibility,
            available_modes = modes, exam_duration_seconds = duration, revision = v.revision + 1
        WHERE v.exercise_id = exercise AND v.id = edition AND v.state = 'DRAFT' AND v.revision = expected_revision
        RETURNING revision INTO current_revision;
        IF NOT FOUND THEN RAISE EXCEPTION 'Exercise revision changed' USING ERRCODE = 'RD006'; END IF;
        PERFORM exercise_staff.insert_graph(edition, pin_id, graph);
    END IF;

    projection := exercise_staff.materialize_draft(exercise, edition);
    INSERT INTO content_catalog.content_audit_events(actor_id, operation, entity_kind, exercise_id,
                                                     exercise_version_id, revision, request_id)
    VALUES (actor, action::content_catalog.catalog_action, 'EXERCISE', exercise, edition, current_revision, request_id);
    RETURN projection;
END;
$$;

CREATE FUNCTION exercise_staff.list_exercises(actor uuid, expected bigint, page integer, size integer,
                                             search text, state_filter text)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE result jsonb;
BEGIN
    PERFORM exercise_staff.require_access(actor, expected, false);
    IF page IS NULL OR page NOT BETWEEN 0 AND 99 OR size IS NULL OR size NOT BETWEEN 1 AND 50 OR
       (search IS NOT NULL AND (char_length(search) NOT BETWEEN 1 AND 100 OR search ~ '[[:cntrl:]]')) OR
       (state_filter IS NOT NULL AND state_filter NOT IN ('DRAFT', 'FROZEN')) THEN
        RAISE EXCEPTION 'Invalid Exercise search' USING ERRCODE = 'RD001';
    END IF;
    WITH filtered AS MATERIALIZED (
        SELECT x.id, x.slug, x.current_version_id, v.id AS edition_id, v.title, v.state, v.revision
        FROM content_reading.exercises x
        JOIN LATERAL (
            SELECT d.id, d.title, d.state, d.revision FROM content_reading.exercise_versions d
            WHERE d.exercise_id = x.id AND (state_filter IS NULL OR d.state::text = state_filter)
            ORDER BY d.version_no DESC LIMIT 1
        ) v ON true
        WHERE x.archived_at IS NULL AND (search IS NULL OR strpos(lower(v.title), lower(search)) > 0
                                                        OR strpos(lower(x.slug), lower(search)) > 0)
    ), items AS (
        SELECT * FROM filtered ORDER BY slug, id LIMIT size OFFSET page * size
    )
    SELECT jsonb_build_object('data', coalesce((SELECT jsonb_agg(jsonb_build_object(
        'stableId', id, 'editionId', edition_id, 'slug', slug, 'title', title, 'state', state,
        'revision', revision, 'currentVersionId', current_version_id) ORDER BY slug, id) FROM items), '[]'::jsonb),
        'page', jsonb_build_object('number', page, 'size', size, 'totalElements', total,
                                   'totalPages', (total + size - 1) / size))
    INTO result FROM (SELECT count(*) AS total FROM filtered) counted;
    RETURN result;
END;
$$;

REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA exercise_staff FROM PUBLIC;

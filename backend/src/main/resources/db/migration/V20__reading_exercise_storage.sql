-- Private Exercise storage. Guarded commands and role grants are separate.
CREATE TYPE content_reading.exercise_mode AS ENUM ('LEARNING','EXAM');
CREATE TYPE content_reading.question_type AS ENUM (
    'MULTIPLE_CHOICE_SINGLE','TRUE_FALSE_NOT_GIVEN','YES_NO_NOT_GIVEN','SHORT_ANSWER','SENTENCE_COMPLETION'
);
CREATE TYPE content_reading.classification_answer AS ENUM ('TRUE','FALSE','YES','NO','NOT_GIVEN');
REVOKE ALL ON TYPE content_reading.exercise_mode, content_reading.question_type,
    content_reading.classification_answer FROM PUBLIC;

CREATE TABLE content_reading.exercises (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slug text NOT NULL UNIQUE CHECK (char_length(slug) BETWEEN 1 AND 80 AND slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    passage_id uuid NOT NULL REFERENCES content_reading.passages(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    author_id uuid NOT NULL REFERENCES identity.users(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    current_version_id uuid,
    archived_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (id, passage_id)
);
CREATE INDEX exercises_passage_idx ON content_reading.exercises (passage_id);
CREATE INDEX exercises_author_idx ON content_reading.exercises (author_id);

CREATE TABLE content_reading.exercise_versions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    exercise_id uuid NOT NULL,
    passage_id uuid NOT NULL,
    passage_version_id uuid NOT NULL,
    base_version_id uuid,
    version_no integer NOT NULL CHECK (version_no > 0),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    state content_reading.version_state NOT NULL DEFAULT 'DRAFT',
    visibility content_reading.visibility NOT NULL,
    title text NOT NULL CHECK (char_length(title) BETWEEN 1 AND 160 AND btrim(title) <> ''),
    summary text CHECK (char_length(summary) BETWEEN 1 AND 1000 AND btrim(summary) <> ''),
    available_modes content_reading.exercise_mode[] NOT NULL,
    exam_duration_seconds integer,
    frozen_at timestamptz,
    UNIQUE (exercise_id, id),
    UNIQUE (id, passage_version_id),
    UNIQUE (exercise_id, version_no),
    CONSTRAINT exercise_stable_passage_fk FOREIGN KEY (exercise_id, passage_id)
        REFERENCES content_reading.exercises(id, passage_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT exercise_pinned_edition_fk FOREIGN KEY (passage_id, passage_version_id)
        REFERENCES content_reading.passage_versions(passage_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT exercise_version_base_fk FOREIGN KEY (exercise_id, base_version_id)
        REFERENCES content_reading.exercise_versions(exercise_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CHECK (base_version_id IS DISTINCT FROM id),
    CHECK ((state = 'DRAFT') = (frozen_at IS NULL)),
    CHECK (available_modes IN ('{LEARNING}'::content_reading.exercise_mode[],
        '{EXAM}'::content_reading.exercise_mode[], '{LEARNING,EXAM}'::content_reading.exercise_mode[])),
    CHECK (('EXAM' = ANY (available_modes) AND exam_duration_seconds IS NOT NULL
                AND exam_duration_seconds BETWEEN 1 AND 86400)
        OR (NOT ('EXAM' = ANY (available_modes)) AND exam_duration_seconds IS NULL))
);
CREATE UNIQUE INDEX exercise_one_draft_idx ON content_reading.exercise_versions (exercise_id) WHERE state = 'DRAFT';
CREATE INDEX exercise_version_passage_pin_idx ON content_reading.exercise_versions (passage_id, passage_version_id);
CREATE INDEX exercise_version_base_idx ON content_reading.exercise_versions (exercise_id, base_version_id)
    WHERE base_version_id IS NOT NULL;
ALTER TABLE content_reading.exercises ADD CONSTRAINT exercise_current_version_fk
    FOREIGN KEY (id, current_version_id) REFERENCES content_reading.exercise_versions(exercise_id, id)
    ON UPDATE RESTRICT ON DELETE RESTRICT;

CREATE TABLE content_reading.question_groups (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    exercise_version_id uuid NOT NULL REFERENCES content_reading.exercise_versions(id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    position integer NOT NULL CHECK (position > 0),
    instructions text CHECK (char_length(instructions) BETWEEN 1 AND 2000 AND btrim(instructions) <> ''),
    UNIQUE (exercise_version_id, id),
    UNIQUE (exercise_version_id, position)
);
CREATE TABLE content_reading.questions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    exercise_version_id uuid NOT NULL,
    group_id uuid NOT NULL,
    position integer NOT NULL CHECK (position > 0),
    type content_reading.question_type NOT NULL,
    prompt text NOT NULL CHECK (char_length(prompt) BETWEEN 1 AND 2000 AND btrim(prompt) <> ''),
    instructions text CHECK (char_length(instructions) BETWEEN 1 AND 2000 AND btrim(instructions) <> ''),
    points numeric(6,2) NOT NULL CHECK (points BETWEEN 0.01 AND 100.00),
    max_words integer,
    UNIQUE (exercise_version_id, id),
    UNIQUE (group_id, position),
    UNIQUE (id, type),
    CONSTRAINT question_group_edition_fk FOREIGN KEY (exercise_version_id, group_id)
        REFERENCES content_reading.question_groups(exercise_version_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CHECK ((type IN ('SHORT_ANSWER','SENTENCE_COMPLETION') AND max_words IS NOT NULL AND max_words BETWEEN 1 AND 50)
        OR (type NOT IN ('SHORT_ANSWER','SENTENCE_COMPLETION') AND max_words IS NULL))
);
CREATE TABLE content_reading.options (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    question_id uuid NOT NULL REFERENCES content_reading.questions(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    position integer NOT NULL CHECK (position > 0),
    key text NOT NULL CHECK (char_length(key) BETWEEN 1 AND 24 AND key ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    content text NOT NULL CHECK (char_length(content) BETWEEN 1 AND 1000 AND btrim(content) <> ''),
    UNIQUE (question_id, id),
    UNIQUE (question_id, position),
    UNIQUE (question_id, key)
);
CREATE TABLE content_reading.marking (
    question_id uuid PRIMARY KEY,
    type content_reading.question_type NOT NULL,
    correct_option_id uuid,
    enum_value content_reading.classification_answer,
    accepted_answers jsonb,
    case_sensitive boolean,
    CONSTRAINT marking_question_type_fk FOREIGN KEY (question_id, type)
        REFERENCES content_reading.questions(id, type) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT marking_correct_option_fk FOREIGN KEY (question_id, correct_option_id)
        REFERENCES content_reading.options(question_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT marking_typed_value_ck CHECK (
        (type = 'MULTIPLE_CHOICE_SINGLE' AND correct_option_id IS NOT NULL AND enum_value IS NULL
            AND accepted_answers IS NULL AND case_sensitive IS NULL)
        OR (type IN ('TRUE_FALSE_NOT_GIVEN','YES_NO_NOT_GIVEN') AND correct_option_id IS NULL AND enum_value IS NOT NULL
            AND ((type = 'TRUE_FALSE_NOT_GIVEN' AND enum_value IN ('TRUE','FALSE','NOT_GIVEN'))
                OR (type = 'YES_NO_NOT_GIVEN' AND enum_value IN ('YES','NO','NOT_GIVEN')))
            AND accepted_answers IS NULL AND case_sensitive IS NULL)
        OR (type IN ('SHORT_ANSWER','SENTENCE_COMPLETION') AND correct_option_id IS NULL AND enum_value IS NULL
            AND case_sensitive IS NOT NULL AND CASE WHEN jsonb_typeof(accepted_answers) = 'array' THEN
                jsonb_array_length(accepted_answers) BETWEEN 1 AND 12
                AND NOT jsonb_path_exists(accepted_answers, '$[*] ? (@.type() != "string")')
                AND NOT jsonb_path_exists(accepted_answers, '$[*] ? (@ like_regex "^\\s*$")')
                ELSE false END)
    )
);
CREATE TABLE content_reading.explanations (
    question_id uuid PRIMARY KEY REFERENCES content_reading.questions(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    explanation text NOT NULL CHECK (char_length(explanation) BETWEEN 1 AND 4000 AND btrim(explanation) <> '')
);
CREATE TABLE content_reading.evidence (
    exercise_version_id uuid NOT NULL,
    question_id uuid NOT NULL,
    passage_version_id uuid NOT NULL,
    paragraph_id uuid NOT NULL,
    locator text CHECK (char_length(locator) BETWEEN 1 AND 240 AND btrim(locator) <> ''),
    UNIQUE NULLS NOT DISTINCT (exercise_version_id, question_id, passage_version_id, paragraph_id, locator),
    CONSTRAINT evidence_question_edition_fk FOREIGN KEY (exercise_version_id, question_id)
        REFERENCES content_reading.questions(exercise_version_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT evidence_exercise_pin_fk FOREIGN KEY (exercise_version_id, passage_version_id)
        REFERENCES content_reading.exercise_versions(id, passage_version_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT evidence_passage_paragraph_fk FOREIGN KEY (passage_version_id, paragraph_id)
        REFERENCES content_reading.paragraphs(passage_version_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT
);
CREATE INDEX evidence_passage_paragraph_idx ON content_reading.evidence (passage_version_id, paragraph_id);
CREATE INDEX evidence_exercise_pin_idx ON content_reading.evidence (exercise_version_id, passage_version_id);

CREATE FUNCTION content_reading.guard_exercise_identity() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND (NEW.id <> OLD.id OR NEW.passage_id <> OLD.passage_id OR NEW.author_id <> OLD.author_id) THEN
        RAISE EXCEPTION 'Exercise identity is immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.current_version_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM content_reading.exercise_versions v
        WHERE v.id = NEW.current_version_id AND v.exercise_id = NEW.id AND v.state = 'FROZEN'
    ) THEN
        RAISE EXCEPTION 'Exercise current edition must belong to its root and be frozen' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION content_reading.guard_exercise_version() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF TG_OP <> 'INSERT' AND OLD.state = 'FROZEN' THEN
        RAISE EXCEPTION 'Frozen Exercise edition is immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    IF TG_OP = 'UPDATE' AND (NEW.id <> OLD.id OR NEW.exercise_id <> OLD.exercise_id OR NEW.passage_id <> OLD.passage_id
        OR NEW.version_no <> OLD.version_no OR NEW.base_version_id IS DISTINCT FROM OLD.base_version_id) THEN
        RAISE EXCEPTION 'Exercise edition identity and lineage are immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' AND (NEW.state <> 'DRAFT' OR (NEW.base_version_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM content_reading.exercise_versions v
        WHERE v.id = NEW.base_version_id AND v.exercise_id = NEW.exercise_id AND v.state = 'FROZEN'
    ))) THEN
        RAISE EXCEPTION 'New Exercise edition must be a draft with valid lineage' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION content_reading.guard_exercise_child() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    edition uuid;
    related_question uuid;
    edition_state content_reading.version_state;
BEGIN
    IF TG_TABLE_NAME IN ('question_groups','questions','evidence') THEN
        IF TG_OP = 'UPDATE' AND OLD.exercise_version_id <> NEW.exercise_version_id THEN
            RAISE EXCEPTION 'Exercise child cannot move editions' USING ERRCODE = '23514';
        END IF;
        edition := CASE WHEN TG_OP = 'DELETE' THEN OLD.exercise_version_id ELSE NEW.exercise_version_id END;
    ELSE
        related_question := CASE WHEN TG_OP = 'DELETE' THEN OLD.question_id ELSE NEW.question_id END;
        SELECT q.exercise_version_id INTO edition FROM content_reading.questions q WHERE q.id = related_question;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF TG_TABLE_NAME IN ('question_groups','questions','options') THEN
            IF OLD.id <> NEW.id THEN
                RAISE EXCEPTION 'Exercise child identity is immutable' USING ERRCODE = '23514';
            END IF;
        END IF;
        IF TG_TABLE_NAME = 'questions' THEN
            IF OLD.group_id <> NEW.group_id THEN
                RAISE EXCEPTION 'Exercise question cannot move groups' USING ERRCODE = '23514';
            END IF;
        ELSIF TG_TABLE_NAME <> 'question_groups' THEN
            IF OLD.question_id <> NEW.question_id THEN
                RAISE EXCEPTION 'Exercise child cannot move questions' USING ERRCODE = '23514';
            END IF;
        END IF;
    END IF;

    SELECT v.state INTO edition_state FROM content_reading.exercise_versions v WHERE v.id = edition FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Exercise child has no visible edition' USING ERRCODE = '23503';
    END IF;
    IF edition_state = 'FROZEN' THEN
        RAISE EXCEPTION 'Frozen Exercise graph is immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER exercise_identity_guard BEFORE INSERT OR UPDATE ON content_reading.exercises
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_identity();
CREATE TRIGGER exercise_version_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.exercise_versions
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_version();
CREATE TRIGGER exercise_group_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.question_groups
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();
CREATE TRIGGER exercise_question_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.questions
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();
CREATE TRIGGER exercise_option_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.options
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();
CREATE TRIGGER exercise_marking_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.marking
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();
CREATE TRIGGER exercise_explanation_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.explanations
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();
CREATE TRIGGER exercise_evidence_guard BEFORE INSERT OR UPDATE OR DELETE ON content_reading.evidence
FOR EACH ROW EXECUTE FUNCTION content_reading.guard_exercise_child();

REVOKE EXECUTE ON FUNCTION content_reading.guard_exercise_identity(), content_reading.guard_exercise_version(),
    content_reading.guard_exercise_child() FROM PUBLIC;
REVOKE ALL ON TABLE content_reading.exercises, content_reading.exercise_versions, content_reading.question_groups,
    content_reading.questions, content_reading.options, content_reading.marking, content_reading.explanations,
    content_reading.evidence FROM PUBLIC;

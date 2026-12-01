-- V22-based fixture for receipt integrity. Apply only in a disposable test database.
BEGIN;
CREATE SCHEMA IF NOT EXISTS publication_fixture;
REVOKE ALL ON SCHEMA publication_fixture FROM PUBLIC;

CREATE TABLE publication_fixture.receipts (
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

CREATE TABLE publication_fixture.receipt_members (
    operation_id uuid NOT NULL,
    passage_version_id uuid NOT NULL,
    exercise_id uuid NOT NULL,
    exercise_version_id uuid NOT NULL,
    PRIMARY KEY (operation_id, exercise_id),
    FOREIGN KEY (operation_id, passage_version_id) REFERENCES publication_fixture.receipts (operation_id, passage_version_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (exercise_id, exercise_version_id) REFERENCES content_reading.exercise_versions (exercise_id, id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (exercise_version_id, passage_version_id) REFERENCES content_reading.exercise_versions (id, passage_version_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE FUNCTION publication_fixture.immutable_receipt() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    RAISE EXCEPTION 'Publication receipts are append-only' USING ERRCODE = '23514';
END
$guard$;

CREATE FUNCTION publication_fixture.require_frozen_receipt_edition() RETURNS trigger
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

CREATE FUNCTION publication_fixture.require_complete_receipt() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $guard$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM publication_fixture.receipts AS receipt
        WHERE receipt.operation_id = NEW.operation_id
          AND receipt.member_count = (
              SELECT count(*) FROM publication_fixture.receipt_members AS member
              WHERE member.operation_id = receipt.operation_id
          )
    ) THEN
        RAISE EXCEPTION 'Publication receipt membership is incomplete or has changed' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END
$guard$;

CREATE TRIGGER immutable_receipt BEFORE UPDATE OR DELETE ON publication_fixture.receipts
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.immutable_receipt();
CREATE TRIGGER immutable_receipt_member BEFORE UPDATE OR DELETE ON publication_fixture.receipt_members
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.immutable_receipt();
CREATE TRIGGER receipt_frozen_edition BEFORE INSERT ON publication_fixture.receipts
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.require_frozen_receipt_edition();
CREATE TRIGGER receipt_member_frozen_edition BEFORE INSERT ON publication_fixture.receipt_members
    FOR EACH ROW EXECUTE FUNCTION publication_fixture.require_frozen_receipt_edition();
CREATE CONSTRAINT TRIGGER receipt_complete AFTER INSERT ON publication_fixture.receipts
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION publication_fixture.require_complete_receipt();
CREATE CONSTRAINT TRIGGER receipt_members_complete AFTER INSERT ON publication_fixture.receipt_members
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION publication_fixture.require_complete_receipt();

-- Internal projection. Its caller must authorize the reader and hold the account fence.
CREATE FUNCTION publication_fixture.receipt_result(
    requested_kind text, requested_root uuid, requested_operation uuid, requesting_actor uuid
) RETURNS jsonb
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp SET timezone = 'UTC' AS $result$
    WITH exact_receipt AS (
        SELECT receipt.operation_id, coalesce(receipt.passage_id, receipt.exercise_id) AS stable_id,
            coalesce(p.id, e.id) AS edition_id, coalesce(p.frozen_at, e.frozen_at) AS frozen_at,
            coalesce(p.revision, e.revision) AS revision, receipt.member_count
        FROM publication_fixture.receipts AS receipt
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
            FROM publication_fixture.receipt_members AS member
            JOIN content_reading.exercise_versions AS v
              ON (v.exercise_id, v.id) = (member.exercise_id, member.exercise_version_id)
            WHERE member.operation_id = receipt.operation_id
        )) ELSE '{}'::jsonb END
    FROM exact_receipt AS receipt
$result$;

CREATE FUNCTION publication_fixture.receipt_replay(
    requested_kind text, requested_root uuid, requested_operation uuid, requesting_actor uuid,
    requested_encoder_version smallint, requested_digest bytea
) RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = pg_catalog, pg_temp AS $replay$
DECLARE
    stored_version smallint;
    stored_digest bytea;
BEGIN
    SELECT receipt.encoder_version, receipt.intent_digest INTO stored_version, stored_digest
    FROM publication_fixture.receipts AS receipt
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
    RETURN publication_fixture.receipt_result(requested_kind, requested_root, requested_operation, requesting_actor);
END
$replay$;

REVOKE ALL ON publication_fixture.receipts, publication_fixture.receipt_members FROM PUBLIC;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA publication_fixture FROM PUBLIC;
COMMIT;

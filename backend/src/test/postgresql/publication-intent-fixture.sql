-- Disposable PostgreSQL fixture for G01 interoperability.
BEGIN;
CREATE SCHEMA IF NOT EXISTS publication_fixture;
REVOKE ALL ON SCHEMA publication_fixture FROM PUBLIC;

CREATE FUNCTION publication_fixture.intent_v1(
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

REVOKE ALL ON FUNCTION publication_fixture.intent_v1(text, uuid, uuid, bigint, uuid, text, jsonb) FROM PUBLIC;
COMMIT;

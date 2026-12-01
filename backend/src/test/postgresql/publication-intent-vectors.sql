BEGIN;
CREATE TEMP TABLE vectors (
    label text PRIMARY KEY, kind text, root_id uuid, edition_id uuid, revision bigint, pointer text,
    title text, bundle jsonb, expected_bytes text, expected_digest text
) ON COMMIT DROP;

\copy vectors FROM '/tmp/m24-publication-intent-v1.tsv' WITH (FORMAT csv, DELIMITER E'\t', QUOTE E'\x01')

DO $verify$
DECLARE
    vector record;
    actual bytea;
BEGIN
    IF (SELECT count(*) FROM vectors) <> 12 THEN
        RAISE EXCEPTION 'Unexpected publication vector count';
    END IF;
    FOR vector IN SELECT * FROM vectors ORDER BY label LOOP
        actual := publication_fixture.intent_v1(vector.kind, vector.root_id, vector.edition_id, vector.revision,
            nullif(vector.pointer, '-')::uuid, vector.title, vector.bundle);
        IF encode(actual, 'hex') IS DISTINCT FROM vector.expected_bytes
           OR encode(sha256(actual), 'hex') IS DISTINCT FROM vector.expected_digest THEN
            RAISE EXCEPTION 'G01 publication vector failed: %', vector.label;
        END IF;
    END LOOP;

    SELECT * INTO STRICT vector FROM vectors WHERE label = 'bundle';
    BEGIN
        PERFORM publication_fixture.intent_v1(vector.kind, vector.root_id, vector.edition_id, vector.revision,
            NULL, vector.title, vector.bundle || (vector.bundle->0));
        RAISE EXCEPTION 'Duplicate bundle stable ID accepted';
    EXCEPTION WHEN invalid_parameter_value THEN
        NULL;
    END;
    BEGIN
        PERFORM publication_fixture.intent_v1('EXERCISE', vector.root_id, vector.edition_id, vector.revision,
            NULL, vector.title, vector.bundle);
        RAISE EXCEPTION 'Exercise bundle accepted';
    EXCEPTION WHEN invalid_parameter_value THEN
        NULL;
    END;

    RAISE NOTICE 'G01 PostgreSQL matched 12 canonical byte and SHA-256 vectors and rejected both invalid bundles';
END
$verify$;
ROLLBACK;

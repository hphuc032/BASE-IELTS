-- M2.5 fixture-only projection boundary. The migration creates no login and grants no caller access.
CREATE SCHEMA public_projection;
REVOKE ALL ON SCHEMA public_projection FROM PUBLIC;

-- Invoker views retain the projector owner's base-column permission checks.
CREATE VIEW public_projection.eligible_passage WITH (security_invoker = true) AS
SELECT p.id, p.slug, v.id AS edition_id, v.title, v.summary, v.topic_id, v.frozen_at
FROM content_reading.passages p
JOIN content_reading.passage_versions v ON v.passage_id = p.id AND v.id = p.current_version_id
WHERE p.archived_at IS NULL AND v.state = 'FROZEN' AND v.visibility = 'PUBLIC';

CREATE VIEW public_projection.eligible_exercise WITH (security_invoker = true) AS
SELECT e.id, e.slug, e.passage_id, v.title, v.summary, v.available_modes, v.exam_duration_seconds, v.frozen_at
FROM content_reading.exercises e
JOIN content_reading.exercise_versions v
    ON v.exercise_id = e.id AND v.id = e.current_version_id AND v.passage_id = e.passage_id
JOIN public_projection.eligible_passage p ON p.id = e.passage_id AND p.edition_id = v.passage_version_id
WHERE e.archived_at IS NULL AND v.state = 'FROZEN' AND v.visibility = 'PUBLIC';

CREATE VIEW public_projection.active_level WITH (security_invoker = true) AS
SELECT l.id, l.course_id, l.code, l.name, l.description, l.display_order
FROM content_catalog.course_level l JOIN content_catalog.course c ON c.id = l.course_id
WHERE l.status = 'ACTIVE' AND c.status = 'ACTIVE';

CREATE VIEW public_projection.active_lesson WITH (security_invoker = true) AS
SELECT l.id, l.level_id, l.slug, l.title, l.description, l.display_order
FROM content_catalog.reading_lesson l JOIN public_projection.active_level parent ON parent.id = l.level_id
WHERE l.status = 'ACTIVE';

CREATE FUNCTION public_projection.check_page(page integer, size integer, q text) RETURNS void
LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF page IS NULL OR page NOT BETWEEN 0 AND 99 OR size IS NULL OR size NOT BETWEEN 1 AND 50
       OR (q IS NOT NULL AND char_length(q) NOT BETWEEN 1 AND 100) THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
END
$$;

CREATE FUNCTION public_projection.page_data(page integer, size integer, total bigint) RETURNS jsonb
LANGUAGE sql IMMUTABLE STRICT SET search_path = pg_catalog, pg_temp AS $$
    SELECT jsonb_build_object('number', $1, 'size', $2, 'totalElements', $3,
                              'totalPages', $3 / $2 + CASE WHEN $3 % $2 = 0 THEN 0 ELSE 1 END)
$$;


CREATE FUNCTION public_projection.catalog_courses(page integer, size integer, q text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($1, $2, $3);
    RETURN (
        WITH filtered AS MATERIALIZED (
            SELECT c.id, c.slug, c.title, c.description, c.display_order
            FROM content_catalog.course c
            WHERE c.status = 'ACTIVE' AND ($3 IS NULL
          OR strpos(lower(c.slug COLLATE pg_catalog.pg_c_utf8), lower($3 COLLATE pg_catalog.pg_c_utf8)) > 0
          OR strpos(lower(c.title COLLATE pg_catalog.pg_c_utf8), lower($3 COLLATE pg_catalog.pg_c_utf8)) > 0)
        ), items AS (
            SELECT * FROM filtered
            ORDER BY display_order, id LIMIT $2 OFFSET $1 * $2
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'slug', i.slug, 'title', i.title,
                               'description', i.description, 'displayOrder', i.display_order) ORDER BY i.display_order, i.id), '[]'::jsonb) AS data
            FROM items i
        )
        SELECT jsonb_build_object('data', page_rows.data,
            'page', public_projection.page_data($1, $2, (SELECT count(*) FROM filtered)))
        FROM page_rows

    );
END
$$;


CREATE FUNCTION public_projection.catalog_levels(course_id uuid, page integer, size integer, q text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($2, $3, $4);
    IF $1 IS NULL THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        WITH filtered AS MATERIALIZED (
            SELECT l.id, l.code, l.name, l.description, l.display_order
            FROM public_projection.active_level l
            WHERE l.course_id = $1 AND ($4 IS NULL
          OR strpos(lower(l.code COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0
          OR strpos(lower(l.name COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0)
        ), items AS (
            SELECT * FROM filtered
            ORDER BY display_order, id LIMIT $3 OFFSET $2 * $3
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'code', i.code, 'name', i.name,
                               'description', i.description, 'displayOrder', i.display_order) ORDER BY i.display_order, i.id), '[]'::jsonb) AS data
            FROM items i
        )
        SELECT jsonb_build_object('data', page_rows.data,
            'page', public_projection.page_data($2, $3, (SELECT count(*) FROM filtered)))
        FROM page_rows
        WHERE EXISTS (SELECT 1 FROM content_catalog.course c WHERE c.id = $1 AND c.status = 'ACTIVE')

    );
END
$$;


CREATE FUNCTION public_projection.catalog_lessons(level_id uuid, page integer, size integer, q text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($2, $3, $4);
    IF $1 IS NULL THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        WITH filtered AS MATERIALIZED (
            SELECT l.id, l.slug, l.title, l.description, l.display_order
            FROM public_projection.active_lesson l
            WHERE l.level_id = $1 AND ($4 IS NULL
          OR strpos(lower(l.slug COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0
          OR strpos(lower(l.title COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0)
        ), items AS (
            SELECT * FROM filtered
            ORDER BY display_order, id LIMIT $3 OFFSET $2 * $3
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'slug', i.slug, 'title', i.title,
                               'description', i.description, 'displayOrder', i.display_order) ORDER BY i.display_order, i.id), '[]'::jsonb) AS data
            FROM items i
        )
        SELECT jsonb_build_object('data', page_rows.data,
            'page', public_projection.page_data($2, $3, (SELECT count(*) FROM filtered)))
        FROM page_rows
        WHERE EXISTS (SELECT 1 FROM public_projection.active_level l WHERE l.id = $1)

    );
END
$$;


CREATE FUNCTION public_projection.lesson_reading(lesson_id uuid, page integer, size integer) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($2, $3, NULL);
    IF $1 IS NULL THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        WITH lesson AS (
            SELECT l.id, l.slug, l.title, l.description, l.display_order
            FROM public_projection.active_lesson l WHERE l.id = $1
        ), filtered AS MATERIALIZED (
            SELECT p.id, p.slug, p.title, p.summary, p.topic_id, placement.position
            FROM lesson l
            JOIN content_reading.placement placement ON placement.lesson_id = l.id
            JOIN public_projection.eligible_passage p ON p.id = placement.passage_id
        ), items AS (
            SELECT * FROM filtered ORDER BY position, id LIMIT $3 OFFSET $2 * $3
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'slug', i.slug, 'title', i.title, 'summary', i.summary,
                               'topic', CASE WHEN t.id IS NULL THEN NULL ELSE jsonb_build_object('id', t.id, 'slug', t.slug, 'name', t.label) END) ORDER BY i.position, i.id), '[]'::jsonb) AS passages
            FROM items i LEFT JOIN content_reading.topics t ON t.id = i.topic_id
        )
        SELECT jsonb_build_object('data', jsonb_build_object('lesson', jsonb_build_object('id', l.id, 'slug', l.slug, 'title', l.title,
                               'description', l.description, 'displayOrder', l.display_order),
            'passages', page_rows.passages),
            'page', public_projection.page_data($2, $3, (SELECT count(*) FROM filtered)))
        FROM lesson l CROSS JOIN page_rows
    );
END
$$;


CREATE FUNCTION public_projection.passage_list(page integer, size integer, q text, topic_id uuid) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($1, $2, $3);
    RETURN (
        WITH filtered AS MATERIALIZED (
            SELECT p.id, p.slug, p.title, p.summary, p.topic_id, p.frozen_at
            FROM public_projection.eligible_passage p
            WHERE ($4 IS NULL OR p.topic_id = $4) AND ($3 IS NULL
          OR strpos(lower(p.slug COLLATE pg_catalog.pg_c_utf8), lower($3 COLLATE pg_catalog.pg_c_utf8)) > 0
          OR strpos(lower(p.title COLLATE pg_catalog.pg_c_utf8), lower($3 COLLATE pg_catalog.pg_c_utf8)) > 0)
        ), items AS (
            SELECT * FROM filtered
            ORDER BY frozen_at DESC, id LIMIT $2 OFFSET $1 * $2
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'slug', i.slug, 'title', i.title, 'summary', i.summary,
                               'topic', CASE WHEN t.id IS NULL THEN NULL ELSE jsonb_build_object('id', t.id, 'slug', t.slug, 'name', t.label) END) ORDER BY i.frozen_at DESC, i.id), '[]'::jsonb) AS data
            FROM items i LEFT JOIN content_reading.topics t ON t.id = i.topic_id
        )
        SELECT jsonb_build_object('data', page_rows.data,
            'page', public_projection.page_data($1, $2, (SELECT count(*) FROM filtered)))
        FROM page_rows

    );
END
$$;


CREATE FUNCTION public_projection.passage_detail_by_id(id uuid) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF $1 IS NULL THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        SELECT jsonb_build_object('data', jsonb_build_object('id', p.id, 'slug', p.slug, 'title', p.title, 'summary', p.summary,
                               'topic', CASE WHEN t.id IS NULL THEN NULL ELSE jsonb_build_object('id', t.id, 'slug', t.slug, 'name', t.label) END) ||
            jsonb_build_object('paragraphs', coalesce((
                SELECT jsonb_agg(jsonb_build_object('heading', b.heading, 'body', b.body) ORDER BY b.position)
                FROM content_reading.paragraphs b WHERE b.passage_version_id = p.edition_id
            ), '[]'::jsonb)))
        FROM public_projection.eligible_passage p LEFT JOIN content_reading.topics t ON t.id = p.topic_id
        WHERE p.id = $1
    );
END
$$;


CREATE FUNCTION public_projection.passage_detail_by_slug(slug text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF $1 IS NULL OR char_length($1) NOT BETWEEN 1 AND 80 OR $1 COLLATE pg_catalog."C" !~ '^[a-z0-9]+(-[a-z0-9]+)*$' THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        SELECT jsonb_build_object('data', jsonb_build_object('id', p.id, 'slug', p.slug, 'title', p.title, 'summary', p.summary,
                               'topic', CASE WHEN t.id IS NULL THEN NULL ELSE jsonb_build_object('id', t.id, 'slug', t.slug, 'name', t.label) END) ||
            jsonb_build_object('paragraphs', coalesce((
                SELECT jsonb_agg(jsonb_build_object('heading', b.heading, 'body', b.body) ORDER BY b.position)
                FROM content_reading.paragraphs b WHERE b.passage_version_id = p.edition_id
            ), '[]'::jsonb)))
        FROM public_projection.eligible_passage p LEFT JOIN content_reading.topics t ON t.id = p.topic_id
        WHERE p.slug = $1
    );
END
$$;


CREATE FUNCTION public_projection.exercise_list(passage_id uuid, page integer, size integer, q text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    PERFORM public_projection.check_page($2, $3, $4);
    RETURN (
        WITH filtered AS MATERIALIZED (
            SELECT e.id, e.slug, e.title, e.summary, e.available_modes, e.exam_duration_seconds, e.frozen_at
            FROM public_projection.eligible_exercise e
            WHERE ($1 IS NULL OR e.passage_id = $1) AND ($4 IS NULL
          OR strpos(lower(e.slug COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0
          OR strpos(lower(e.title COLLATE pg_catalog.pg_c_utf8), lower($4 COLLATE pg_catalog.pg_c_utf8)) > 0)
        ), items AS (
            SELECT * FROM filtered
            ORDER BY frozen_at DESC, id LIMIT $3 OFFSET $2 * $3
        ), page_rows AS (
            SELECT coalesce(jsonb_agg(
                jsonb_build_object('id', i.id, 'slug', i.slug, 'title', i.title, 'summary', i.summary,
                               'modes', i.available_modes, 'examDurationSeconds', i.exam_duration_seconds) ORDER BY i.frozen_at DESC, i.id), '[]'::jsonb) AS data
            FROM items i
        )
        SELECT jsonb_build_object('data', page_rows.data,
            'page', public_projection.page_data($2, $3, (SELECT count(*) FROM filtered)))
        FROM page_rows
        WHERE $1 IS NULL OR EXISTS (SELECT 1 FROM public_projection.eligible_passage p WHERE p.id = $1)

    );
END
$$;


CREATE FUNCTION public_projection.exercise_detail_by_id(id uuid) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF $1 IS NULL THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        SELECT jsonb_build_object('data', jsonb_build_object('id', e.id, 'slug', e.slug, 'title', e.title, 'summary', e.summary,
                               'modes', e.available_modes, 'examDurationSeconds', e.exam_duration_seconds))
        FROM public_projection.eligible_exercise e WHERE e.id = $1
    );
END
$$;


CREATE FUNCTION public_projection.exercise_detail_by_slug(slug text) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF $1 IS NULL OR char_length($1) NOT BETWEEN 1 AND 80 OR $1 COLLATE pg_catalog."C" !~ '^[a-z0-9]+(-[a-z0-9]+)*$' THEN
        RAISE EXCEPTION 'Invalid public projection arguments' USING ERRCODE = 'PP001';
    END IF;
    RETURN (
        SELECT jsonb_build_object('data', jsonb_build_object('id', e.id, 'slug', e.slug, 'title', e.title, 'summary', e.summary,
                               'modes', e.available_modes, 'examDurationSeconds', e.exam_duration_seconds))
        FROM public_projection.eligible_exercise e WHERE e.slug = $1
    );
END
$$;

REVOKE ALL ON ALL TABLES IN SCHEMA public_projection FROM PUBLIC;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA public_projection FROM PUBLIC;

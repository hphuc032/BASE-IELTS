package com.baseielts.platform.content.publicprojection;

import com.fasterxml.jackson.databind.JavaType;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import static com.baseielts.platform.content.publicprojection.PublicDtos.*;
import static com.baseielts.platform.content.publicprojection.PublicProjectionJson.type;
import static com.baseielts.platform.content.publicprojection.PublicReadInput.*;

final class PublicQuery {
    enum Read {
        COURSES("catalog_courses(?::integer,?::integer,?::text)", type(Page.class, Course.class), true, true),
        LEVELS("catalog_levels(?::uuid,?::integer,?::integer,?::text)", type(Page.class, Level.class), true, true),
        LESSONS("catalog_lessons(?::uuid,?::integer,?::integer,?::text)", type(Page.class, Lesson.class), true, true),
        LESSON_READING("lesson_reading(?::uuid,?::integer,?::integer)", type(LessonPage.class), true, false),
        PASSAGES("passage_list(?::integer,?::integer,?::text,?::uuid)", type(Page.class, PassageSummary.class), true, true),
        PASSAGE_ID("passage_detail_by_id(?::uuid)", type(Item.class, Passage.class), false, false),
        PASSAGE_SLUG("passage_detail_by_slug(?::text)", type(Item.class, Passage.class), false, false),
        EXERCISES("exercise_list(?::uuid,?::integer,?::integer,?::text)", type(Page.class, Exercise.class), true, true),
        PASSAGE_EXERCISES("exercise_list(?::uuid,?::integer,?::integer,?::text)", type(Page.class, Exercise.class), true, true),
        EXERCISE_ID("exercise_detail_by_id(?::uuid)", type(Item.class, Exercise.class), false, false),
        EXERCISE_SLUG("exercise_detail_by_slug(?::text)", type(Item.class, Exercise.class), false, false);

        final String sql;
        final JavaType projection;
        final boolean paginated;
        final boolean searchable;

        Read(String call, JavaType projection, boolean paginated, boolean searchable) {
            this.sql = "with projected as materialized (select public_projection." + call + "::text as payload) "
                    + "select case when payload is null then null when octet_length(payload) <= "
                    + PublicProjectionJson.MAX_BYTES + " then payload else '!' end from projected";
            this.projection = projection;
            this.paginated = paginated;
            this.searchable = searchable;
        }

        boolean allowsMissing() {
            return switch (this) {
                case COURSES, PASSAGES, EXERCISES -> false;
                default -> true;
            };
        }
    }

    private static final Comparator<Ordered> CATALOG_ORDER = Comparator.comparingInt(Ordered::displayOrder)
            .thenComparing(item -> item.id().toString());

    final Read read;
    private final UUID id;
    private final String slug;
    private final PageRequest page;

    private PublicQuery(Read read, UUID id, String slug, PageRequest page) {
        this.read = read;
        this.id = id;
        this.slug = slug;
        this.page = page;
    }

    static PublicQuery parse(Read read, String target, Map<String, String[]> parameters) {
        UUID id = switch (read) {
            case LEVELS, LESSONS, LESSON_READING, PASSAGE_ID, PASSAGE_EXERCISES, EXERCISE_ID -> uuid(target);
            default -> null;
        };
        String slug = switch (read) {
            case PASSAGE_SLUG, EXERCISE_SLUG -> slug(target);
            default -> null;
        };
        if (target != null && id == null && slug == null) throw PublicDtos.invalid();
        if (!read.paginated) {
            noFilters(parameters);
            return new PublicQuery(read, id, slug, null);
        }
        var page = page(parameters, read.searchable, read == Read.PASSAGES);
        return new PublicQuery(read, id, slug, page);
    }

    Object[] parameters() {
        return switch (read) {
            case COURSES -> new Object[] {page.number(), page.size(), page.search()};
            case LEVELS, LESSONS, EXERCISES, PASSAGE_EXERCISES ->
                    new Object[] {id, page.number(), page.size(), page.search()};
            case LESSON_READING -> new Object[] {id, page.number(), page.size()};
            case PASSAGES -> new Object[] {page.number(), page.size(), page.search(), page.topic()};
            case PASSAGE_ID, EXERCISE_ID -> new Object[] {id};
            case PASSAGE_SLUG, EXERCISE_SLUG -> new Object[] {slug};
        };
    }

    void verify(Object result) {
        switch (result) {
            case Page<?> list -> verifyPage(list.page(), list.data());
            case LessonPage lesson -> {
                if (!id.equals(lesson.data().lesson().id())) throw PublicDtos.invalid();
                verifyPage(lesson.page(), lesson.data().passages());
            }
            case Item<?> item -> {
                switch (item.data()) {
                    case Passage passage -> verifyDetail(passage.id(), passage.slug());
                    case Exercise exercise -> verifyDetail(exercise.id(), exercise.slug());
                    default -> throw PublicDtos.invalid();
                }
            }
            default -> throw PublicDtos.invalid();
        }
    }

    private void verifyPage(PageMetadata sent, java.util.List<?> items) {
        if (page == null || sent.number() != page.number() || sent.size() != page.size()) throw PublicDtos.invalid();
        var ids = new HashSet<UUID>();
        Ordered previous = null;
        for (Object item : items) {
            UUID itemId = switch (item) {
                case Ordered current -> current.id();
                case PassageSummary passage -> {
                    if (page.topic() != null && (passage.topic() == null || !page.topic().equals(passage.topic().id()))) {
                        throw PublicDtos.invalid();
                    }
                    yield passage.id();
                }
                case Exercise exercise -> exercise.id();
                default -> throw PublicDtos.invalid();
            };
            if (!ids.add(itemId)) throw PublicDtos.invalid();
            if (item instanceof Ordered current) {
                if (previous != null && CATALOG_ORDER.compare(previous, current) >= 0) throw PublicDtos.invalid();
                previous = current;
            }
        }
    }

    private void verifyDetail(UUID actualId, String actualSlug) {
        if ((id != null && !id.equals(actualId)) || (slug != null && !slug.equals(actualSlug))) {
            throw PublicDtos.invalid();
        }
    }
}

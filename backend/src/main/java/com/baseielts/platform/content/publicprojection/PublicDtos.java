package com.baseielts.platform.content.publicprojection;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

final class PublicDtos {
    private PublicDtos() {}

    record Course(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug,
                  @JsonProperty("title") String title, @JsonProperty("description") String description,
                  @JsonProperty("displayOrder") int displayOrder) implements Ordered {
        Course { catalog(id, slug, title, description, displayOrder, 80); }
    }

    record Level(@JsonProperty("id") UUID id, @JsonProperty("code") String code,
                 @JsonProperty("name") String name, @JsonProperty("description") String description,
                 @JsonProperty("displayOrder") int displayOrder) implements Ordered {
        Level { catalog(id, code, name, description, displayOrder, 32); }
    }

    record Lesson(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug,
                  @JsonProperty("title") String title, @JsonProperty("description") String description,
                  @JsonProperty("displayOrder") int displayOrder) implements Ordered {
        Lesson { catalog(id, slug, title, description, displayOrder, 80); }
    }

    interface Ordered {
        UUID id();
        int displayOrder();
    }

    record Topic(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug, @JsonProperty("name") String name) {
        Topic { identity(id, slug, name); }
    }

    record PassageSummary(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug,
                          @JsonProperty("title") String title, @JsonProperty("summary") String summary,
                          @JsonProperty("topic") Topic topic) {
        PassageSummary {
            identity(id, slug, title);
            optionalText(summary);
        }
    }

    record Paragraph(@JsonProperty("heading") String heading, @JsonProperty("body") String body) {
        Paragraph {
            optionalText(heading);
            requiredText(body);
        }
    }

    record Passage(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug,
                   @JsonProperty("title") String title, @JsonProperty("summary") String summary,
                   @JsonProperty("topic") Topic topic, @JsonProperty("paragraphs") List<Paragraph> paragraphs) {
        Passage {
            identity(id, slug, title);
            optionalText(summary);
            paragraphs = List.copyOf(paragraphs);
        }
    }

    enum Mode { LEARNING, EXAM }

    record Exercise(@JsonProperty("id") UUID id, @JsonProperty("slug") String slug,
                    @JsonProperty("title") String title, @JsonProperty("summary") String summary,
                    @JsonProperty("modes") List<Mode> modes, @JsonProperty("examDurationSeconds") Integer examDurationSeconds) {
        Exercise {
            identity(id, slug, title);
            optionalText(summary);
            modes = List.copyOf(modes);
            if (!modes.equals(List.of(Mode.LEARNING)) && !modes.equals(List.of(Mode.EXAM))
                    && !modes.equals(List.of(Mode.LEARNING, Mode.EXAM))) {
                throw invalid();
            }
            if (modes.contains(Mode.EXAM) ? examDurationSeconds == null || examDurationSeconds < 1
                    || examDurationSeconds > 86_400 : examDurationSeconds != null) {
                throw invalid();
            }
        }
    }

    record Item<T>(@JsonProperty("data") T data) {
        Item { if (data == null) throw invalid(); }
    }

    record Page<T>(@JsonProperty("data") List<T> data, @JsonProperty("page") PageMetadata page) {
        Page {
            data = List.copyOf(data);
            verifyCount(data.size(), page);
        }
    }

    record PageMetadata(@JsonProperty("number") int number, @JsonProperty("size") int size,
                        @JsonProperty("totalElements") long totalElements, @JsonProperty("totalPages") long totalPages) {
        PageMetadata {
            if (number < 0 || number > 99 || size < 1 || size > 50 || totalElements < 0
                    || totalPages != totalElements / size + (totalElements % size == 0 ? 0 : 1)) {
                throw invalid();
            }
        }
    }

    record LessonReading(@JsonProperty("lesson") Lesson lesson, @JsonProperty("passages") List<PassageSummary> passages) {
        LessonReading {
            if (lesson == null) throw invalid();
            passages = List.copyOf(passages);
        }
    }

    record LessonPage(@JsonProperty("data") LessonReading data, @JsonProperty("page") PageMetadata page) {
        LessonPage {
            if (data == null) throw invalid();
            verifyCount(data.passages().size(), page);
        }
    }

    record ErrorEnvelope(@JsonProperty("error") PublicError error) {}
    record PublicError(@JsonProperty("code") String code, @JsonProperty("message") String message,
                       @JsonProperty("details") List<String> details, @JsonProperty("traceId") UUID traceId) {}

    private static void verifyCount(int count, PageMetadata page) {
        if (page == null || count != Math.min(page.size(), Math.max(0, page.totalElements() - (long) page.size() * page.number()))) {
            throw invalid();
        }
    }

    private static void catalog(UUID id, String key, String name, String description, int order, int maxKey) {
        if (id == null || order < 1 || !PublicReadInput.isKey(key, maxKey)) throw invalid();
        requiredText(name);
        optionalText(description);
    }

    private static void identity(UUID id, String slug, String title) {
        if (id == null || !PublicReadInput.isKey(slug, 80)) throw invalid();
        requiredText(title);
    }

    private static void requiredText(String text) {
        if (text == null || text.isBlank()) throw invalid();
        optionalText(text);
    }

    private static void optionalText(String text) {
        if (text != null && (!PublicReadInput.validUnicode(text)
                || text.codePoints().anyMatch(cp -> Character.isISOControl(cp) && cp != '\n' && cp != '\t'))) {
            throw invalid();
        }
    }

    static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid public projection"); }
}

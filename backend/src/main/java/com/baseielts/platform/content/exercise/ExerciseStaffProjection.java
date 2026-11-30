package com.baseielts.platform.content.exercise;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.baseielts.platform.content.exercise.ExerciseAggregate.*;
import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;

final class ExerciseStaffProjection {
    private static final ObjectWriter UTF8 = JsonMapper.builder()
            .enable(JsonWriteFeature.COMBINE_UNICODE_SURROGATES_IN_UTF8)
            .build().writer();

    private ExerciseStaffProjection() {}

    static byte[] encode(Admin detail) throws JsonProcessingException {
        return UTF8.writeValueAsBytes(detail);
    }

    static byte[] encode(Preview preview) throws JsonProcessingException {
        return UTF8.writeValueAsBytes(preview);
    }

    static byte[] encodeEnvelope(Object value) throws JsonProcessingException {
        return UTF8.writeValueAsBytes(Map.of("data", value));
    }

    static byte[] encodePage(Page page) throws JsonProcessingException {
        return UTF8.writeValueAsBytes(page);
    }

    record Summary(UUID stableId, UUID editionId, String slug, String title, String state, long revision,
                   UUID currentVersionId) {}
    record Page(List<Summary> data, PageMetadata page) {}
    record PageMetadata(int number, int size, long totalElements, long totalPages) {}

    record Admin(UUID stableId, UUID editionId, int versionNumber, long revision, String state, String slug,
                 UUID passageId, UUID passageVersionId, String title, String summary, Visibility visibility,
                 List<Mode> availableModes, Integer examDurationSeconds, List<AdminGroup> groups) {}
    record AdminGroup(UUID id, int position, String instructions, List<AdminQuestion> questions) {}
    record AdminQuestion(UUID id, int position, Type type, String prompt, String instructions, BigDecimal points,
                         List<AdminOption> options, Integer maxWords, Marking marking, String explanation,
                         List<Evidence> evidence) {}
    record AdminOption(UUID id, int position, String key, String content) {}

    record Preview(boolean draft, String title, String summary, List<Mode> availableModes,
                   Integer examDurationSeconds, List<PreviewGroup> groups) {}
    record VersionedPreview(long revision, Preview preview) {}
    record PreviewGroup(String instructions, List<PreviewQuestion> questions) {}
    record PreviewQuestion(Type type, String prompt, String instructions, List<PreviewOption> options,
                           Integer maxWords) {}
    record PreviewOption(String content) {}

    // Both projections require the adapter's scoped snapshot and materialization inside the account fence.
    static Admin detail(ExerciseAggregate exercise, Version version) {
        if (!exercise.id().equals(version.exerciseId()) || !exercise.passageId().equals(version.passageId())) {
            throw new IllegalArgumentException("Exercise detail requires a matching identity and version");
        }
        Edition edition = version.edition();
        return new Admin(version.exerciseId(), edition.id(), edition.number(), edition.revision(),
                edition.draft() ? "DRAFT" : "FROZEN", exercise.slug(), version.passageId(), version.passageVersionId(),
                version.title(), version.summary(), version.visibility(), version.modes().availableModes(),
                version.modes().examDurationSeconds(), version.groups().stream().map(group -> new AdminGroup(group.id(),
                        group.position(), group.instructions(), group.questions().stream()
                                .map(ExerciseStaffProjection::adminQuestion).toList())).toList());
    }

    private static AdminQuestion adminQuestion(StoredQuestion question) {
        List<AdminOption> options = question.options().stream().map(option -> new AdminOption(option.id(),
                option.position(), option.option().key(), option.option().content())).toList();
        Marking marking = switch (question.marking()) {
            case null -> null;
            case CorrectOption correct -> new Choice(options.stream().filter(option -> option.id().equals(
                    correct.optionId())).findFirst().orElseThrow().key());
            case EnumAnswer answer -> answer.value();
            case TextVariants variants -> variants.value();
        };
        List<Evidence> evidence = question.evidence().stream()
                .map(ref -> new Evidence(ref.paragraphId(), ref.locator())).toList();
        return new AdminQuestion(question.id(), question.position(), question.type(), question.prompt(),
                question.instructions(), question.points(), options, question.maxWords(), marking, question.explanation(),
                evidence);
    }

    static VersionedPreview preview(Version version) {
        List<PreviewGroup> groups = version.groups().stream().map(group -> new PreviewGroup(group.instructions(),
                group.questions().stream().map(question -> new PreviewQuestion(question.type(), question.prompt(),
                        question.instructions(), question.options().stream()
                                .map(option -> new PreviewOption(option.option().content())).toList(),
                        question.maxWords())).toList())).toList();
        return new VersionedPreview(version.edition().revision(), new Preview(version.edition().draft(),
                version.title(), version.summary(), version.modes().availableModes(),
                version.modes().examDurationSeconds(), groups));
    }
}

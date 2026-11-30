package com.baseielts.platform.content.exercise;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;

record ExerciseAggregate(UUID id, String slug, UUID passageId, UUID authorId, UUID currentVersionId,
                         Instant archivedAt) {
    ExerciseAggregate {
        Objects.requireNonNull(id);
        Objects.requireNonNull(slug);
        Objects.requireNonNull(passageId);
        Objects.requireNonNull(authorId);
    }

    // Hydrated under the existing staff scope and Passage lock. The adapter identifies explicit bundle drafts.
    enum PinPurpose { FROZEN, BUNDLE_DRAFT }

    record ScopedPassageEdition(UUID passageId, UUID editionId, PinPurpose purpose, Set<UUID> paragraphIds) {
        ScopedPassageEdition {
            Objects.requireNonNull(passageId);
            Objects.requireNonNull(editionId);
            Objects.requireNonNull(purpose);
            paragraphIds = Set.copyOf(paragraphIds);
        }
    }

    record Edition(UUID id, int number, long revision, UUID baseVersionId, Instant frozenAt) {
        Edition {
            Objects.requireNonNull(id);
            if (number < 1 || revision < 1 || id.equals(baseVersionId)
                    || (number == 1) != (baseVersionId == null)) {
                throw new IllegalArgumentException("Invalid Exercise edition metadata");
            }
        }

        boolean draft() {
            return frozenAt == null;
        }
    }

    record Version(UUID exerciseId, UUID passageId, Edition edition, UUID passageVersionId, String title,
                   String summary, Visibility visibility, Modes modes, List<StoredGroup> groups) {
        Version {
            Objects.requireNonNull(exerciseId);
            Objects.requireNonNull(passageId);
            Objects.requireNonNull(edition);
            Objects.requireNonNull(passageVersionId);
            Objects.requireNonNull(title);
            Objects.requireNonNull(visibility);
            Objects.requireNonNull(modes);
            groups = List.copyOf(groups);
            checkGraph(edition.id(), passageVersionId, groups);
        }
    }

    record StoredGroup(UUID id, UUID exerciseVersionId, int position, String instructions,
                       List<StoredQuestion> questions) {
        StoredGroup {
            Objects.requireNonNull(id);
            questions = List.copyOf(questions);
        }
    }

    record StoredQuestion(UUID id, UUID exerciseVersionId, UUID groupId, int position, Type type, String prompt,
                          String instructions, BigDecimal points, Integer maxWords, List<StoredOption> options,
                          PrivateMarking marking, String explanation, List<EvidenceReference> evidence) {
        StoredQuestion {
            Objects.requireNonNull(id);
            Objects.requireNonNull(type);
            Objects.requireNonNull(prompt);
            Objects.requireNonNull(points);
            options = List.copyOf(options);
            evidence = List.copyOf(evidence);
        }
    }

    record StoredOption(UUID id, UUID questionId, int position, Option option) {
        StoredOption {
            Objects.requireNonNull(id);
            Objects.requireNonNull(option);
        }
    }

    record EvidenceReference(UUID exerciseVersionId, UUID questionId, UUID passageVersionId, UUID paragraphId,
                             String locator) {
        EvidenceReference {
            Objects.requireNonNull(paragraphId);
        }
    }

    sealed interface PrivateMarking permits CorrectOption, EnumAnswer, TextVariants {}
    record CorrectOption(UUID optionId) implements PrivateMarking {}
    record EnumAnswer(Classification value) implements PrivateMarking {}
    record TextVariants(TextAnswers value) implements PrivateMarking {}

    record Creation(ExerciseAggregate identity, Version version) {}

    static final class Conflict extends IllegalArgumentException {
        private final int status;
        private final String code;

        Conflict(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }

        int status() { return status; }
        String code() { return code; }
    }

    static Creation create(ExerciseCreate input, UUID actorId, ScopedPassageEdition pin, Supplier<UUID> ids) {
        checkPin(input.passageId(), input.passageVersionId(), pin);
        UUID exerciseId = Objects.requireNonNull(ids.get());
        var identity = new ExerciseAggregate(exerciseId, input.slug(), input.passageId(), actorId, null, null);
        var edition = new Edition(freshIds(Set.of(exerciseId), ids).get(), 1, 1, null, null);
        var draft = new Version(exerciseId, input.passageId(), edition, input.passageVersionId(), input.title(),
                null, Visibility.PRIVATE, input.modes(), List.of());
        return new Creation(identity, draft);
    }

    Version edit(UUID requestedEditionId, Long expectedRevision, Version current, ScopedPassageEdition pin,
                 Exercise replacement, Supplier<UUID> ids) {
        requireVersion(requestedEditionId, current);
        checkPin(passageId, replacement.passageVersionId(), pin);
        Edition edition = current.edition();
        if (!edition.draft()) {
            throw new Conflict(409, "INVALID_STATE");
        }
        if (expectedRevision == null) {
            throw new Conflict(428, "PRECONDITION_REQUIRED");
        }
        if (expectedRevision != edition.revision()) {
            throw new Conflict(412, "REVISION_MISMATCH");
        }
        checkEvidence(pin, replacement);
        var revised = new Edition(edition.id(), edition.number(), Math.incrementExact(edition.revision()),
                edition.baseVersionId(), null);
        return materialize(revised, replacement, freshIds(priorIds(current), ids));
    }

    // Source and draft occupancy come from the authorized, locked Exercise root snapshot.
    Version cloneDraft(UUID requestedBaseId, Version base, ScopedPassageEdition pin, boolean openDraft,
                       int highestVersionNumber, Supplier<UUID> ids) {
        requireVersion(requestedBaseId, base);
        if (archivedAt != null || base.edition().draft()) {
            throw new Conflict(409, "INVALID_STATE");
        }
        if (openDraft) {
            throw new Conflict(409, "DRAFT_EXISTS");
        }
        if (highestVersionNumber < base.edition().number()) {
            throw new IllegalArgumentException("Latest Exercise edition precedes clone source");
        }
        checkPin(passageId, base.passageVersionId(), pin);
        if (pin.purpose() != PinPurpose.FROZEN) {
            throw new Conflict(409, "INVALID_STATE");
        }
        Exercise replacement = cloneInput(base);
        checkEvidence(pin, replacement);
        Supplier<UUID> fresh = freshIds(priorIds(base), ids);
        var edition = new Edition(fresh.get(), Math.incrementExact(highestVersionNumber), 1,
                base.edition().id(), null);
        return materialize(edition, replacement, fresh);
    }

    private void requireVersion(UUID requestedEditionId, Version version) {
        if (version == null || !id.equals(version.exerciseId()) || !passageId.equals(version.passageId())
                || !version.edition().id().equals(requestedEditionId)) {
            throw new Conflict(404, "NOT_FOUND");
        }
    }

    private static void checkPin(UUID passageId, UUID passageVersionId, ScopedPassageEdition pin) {
        if (pin == null || !passageId.equals(pin.passageId()) || !passageVersionId.equals(pin.editionId())) {
            throw new Conflict(404, "NOT_FOUND");
        }
    }

    private static void checkEvidence(ScopedPassageEdition pin, Exercise input) {
        for (Group group : input.groups()) {
            for (Question question : group.questions()) {
                Set<Evidence> distinct = new HashSet<>();
                for (Evidence reference : question.evidence()) {
                    if (!pin.paragraphIds().contains(reference.paragraphId()) || !distinct.add(reference)) {
                        throw new Conflict(400, "INVALID_EVIDENCE");
                    }
                }
            }
        }
    }

    private Version materialize(Edition edition, Exercise input, Supplier<UUID> ids) {
        List<StoredGroup> groups = new ArrayList<>();
        for (Group group : input.groups()) {
            UUID groupId = ids.get();
            List<StoredQuestion> questions = new ArrayList<>();
            for (Question question : group.questions()) {
                UUID questionId = ids.get();
                List<StoredOption> options = new ArrayList<>();
                for (Option option : question.options()) {
                    options.add(new StoredOption(ids.get(), questionId, options.size() + 1, option));
                }
                List<EvidenceReference> evidence = question.evidence().stream().map(ref -> new EvidenceReference(
                        edition.id(), questionId, input.passageVersionId(), ref.paragraphId(), ref.locator())).toList();
                questions.add(new StoredQuestion(questionId, edition.id(), groupId, questions.size() + 1,
                        question.type(), question.prompt(), question.instructions(), question.points(),
                        question.maxWords(), options, resolveMarking(question.marking(), options),
                        question.explanation(), evidence));
            }
            groups.add(new StoredGroup(groupId, edition.id(), groups.size() + 1, group.instructions(), questions));
        }
        return new Version(id, passageId, edition, input.passageVersionId(), input.title(), input.summary(),
                input.visibility(), input.modes(), groups);
    }

    private static PrivateMarking resolveMarking(Marking marking, List<StoredOption> options) {
        return switch (marking) {
            case null -> null;
            case Choice choice -> new CorrectOption(options.stream()
                    .filter(option -> option.option().key().equals(choice.correctOptionKey()))
                    .findFirst().orElseThrow(() -> new Invalid("INVALID_INPUT")).id());
            case Classification value -> new EnumAnswer(value);
            case TextAnswers value -> new TextVariants(value);
        };
    }

    private static Exercise cloneInput(Version source) {
        return new Exercise(source.title(), source.summary(), source.visibility(), source.passageVersionId(),
                source.modes(), source.groups().stream().map(group -> new Group(group.instructions(),
                        group.questions().stream().map(ExerciseAggregate::copyQuestion).toList())).toList());
    }

    private static Question copyQuestion(StoredQuestion source) {
        Marking marking = switch (source.marking()) {
            case null -> null;
            case CorrectOption choice -> new Choice(source.options().stream()
                    .filter(option -> option.id().equals(choice.optionId())).findFirst().orElseThrow().option().key());
            case EnumAnswer answer -> answer.value();
            case TextVariants variants -> variants.value();
        };
        return new Question(source.type(), source.prompt(), source.instructions(), source.points(),
                source.options().stream().map(StoredOption::option).toList(), source.maxWords(), marking,
                source.explanation(), source.evidence().stream().map(ref -> new Evidence(ref.paragraphId(), ref.locator()))
                        .toList());
    }

    private static void checkGraph(UUID editionId, UUID pin, List<StoredGroup> groups) {
        Set<UUID> identities = new HashSet<>();
        identities.add(editionId);
        BigDecimal total = BigDecimal.ZERO;
        int questions = 0;
        for (int groupIndex = 0; groupIndex < groups.size(); groupIndex++) {
            StoredGroup group = groups.get(groupIndex);
            requireGraph(editionId.equals(group.exerciseVersionId()) && group.position() == groupIndex + 1
                    && identities.add(group.id()));
            for (int questionIndex = 0; questionIndex < group.questions().size(); questionIndex++) {
                StoredQuestion question = group.questions().get(questionIndex);
                requireGraph(editionId.equals(question.exerciseVersionId()) && group.id().equals(question.groupId())
                        && question.position() == questionIndex + 1 && identities.add(question.id()));
                checkQuestion(editionId, pin, question, identities);
                total = total.add(question.points());
                questions++;
            }
        }
        requireGraph(groups.size() <= MAX_GROUPS && questions <= MAX_QUESTIONS
                && total.compareTo(MAX_TOTAL_POINTS) <= 0);
    }

    private static void checkQuestion(UUID editionId, UUID pin, StoredQuestion question, Set<UUID> identities) {
        Set<String> keys = new HashSet<>();
        Set<String> contents = new HashSet<>();
        Set<UUID> optionIds = new HashSet<>();
        for (int optionIndex = 0; optionIndex < question.options().size(); optionIndex++) {
            StoredOption option = question.options().get(optionIndex);
            requireGraph(question.id().equals(option.questionId()) && option.position() == optionIndex + 1
                    && identities.add(option.id()) && keys.add(option.option().key())
                    && contents.add(option.option().content()));
            optionIds.add(option.id());
        }
        Set<EvidenceReference> references = new HashSet<>();
        for (EvidenceReference ref : question.evidence()) {
            requireGraph(editionId.equals(ref.exerciseVersionId()) && question.id().equals(ref.questionId())
                    && pin.equals(ref.passageVersionId()) && references.add(ref));
        }
        requireGraph(!(question.marking() instanceof CorrectOption choice) || optionIds.contains(choice.optionId()));
        validateQuestion(copyQuestion(question));
    }

    private static void requireGraph(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid stored Exercise graph membership or ordering");
        }
    }

    private Set<UUID> priorIds(Version previous) {
        Set<UUID> used = new HashSet<>();
        used.add(id);
        used.add(previous.edition().id());
        if (previous.edition().baseVersionId() != null) {
            used.add(previous.edition().baseVersionId());
        }
        for (StoredGroup group : previous.groups()) {
            used.add(group.id());
            for (StoredQuestion question : group.questions()) {
                used.add(question.id());
                question.options().forEach(option -> used.add(option.id()));
            }
        }
        return used;
    }

    private static Supplier<UUID> freshIds(Set<UUID> existing, Supplier<UUID> source) {
        Set<UUID> used = new HashSet<>(existing);
        return () -> {
            UUID id = source.get();
            if (id == null || !used.add(id)) {
                throw new IllegalStateException("ID generator repeated an Exercise identity");
            }
            return id;
        };
    }
}

package com.baseielts.platform.content.exercise;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.baseielts.platform.content.exercise.ExerciseAggregate.*;
import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;
import static com.baseielts.platform.content.exercise.ExerciseDraftInputTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExerciseAggregateTest {
    private final UUID passage = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final ScopedPassageEdition pin = new ScopedPassageEdition(passage, PIN, PinPurpose.FROZEN,
            Set.of(PARAGRAPH));
    private final Creation created = create(new ExerciseCreate("slug", "Exercise", passage, PIN,
            new Modes(List.of(Mode.LEARNING), null)), actor, pin, UUID::randomUUID);
    private final ExerciseAggregate root = created.identity();
    private final Version initial = created.version();

    @Test
    void createsPrivateEmptyDraftWithStableIdentityAndExactPin() {
        assertThat(root.authorId()).isEqualTo(actor);
        assertThat(root.currentVersionId()).isNull();
        assertThat(initial.exerciseId()).isEqualTo(root.id());
        assertThat(initial.passageId()).isEqualTo(passage);
        assertThat(initial.passageVersionId()).isEqualTo(PIN);
        assertThat(initial.edition()).isEqualTo(new Edition(initial.edition().id(), 1, 1, null, null));
        assertThat(initial.visibility()).isEqualTo(Visibility.PRIVATE);
        assertThat(initial.groups()).isEmpty();
        var wrongFamily = new ScopedPassageEdition(UUID.randomUUID(), PIN, PinPurpose.FROZEN, Set.of(PARAGRAPH));
        conflict(404, "NOT_FOUND", () -> create(new ExerciseCreate("slug", "Exercise", passage, PIN,
                initial.modes()), actor, wrongFamily, ExerciseAggregateTest::unexpectedId));
    }

    @Test
    void resolvesMarkingToOwnedOptionAndAllocatesOnlyAfterPreconditions() {
        conflict(404, "NOT_FOUND", () -> root.edit(UUID.randomUUID(), null, initial, pin, draft(PIN, MCQ),
                ExerciseAggregateTest::unexpectedId));
        conflict(428, "PRECONDITION_REQUIRED", () -> root.edit(initial.edition().id(), null, initial, pin,
                draft(PIN, MCQ), ExerciseAggregateTest::unexpectedId));
        conflict(412, "REVISION_MISMATCH", () -> root.edit(initial.edition().id(), 2L, initial, pin,
                draft(PIN, MCQ), ExerciseAggregateTest::unexpectedId));
        Version saved = save(MCQ);
        StoredQuestion question = saved.groups().getFirst().questions().getFirst();
        assertThat(question.marking()).isEqualTo(new CorrectOption(question.options().getFirst().id()));
        assertThat(question.options()).extracting(StoredOption::questionId).containsOnly(question.id());
        assertThat(question.options()).extracting(StoredOption::position).containsExactly(1, 2);
        assertThat(saved.edition().id()).isEqualTo(initial.edition().id());
        assertThat(saved.edition().revision()).isEqualTo(2);
        assertThat(initial.edition().revision()).isEqualTo(1);
        assertThat(initial.groups()).isEmpty();
        assertThatThrownBy(() -> root.edit(initial.edition().id(), 1L, initial, pin, draft(PIN, MCQ),
                initial.edition()::id)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void verifiesParagraphEditionAndFamilyBeforeApplyingWholeReplacement() {
        var otherEdition = new ScopedPassageEdition(passage, UUID.randomUUID(), PinPurpose.BUNDLE_DRAFT,
                Set.of(UUID.randomUUID()));
        var otherFamily = new ScopedPassageEdition(UUID.randomUUID(), PIN, PinPurpose.FROZEN, Set.of(PARAGRAPH));
        conflict(404, "NOT_FOUND", () -> root.edit(initial.edition().id(), 1L, initial, otherFamily, draft(PIN, MCQ),
                ExerciseAggregateTest::unexpectedId));
        conflict(404, "NOT_FOUND", () -> root.edit(initial.edition().id(), 1L, initial, otherEdition, draft(PIN, MCQ),
                ExerciseAggregateTest::unexpectedId));
        conflict(400, "INVALID_EVIDENCE", () -> root.edit(initial.edition().id(), 1L, initial, otherEdition,
                draft(otherEdition.editionId(), MCQ), ExerciseAggregateTest::unexpectedId));
        String remapped = MCQ.replace(PARAGRAPH.toString(), otherEdition.paragraphIds().iterator().next().toString());
        var saved = root.edit(initial.edition().id(), 1L, initial, otherEdition, draft(otherEdition.editionId(),
                remapped), UUID::randomUUID);
        assertThat(saved.passageVersionId()).isEqualTo(otherEdition.editionId());
        var question = saved.groups().getFirst().questions().getFirst();
        assertThat(question.evidence()).extracting(EvidenceReference::passageVersionId)
                .containsOnly(otherEdition.editionId());
        assertThat(question.evidence()).extracting(EvidenceReference::paragraphId)
                .containsOnly(otherEdition.paragraphIds().iterator().next());
        assertThat(question.evidence()).extracting(EvidenceReference::exerciseVersionId)
                .containsOnly(saved.edition().id());
        assertThat(question.evidence()).extracting(EvidenceReference::questionId).containsOnly(question.id());
    }

    @Test
    void clonesFrozenEditionWithNewChildrenAndRemappedPrivateReferences() {
        Version frozen = frozen(save(MCQ + "," + TRUE_FALSE));
        Version clone = root.cloneDraft(frozen.edition().id(), frozen, pin, false, 5, UUID::randomUUID);
        assertThat(clone.exerciseId()).isEqualTo(root.id());
        assertThat(clone.passageVersionId()).isEqualTo(PIN);
        assertThat(clone.edition()).isEqualTo(new Edition(clone.edition().id(), 6, 1, frozen.edition().id(), null));
        assertThat(graphIds(clone)).doesNotContainAnyElementsOf(graphIds(frozen));
        StoredQuestion original = frozen.groups().getFirst().questions().getFirst();
        StoredQuestion copied = clone.groups().getFirst().questions().getFirst();
        assertThat(copied.marking()).isEqualTo(new CorrectOption(copied.options().getFirst().id()))
                .isNotEqualTo(original.marking());
        assertThat(copied.explanation()).isEqualTo(original.explanation());
        assertThat(copied.evidence()).extracting(EvidenceReference::paragraphId).containsOnly(PARAGRAPH);
        assertThat(copied.evidence()).extracting(EvidenceReference::exerciseVersionId).containsOnly(clone.edition().id());
        assertThat(copied.evidence()).extracting(EvidenceReference::questionId).containsOnly(copied.id());
        assertThat(frozen.edition().draft()).isFalse();
    }

    @Test
    void rejectsFrozenMutationDraftCloneArchivedRootAndExistingOpenDraft() {
        Version frozen = frozen(save(MCQ));
        conflict(409, "INVALID_STATE", () -> root.edit(frozen.edition().id(), 2L, frozen, pin, draft(PIN, MCQ),
                ExerciseAggregateTest::unexpectedId));
        conflict(409, "INVALID_STATE", () -> root.cloneDraft(initial.edition().id(), initial, pin, false, 1,
                ExerciseAggregateTest::unexpectedId));
        conflict(409, "DRAFT_EXISTS", () -> root.cloneDraft(frozen.edition().id(), frozen, pin, true, 1,
                ExerciseAggregateTest::unexpectedId));
        conflict(404, "NOT_FOUND", () -> root.cloneDraft(UUID.randomUUID(), frozen, pin, false, 1,
                ExerciseAggregateTest::unexpectedId));
        var archived = new ExerciseAggregate(root.id(), root.slug(), passage, actor, null,
                Instant.parse("2026-11-29T00:00:00Z"));
        conflict(409, "INVALID_STATE", () -> archived.cloneDraft(frozen.edition().id(), frozen, pin, false, 1,
                ExerciseAggregateTest::unexpectedId));
    }

    @Test
    void validatesHydratedQuestionGroupOptionAndEvidenceMembership() {
        Version saved = save(MCQ + "," + MCQ);
        StoredGroup group = saved.groups().getFirst();
        StoredQuestion one = group.questions().getFirst();
        StoredQuestion two = group.questions().getLast();
        assertRejects(saved, List.of(new StoredGroup(group.id(), UUID.randomUUID(), 1, null, group.questions())));
        assertRejects(saved, List.of(new StoredGroup(UUID.randomUUID(), saved.edition().id(), 1, null, group.questions())));
        assertRejects(saved, List.of(new StoredGroup(group.id(), saved.edition().id(), 2, null, group.questions())));
        assertRejects(saved, List.of(new StoredGroup(group.id(), saved.edition().id(), 1, null, List.of(one, one))));
        assertRejectsQuestion(saved, group, altered(one, one.options(), two.marking(), one.evidence()));
        assertRejectsQuestion(saved, group, altered(one, two.options(), one.marking(), one.evidence()));
        assertRejectsQuestion(saved, group, altered(one, one.options(), one.marking(), two.evidence()));
        var original = one.evidence().getFirst();
        for (var reference : List.of(
                new EvidenceReference(UUID.randomUUID(), one.id(), PIN, PARAGRAPH, null),
                new EvidenceReference(saved.edition().id(), one.id(), UUID.randomUUID(), PARAGRAPH, null),
                original)) {
            assertRejectsQuestion(saved, group, altered(one, one.options(), one.marking(), List.of(original, reference)));
        }
    }

    @Test
    void projectionsKeepPrivateFieldsOnlyInStaffDetail() throws Exception {
        Version saved = save(String.join(",", MCQ, TRUE_FALSE, YES_NO, SHORT, SENTENCE));
        var full = ExerciseStaffProjection.detail(root, saved);
        assertThat(full.slug()).isEqualTo(root.slug());
        var preview = ExerciseStaffProjection.preview(saved);
        assertThat(preview.revision()).isEqualTo(full.revision());
        assertThat(full.groups().getFirst().questions().getFirst().marking()).isEqualTo(new Choice("answer-key-sentinel"));
        String detailJson = JSON.writeValueAsString(full);
        String previewJson = JSON.writeValueAsString(preview.preview());
        String[] sentinelValues = {"answer-key-sentinel", "private-explanation-sentinel", "private-locator-sentinel",
                "private-variant-sentinel", PARAGRAPH.toString()};
        assertThat(detailJson).contains(sentinelValues);
        assertThat(previewJson).doesNotContain(sentinelValues).doesNotContain("marking", "answer", "explanation",
                "evidence", "key", "points", "audit", "stableId", "editionId", "passageVersionId");
        assertThat(previewJson).contains("MULTIPLE_CHOICE_SINGLE", "Name", "One", "Two", "maxWords");
        assertThat(JSON.readTree(previewJson).at("/groups/0/questions/0/options/0").size()).isEqualTo(1);
    }

    private Version save(String questions) {
        return root.edit(initial.edition().id(), 1L, initial, pin, draft(PIN, questions), UUID::randomUUID);
    }

    private static void assertRejectsQuestion(Version saved, StoredGroup group, StoredQuestion question) {
        assertRejects(saved, List.of(new StoredGroup(group.id(), saved.edition().id(), 1, null, List.of(question))));
    }

    private static void assertRejects(Version saved, List<StoredGroup> groups) {
        assertThatIllegalArgumentException().isThrownBy(() -> version(saved, saved.edition(), groups));
    }

    private static StoredQuestion altered(StoredQuestion original, List<StoredOption> options,
                                          PrivateMarking marking, List<EvidenceReference> evidence) {
        return new StoredQuestion(original.id(), original.exerciseVersionId(), original.groupId(), original.position(),
                original.type(), original.prompt(), original.instructions(), original.points(), original.maxWords(),
                options, marking, original.explanation(), evidence);
    }

    private static Version frozen(Version draft) {
        Edition edition = draft.edition();
        var frozen = new Edition(edition.id(), edition.number(), edition.revision(), edition.baseVersionId(),
                Instant.parse("2026-11-29T00:00:00Z"));
        return version(draft, frozen, draft.groups());
    }

    private static Version version(Version draft, Edition edition, List<StoredGroup> groups) {
        return new Version(draft.exerciseId(), draft.passageId(), edition, draft.passageVersionId(), draft.title(),
                draft.summary(), draft.visibility(), draft.modes(), groups);
    }

    private static Set<UUID> graphIds(Version version) {
        var ids = new HashSet<UUID>();
        ids.add(version.edition().id());
        for (StoredGroup group : version.groups()) {
            ids.add(group.id());
            for (StoredQuestion question : group.questions()) {
                ids.add(question.id());
                question.options().forEach(option -> ids.add(option.id()));
            }
        }
        return ids;
    }

    private static UUID unexpectedId() {
        throw new AssertionError("Rejected authoring operation allocated an ID");
    }

    private static void conflict(int status, String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(Conflict.class, error -> {
            assertThat(error.status()).isEqualTo(status);
            assertThat(error.code()).isEqualTo(code);
        });
    }
}

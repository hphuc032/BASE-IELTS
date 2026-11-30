package com.baseielts.platform.content.exercise;

import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.baseielts.platform.content.exercise.ExerciseAggregate.*;
import static com.baseielts.platform.content.exercise.ExerciseDraftInput.*;
import static com.baseielts.platform.content.exercise.ExerciseDraftInputTest.*;
import static org.assertj.core.api.Assertions.assertThat;

class ExerciseEvidenceWorkloadTest {
    @ParameterizedTest(name = "{0} questions, {1} references each, {2} extras")
    @CsvSource({"10, 2, 0", "50, 4, 0", "100, 2, 0", "50, 4, 1", "1, 4, 1"})
    void measuresCandidateShapesWithoutEnforcingUnapprovedEvidenceCaps(int questionCount, int fanout, int extra)
            throws Exception {
        ArrayNode groups = JSON.createArrayNode();
        int referenceCount = questionCount * fanout + extra;
        int serializedLocatorBytes = 0;
        for (int g = 0; g * 5 < questionCount; g++) {
            var questions = groups.addObject().putArray("questions");
            for (int q = g * 5; q < Math.min((g + 1) * 5, questionCount); q++) {
                var evidence = questions.addObject().put("type", "TRUE_FALSE_NOT_GIVEN").put("prompt", "Check")
                        .put("points", 1).putArray("evidence");
                int questionFanout = fanout + (q == 0 ? extra : 0);
                for (int e = 0; e < questionFanout; e++) {
                    // Max-sized, distinct Unicode locators all target one exact paragraph.
                    int prefix = 0x1f600 + e;
                    String locator = Character.toString(prefix) + "🧪".repeat(239);
                    evidence.addObject().put("paragraphId", PARAGRAPH.toString()).put("locator", locator);
                    serializedLocatorBytes += bytes(locator).length;
                }
            }
        }
        var request = body(PIN, JSON.writeValueAsString(groups), "[\"LEARNING\"]", "");
        assertThat(serializedLocatorBytes).isEqualTo(referenceCount * 960);
        UUID passage = UUID.randomUUID();
        var pin = new ScopedPassageEdition(passage, PIN, PinPurpose.FROZEN, Set.of(PARAGRAPH));
        var root = create(new ExerciseCreate("benchmark", "Exercise", passage, PIN,
                new Modes(List.of(Mode.LEARNING), null)), UUID.randomUUID(), pin, UUID::randomUUID);
        var stored = root.identity().edit(root.version().edition().id(), 1L, root.version(), pin,
                exercise(request), UUID::randomUUID);
        int storedReferences = stored.groups().stream().flatMap(group -> group.questions().stream())
                .mapToInt(question -> question.evidence().size()).sum();
        int detailBytes = ExerciseStaffProjection.encode(ExerciseStaffProjection.detail(root.identity(), stored)).length;
        int previewBytes = ExerciseStaffProjection.encode(ExerciseStaffProjection.preview(stored).preview()).length;
        assertThat(storedReferences).isEqualTo(referenceCount);
        assertThat(detailBytes).isBetween(serializedLocatorBytes, MAX_BODY_BYTES);
        assertThat(previewBytes).isLessThan(detailBytes);
        System.out.printf("Exercise synthetic workload questions=%d refs=%d locatorBytes=%d requestBytes=%d "
                + "detailBytes=%d previewBytes=%d%n", questionCount, referenceCount, serializedLocatorBytes,
                request.length, detailBytes, previewBytes);
    }
}

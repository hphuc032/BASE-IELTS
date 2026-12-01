package com.baseielts.platform.content.publication;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static com.baseielts.platform.content.publication.PublicationIntentV1.Kind.EXERCISE;
import static com.baseielts.platform.content.publication.PublicationIntentV1.Kind.PASSAGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicationInputTest {
    private static final String ID = "10000000-0000-0000-0000-000000000001";
    private static final String MEMBER = """
        {"stableId":"10000000-0000-0000-0000-000000000001","editionId":"20000000-0000-0000-0000-000000000001",
        "expectedRevision":2}
        """;

    @Test
    void parsesStrongPreconditionAndPassageBundleAtConfiguredLimit() {
        var request = PublicationInput.publish(PASSAGE, ID, "\"3\"", body("{\"bundle\":[" + MEMBER + "]}"), 1);
        assertEquals(UUID.fromString(ID), request.operationId());
        assertEquals(3L, request.expectedRevision());
        assertEquals(2, request.bundle().getFirst().expectedRevision());
        assertTrue(PublicationInput.publish(EXERCISE, ID, "\"3\"", new byte[0], 0).bundle().isEmpty());
    }

    @Test
    void defersMissingPreconditionAndRejectsWeakOrOverflowingValues() {
        assertNull(PublicationInput.publish(PASSAGE, ID, null, new byte[0], 1).expectedRevision());
        for (String value : new String[]{"W/\"1\"", "*", "\"0\"", "\"9223372036854775808\"", "\"1\", \"2\""}) {
            status(400, () -> PublicationInput.publish(PASSAGE, ID, value, new byte[0], 1));
        }
    }

    @Test
    void rejectsCapPlusOneDuplicateAndUnapprovedFieldsAndEncodings() {
        byte[] single = body("{\"bundle\":[" + MEMBER + "]}");
        status(400, () -> PublicationInput.publish(PASSAGE, ID, "\"1\"", single, 0));
        status(400, () -> PublicationInput.publish(EXERCISE, ID, "\"1\"", single, 1));
        for (String payload : new String[]{"{\"bundle\":[" + MEMBER + "," + MEMBER + "]}", "{\"actorId\":null}",
            "{\"bundle\":null}", "{\"bundle\":[],\"bundle\":[]}", "{} {}", "{!}"}) {
            status(400, () -> PublicationInput.publish(PASSAGE, ID, "\"1\"", body(payload), 2));
        }
        status(400, () -> PublicationInput.publish(PASSAGE, ID, "\"1\"", "{}".getBytes(StandardCharsets.UTF_16BE), 2));
    }

    @Test
    void distinguishesExplicitNullExpectedPointerFromMissingOrMalformedValue() {
        assertNull(PublicationInput.expectedCurrent(body("{\"expectedCurrentVersionId\":null}")));
        assertEquals(UUID.fromString(ID), PublicationInput.expectedCurrent(body("{\"expectedCurrentVersionId\":\"" + ID + "\"}")));
        status(400, () -> PublicationInput.expectedCurrent(body("{}")));
        status(400, () -> PublicationInput.expectedCurrent(body("{\"expectedCurrentVersionId\":\"1-1-1-1-1\"}")));
    }

    private static byte[] body(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void status(int expected, Executable action) {
        assertEquals(expected, assertThrows(PublicationInput.Invalid.class, action).status());
    }
}

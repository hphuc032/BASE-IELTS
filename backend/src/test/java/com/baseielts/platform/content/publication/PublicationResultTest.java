package com.baseielts.platform.content.publication;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicationResultTest {
    private static final String RESULT = """
        {"operationId":"10000000-0000-0000-0000-000000000001","stableId":"10000000-0000-0000-0000-000000000002",
         "editionId":"10000000-0000-0000-0000-000000000003","revision":2,"frozenAt":"2026-12-01T00:00:00Z"}
        """.strip();

    @Test
    void materializesOnlyOriginalResultInCommittedEnvelope() {
        var result = PublicationResult.read(RESULT, PublicationResult.class);
        var encoded = PublicationResult.encode(new PublicationResult.Envelope<>(
            new PublicationResult.Committed(result.operationId(), "COMMITTED", result)));
        String body = new String(encoded, StandardCharsets.UTF_8);
        assertTrue(body.contains("\"outcome\":\"COMMITTED\""));
        assertFalse(body.contains("\"bundle\""));
        assertFalse(body.contains("\"actorId\""));
    }

    @Test
    void failsClosedForExtraFieldsAndMissingFrozenMetadata() {
        String leaked = RESULT.substring(0, RESULT.length() - 1) + ",\"marking\":\"private\"}";
        assertThrows(DataRetrievalFailureException.class, () -> PublicationResult.read(leaked, PublicationResult.class));
        assertThrows(DataRetrievalFailureException.class, () -> PublicationResult.read(
            RESULT.replace("\"revision\":2", "\"revision\":null"), PublicationResult.class));
        assertThrows(DataRetrievalFailureException.class, () -> PublicationResult.read(
            RESULT.replace("2026-12-01T00:00:00Z", "private"), PublicationResult.class));
    }
}

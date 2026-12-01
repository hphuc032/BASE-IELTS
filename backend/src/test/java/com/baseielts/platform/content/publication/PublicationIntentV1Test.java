package com.baseielts.platform.content.publication;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicationIntentV1Test {
    @Test
    void matchesSharedCanonicalByteAndDigestVectors() throws Exception {
        var mapper = new ObjectMapper();
        var hex = HexFormat.of();
        var stream = Objects.requireNonNull(getClass().getResourceAsStream("/publication-intent-v1.tsv"));
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (String line : reader.lines().toList()) {
                var v = line.split("\t", -1);
                var members = mapper.readValue(v[7], new TypeReference<List<PublicationIntentV1.Member>>() {});
                var bytes = PublicationIntentV1.encode(PublicationIntentV1.Kind.valueOf(v[1]), UUID.fromString(v[2]),
                    UUID.fromString(v[3]), Long.parseLong(v[4]), v[5].equals("-") ? null : UUID.fromString(v[5]), v[6], members);
                assertEquals(v[8], hex.formatHex(bytes), v[0]);
                assertEquals(v[9], hex.formatHex(PublicationIntentV1.digest(bytes)), v[0]);
            }
        }
    }

    @Test
    void rejectsDuplicateStableMembersAndUnrepresentableTitle() {
        var id = UUID.fromString("10000000-0000-0000-0000-000000000001");
        var member = new PublicationIntentV1.Member(id, id, 1);
        assertThrows(IllegalArgumentException.class, () -> PublicationIntentV1.encode(
            PublicationIntentV1.Kind.PASSAGE, id, id, 1, null, "title", List.of(member, member)));
        assertThrows(IllegalArgumentException.class, () -> PublicationIntentV1.encode(
            PublicationIntentV1.Kind.PASSAGE, id, id, 1, null, "\u0000", List.of()));
        assertThrows(IllegalArgumentException.class, () -> PublicationIntentV1.encode(
            PublicationIntentV1.Kind.PASSAGE, id, id, 1, null, "\ud800", List.of()));
    }
}

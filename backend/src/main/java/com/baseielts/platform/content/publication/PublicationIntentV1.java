package com.baseielts.platform.content.publication;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Versioned byte representation of publication intent, including the authoritative edition title. */
public final class PublicationIntentV1 {
    private PublicationIntentV1() {}

    public enum Kind { PASSAGE, EXERCISE }

    public record Member(UUID stableId, UUID editionId, long expectedRevision) {
        public Member {
            Objects.requireNonNull(stableId);
            Objects.requireNonNull(editionId);
            requireRevision(expectedRevision);
        }
    }

    public static byte[] encode(Kind kind, UUID root, UUID edition, long expectedRevision, UUID expectedPointer,
                                String authoritativeTitle, List<Member> members) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(root);
        Objects.requireNonNull(edition);
        requireRevision(expectedRevision);
        if (kind == Kind.EXERCISE && !members.isEmpty()) {
            throw new IllegalArgumentException("Exercise publication cannot contain a bundle");
        }
        var sorted = members.stream().sorted(Comparator.comparing(member -> member.stableId().toString())).toList();
        var stableIds = new HashSet<UUID>();
        String title = Normalizer.normalize(authoritativeTitle, Normalizer.Form.NFC);
        var intent = new StringBuilder("base-ielts-publication-v1\n")
            .append(kind.name()).append('\n')
            .append(root).append('\n')
            .append(edition).append('\n')
            .append(expectedRevision).append('\n')
            .append(expectedPointer == null ? "-" : expectedPointer.toString()).append('\n')
            .append(utf8(title).length).append(':').append(title).append('\n')
            .append(sorted.size()).append('\n');
        for (var member : sorted) {
            if (!stableIds.add(member.stableId())) {
                throw new IllegalArgumentException("Duplicate publication bundle member");
            }
            intent.append(member.stableId()).append('/').append(member.editionId())
                .append('/').append(member.expectedRevision()).append('\n');
        }
        return utf8(intent.toString());
    }

    public static byte[] digest(byte[] canonicalBytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonicalBytes);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Required SHA-256 algorithm is unavailable", unavailable);
        }
    }

    private static byte[] utf8(String value) {
        if (value.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Publication intent contains a NUL character");
        }
        try {
            var encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
            var output = new byte[encoded.remaining()];
            encoded.get(output);
            return output;
        } catch (CharacterCodingException malformed) {
            throw new IllegalArgumentException("Publication intent contains malformed Unicode", malformed);
        }
    }

    private static void requireRevision(long revision) {
        if (revision < 0) {
            throw new IllegalArgumentException("Publication intent requires a non-negative revision");
        }
    }
}

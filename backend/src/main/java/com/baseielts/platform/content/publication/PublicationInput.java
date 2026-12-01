package com.baseielts.platform.content.publication;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

final class PublicationInput {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern REVISION = Pattern.compile("\"[1-9][0-9]{0,18}\"");
    private static final Set<String> BUNDLE_FIELDS = Set.of("stableId", "editionId", "expectedRevision");
    private static final ObjectReader JSON = new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(7).build())
        .build()).reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private PublicationInput() {}

    record Publish(UUID operationId, Long expectedRevision, List<PublicationIntentV1.Member> bundle) {}
    record Publications(UUID operationId, int page, int size) {}

    static Publish publish(PublicationIntentV1.Kind kind, String operationId, String ifMatch,
                           byte[] body, int maxBundleMembers) {
        UUID operation = operationUuid(operationId);
        Long revision = revision(ifMatch);
        if (body.length == 0) return new Publish(operation, revision, List.of());

        JsonNode object = object(body);
        if (kind == PublicationIntentV1.Kind.EXERCISE && !object.isEmpty()) throw badRequest();
        requireAllowed(object, Set.of("bundle"));
        JsonNode bundle = object.get("bundle");
        if (bundle == null) return new Publish(operation, revision, List.of());
        if (!bundle.isArray() || bundle.size() > maxBundleMembers) throw badRequest();

        var stableIds = new HashSet<UUID>();
        var members = new ArrayList<PublicationIntentV1.Member>();
        for (JsonNode item : bundle) {
            if (!item.isObject() || item.size() != BUNDLE_FIELDS.size()) throw badRequest();
            requireAllowed(item, BUNDLE_FIELDS);
            UUID stable = uuid(text(item.get("stableId")));
            UUID edition = uuid(text(item.get("editionId")));
            JsonNode expected = item.get("expectedRevision");
            if (!expected.isIntegralNumber() || !expected.canConvertToLong() || expected.longValue() <= 0
                || !stableIds.add(stable)) throw badRequest();
            members.add(new PublicationIntentV1.Member(stable, edition, expected.longValue()));
        }
        return new Publish(operation, revision, List.copyOf(members));
    }

    static UUID expectedCurrent(byte[] body) {
        JsonNode object = object(body);
        requireAllowed(object, Set.of("expectedCurrentVersionId"));
        JsonNode pointer = object.get("expectedCurrentVersionId");
        if (pointer == null) throw badRequest();
        return pointer.isNull() ? null : uuid(text(pointer));
    }

    static Publications publications(Map<String, String[]> parameters, int maxPageIndex) {
        if (!Set.of("operationId", "page", "size").containsAll(parameters.keySet())
            || parameters.values().stream().anyMatch(values -> values.length != 1)) throw badRequest();
        if (parameters.containsKey("operationId")) {
            if (parameters.size() != 1) throw badRequest();
            return new Publications(operationUuid(parameters.get("operationId")[0]), 0, 20);
        }
        return new Publications(null, pageParameter(parameters.get("page"), 0, 0, maxPageIndex),
            pageParameter(parameters.get("size"), 20, 1, 50));
    }

    // Keep an absent header for the scoped SQL routine to apply state/scope before 428.
    private static Long revision(String value) {
        if (value == null) return null;
        if (!REVISION.matcher(value).matches()) throw new Invalid(400, "INVALID_PRECONDITION");
        try {
            return Long.parseLong(value, 1, value.length() - 1, 10);
        } catch (NumberFormatException invalid) {
            throw new Invalid(400, "INVALID_PRECONDITION");
        }
    }

    private static int pageParameter(String[] values, int fallback, int min, int max) {
        if (values == null) return fallback;
        String value = values[0];
        if (!value.matches("[0-9]{1,10}")) throw badRequest();
        try {
            int number = Integer.parseInt(value);
            if (number < min || number > max) throw badRequest();
            return number;
        } catch (NumberFormatException invalid) {
            throw badRequest();
        }
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isTextual()) throw badRequest();
        return node.textValue();
    }

    static UUID routeUuid(String value) {
        if (value == null || !UUID_TEXT.matcher(value).matches()) throw new Invalid(404, "NOT_FOUND");
        return UUID.fromString(value);
    }

    private static UUID operationUuid(String value) {
        if (value == null || !UUID_TEXT.matcher(value).matches()) {
            throw new Invalid(400, "INVALID_PUBLICATION_OPERATION");
        }
        UUID uuid = UUID.fromString(value);
        if (!uuid.toString().equals(value)) throw new Invalid(400, "INVALID_PUBLICATION_OPERATION");
        return uuid;
    }

    private static UUID uuid(String value) {
        if (value == null || !UUID_TEXT.matcher(value).matches()) throw badRequest();
        return UUID.fromString(value);
    }

    private static JsonNode object(byte[] body) {
        try {
            String utf8 = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            JsonNode node = JSON.readTree(utf8);
            if (node == null || !node.isObject()) throw badRequest();
            return node;
        } catch (IOException malformed) {
            throw badRequest();
        }
    }

    private static void requireAllowed(JsonNode node, Set<String> fields) {
        var actual = node.fieldNames();
        while (actual.hasNext()) {
            if (!fields.contains(actual.next())) throw badRequest();
        }
    }

    private static Invalid badRequest() {
        return new Invalid(400, "INVALID_INPUT");
    }

    static final class Invalid extends RuntimeException {
        private final int status;
        private final String code;

        Invalid(int status, String code) {
            this.status = status;
            this.code = code;
        }

        int status() { return status; }
        String code() { return code; }
    }
}

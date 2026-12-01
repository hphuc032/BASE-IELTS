package com.baseielts.platform.content.publication;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataRetrievalFailureException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Publication wire DTOs contain only the fields authorized by the staff projection contract. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record PublicationResult(UUID operationId, UUID stableId, UUID editionId, String frozenAt, long revision,
                         List<PublishedMember> bundle) {
    static final int MAX_BYTES = 768 * 1024;

    private static final ObjectMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();

    PublicationResult {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(stableId);
        validateEdition(editionId, frozenAt, revision);
        bundle = bundle == null ? null : List.copyOf(bundle);
    }

    record PublishedMember(UUID stableId, UUID editionId, String frozenAt, long revision) {
        PublishedMember {
            Objects.requireNonNull(stableId);
            validateEdition(editionId, frozenAt, revision);
        }
    }

    record HistoryItem(UUID editionId, String frozenAt, Boolean isCurrent) {
        HistoryItem {
            Objects.requireNonNull(editionId);
            Objects.requireNonNull(isCurrent);
            Instant.parse(frozenAt);
        }
    }

    record Page(Integer number, Integer size, Long totalElements, Integer totalPages) {
        Page {
            if (number == null || size == null || totalElements == null || totalPages == null
                || number < 0 || size < 1 || totalElements < 0 || totalPages < 0) {
                throw new IllegalArgumentException("Invalid publication page");
            }
        }
    }

    record History(List<HistoryItem> data, Page page) {
        History {
            data = List.copyOf(data);
            Objects.requireNonNull(page);
        }
    }

    record Committed(UUID operationId, String outcome, PublicationResult result) {}

    record Envelope<T>(T data) {}

    static <T> T read(String raw, Class<T> type) {
        if (raw == null || raw.length() > MAX_BYTES || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new DataRetrievalFailureException("Missing or oversized publication projection");
        }
        try {
            return Objects.requireNonNull(JSON.readValue(raw, type));
        } catch (JsonProcessingException | IllegalArgumentException | NullPointerException malformed) {
            throw new DataRetrievalFailureException("Invalid publication projection");
        }
    }

    static byte[] encode(Object value) {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (JsonProcessingException malformed) {
            throw new DataRetrievalFailureException("Cannot encode publication projection");
        }
    }

    private static void validateEdition(UUID editionId, String frozenAt, long revision) {
        Objects.requireNonNull(editionId);
        Instant.parse(frozenAt);
        if (revision <= 0) throw new IllegalArgumentException("Invalid publication revision");
    }
}

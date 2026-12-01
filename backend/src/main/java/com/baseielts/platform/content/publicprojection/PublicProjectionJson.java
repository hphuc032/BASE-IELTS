package com.baseielts.platform.content.publicprojection;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.type.LogicalType;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static com.baseielts.platform.content.publicprojection.PublicDtos.*;

final class PublicProjectionJson {
    static final int MAX_BYTES = 768 * 1024;

    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12)
                            .maxStringLength(MAX_BYTES).maxNumberLength(20).build())
                    .enable(JsonWriteFeature.COMBINE_UNICODE_SURROGATES_IN_UTF8).build())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .serializationInclusion(JsonInclude.Include.ALWAYS)
            .addModule(new SimpleModule().addDeserializer(UUID.class, new CanonicalUuid())
                    .addDeserializer(Mode.class, new CanonicalMode()))
            .build();

    private PublicProjectionJson() {}

    static JavaType type(Class<?> raw, Class<?>... parameters) {
        return parameters.length == 0 ? JSON.constructType(raw)
                : JSON.getTypeFactory().constructParametricType(raw, parameters);
    }

    static Object decode(byte[] body, JavaType type) {
        // The SQL wrapper uses a single '!' when the projection exceeds its byte limit.
        if (body.length > MAX_BYTES || (body.length == 1 && body[0] == '!')) throw new SizeLimit();
        // Decode explicitly as UTF-8 and reject malformed byte sequences, including after the JSON value.
        try (var utf8 = new InputStreamReader(new ByteArrayInputStream(body), StandardCharsets.UTF_8.newDecoder())) {
            Object result = JSON.readerFor(type).readValue(utf8);
            if (result == null) throw invalid();
            return result;
        } catch (IOException | IllegalArgumentException failure) {
            // Jackson's parser exceptions may contain the rejected source or private SQL projection fields.
            throw invalid();
        }
    }

    static byte[] encode(Object dto) {
        try {
            byte[] body = JSON.writeValueAsBytes(dto);
            if (body.length > MAX_BYTES) throw new SizeLimit();
            return body;
        } catch (IOException failure) {
            throw invalid();
        }
    }

    static final class SizeLimit extends IllegalArgumentException {
        SizeLimit() { super("Public projection exceeds byte limit"); }
    }

    private static final class CanonicalMode extends StdDeserializer<Mode> {
        CanonicalMode() { super(Mode.class); }

        @Override
        public Mode deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(com.fasterxml.jackson.core.JsonToken.VALUE_STRING)) {
                return switch (parser.getText()) {
                    case "LEARNING" -> Mode.LEARNING;
                    case "EXAM" -> Mode.EXAM;
                    default -> context.reportInputMismatch(Mode.class, "Expected an exact public mode");
                };
            }
            return context.reportInputMismatch(Mode.class, "Expected an exact public mode");
        }
    }

    private static final class CanonicalUuid extends StdDeserializer<UUID> {
        CanonicalUuid() { super(UUID.class); }

        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(com.fasterxml.jackson.core.JsonToken.VALUE_STRING)) {
                String value = parser.getText();
                try {
                    UUID id = PublicReadInput.uuid(value);
                    if (id.toString().equals(value)) return id;
                } catch (IllegalArgumentException invalidUuid) {
                    // The public boundary never includes the rejected value.
                }
            }
            return context.reportInputMismatch(UUID.class, "Expected a canonical public UUID");
        }
    }
}

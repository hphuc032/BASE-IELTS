package com.baseielts.platform.content.publicprojection;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

final class PublicReadInput {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern KEY = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Pattern UNSIGNED = Pattern.compile("[0-9]{1,2}");

    private PublicReadInput() {}

    record PageRequest(int number, int size, String search, UUID topic) {
        PageRequest {
            if (number < 0 || number > 99 || size < 1 || size > 50
                    || (search != null && !isSearch(search))) {
                throw new IllegalArgumentException("Invalid public request");
            }
        }
    }

    static PageRequest page(Map<String, String[]> parameters, boolean supportsSearch, boolean supportsTopic) {
        for (var entry : parameters.entrySet()) {
            boolean known = switch (entry.getKey()) {
                case "page", "size" -> true;
                case "q" -> supportsSearch;
                case "topicId" -> supportsTopic;
                default -> false;
            };
            if (!known || entry.getValue().length != 1) {
                throw new IllegalArgumentException("Invalid public request");
            }
        }
        String topic = value(parameters, "topicId");
        return new PageRequest(number(value(parameters, "page"), 0), number(value(parameters, "size"), 20),
                value(parameters, "q"), topic == null ? null : uuid(topic));
    }

    static Map<String, String[]> decodeQuery(String query) {
        if (query == null || query.isEmpty()) return Map.of();
        if (query.length() > 2048) throw new IllegalArgumentException("Invalid public request");
        Map<String, String[]> parsed = new HashMap<>();
        for (String item : query.split("&", -1)) {
            int equals = item.indexOf('=');
            if (equals < 1) throw new IllegalArgumentException("Invalid public request");
            String name = decodeComponent(item.substring(0, equals));
            String value = decodeComponent(item.substring(equals + 1));
            if (parsed.putIfAbsent(name, new String[] {value}) != null) {
                throw new IllegalArgumentException("Invalid public request");
            }
        }
        return Map.copyOf(parsed);
    }

    private static String decodeComponent(String component) {
        var bytes = new ByteArrayOutputStream(component.length());
        for (int i = 0; i < component.length(); i++) {
            char ch = component.charAt(i);
            if (ch == '%') {
                if (i + 2 >= component.length()) throw new IllegalArgumentException("Invalid public request");
                int upper = Character.digit(component.charAt(++i), 16);
                int lower = Character.digit(component.charAt(++i), 16);
                if (upper < 0 || lower < 0) throw new IllegalArgumentException("Invalid public request");
                bytes.write(upper * 16 + lower);
            } else if (ch < 128) {
                bytes.write(ch == '+' ? ' ' : ch);
            } else {
                throw new IllegalArgumentException("Invalid public request");
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException malformed) {
            throw new IllegalArgumentException("Invalid public request");
        }
    }

    static void noFilters(Map<String, String[]> parameters) {
        if (!parameters.isEmpty()) {
            throw new IllegalArgumentException("Invalid public request");
        }
    }

    private static String value(Map<String, String[]> parameters, String key) {
        return parameters.containsKey(key) ? parameters.get(key)[0] : null;
    }

    private static int number(String input, int defaultValue) {
        if (input == null) {
            return defaultValue;
        }
        if (!UNSIGNED.matcher(input).matches()) {
            throw new IllegalArgumentException("Invalid public request");
        }
        return Integer.parseInt(input);
    }

    static UUID uuid(String input) {
        if (input == null || !UUID_TEXT.matcher(input).matches()) {
            throw new IllegalArgumentException("Invalid identifier");
        }
        return UUID.fromString(input);
    }

    static String slug(String input) {
        if (!isKey(input, 80)) {
            throw new IllegalArgumentException("Invalid identifier");
        }
        return input;
    }

    static boolean isKey(String value, int maximum) {
        return value != null && value.length() <= maximum && KEY.matcher(value).matches();
    }

    private static boolean isSearch(String value) {
        return validUnicode(value) && !value.isEmpty() && value.codePointCount(0, value.length()) <= 100
                && value.indexOf(0) < 0;
    }

    static boolean validUnicode(String value) {
        return value.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff);
    }
}

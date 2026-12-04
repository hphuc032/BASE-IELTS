package com.baseielts.platform.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates the staging transport without altering the application's security context. */
final class StagingGatewayFilter extends OncePerRequestFilter {
    private static final String VERSION = "base-ielts-g02-bff-v1";
    private static final String KEY_ID = "x-base-gateway-key";
    private static final String TIME = "x-base-gateway-time";
    private static final String NONCE = "x-base-gateway-nonce";
    private static final String SIGNATURE = "x-base-gateway-signature";
    private static final String BODY_DIGEST = "x-base-gateway-body-sha256";
    private static final String ALGORITHM = "HmacSHA256";
    private static final List<String> SIGNED_HEADERS = List.of(
        "accept", "content-type", "cookie", "if-match", "origin", "publication-operation-id", "x-csrf-token"
    );
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH");
    private static final Pattern KEY_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{10}");
    private static final Pattern NONCE_PATTERN = Pattern.compile("[a-f0-9]{32}");
    private static final Pattern SHA256_HEX = Pattern.compile("[a-f0-9]{64}");
    private static final String PATH_PREFIX = "/api/v1/";
    private static final String QUERY_PUNCTUATION = "._~!$&'()*+,;=:@/?-";
    private static final Pattern HEADER_VALUE = Pattern.compile("[\\x20-\\x7e\\x80-\\xff]*");
    private static final HexFormat HEX = HexFormat.of();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int CAPACITY = 4096;
    private static final int MAX_BODY = 768 * 1024;
    private static final int MAX_TARGET = 8192;
    private static final int MAX_HEADER = 16384;
    private static final long SKEW = 30;
    private static final long MAX_ROTATION_OVERLAP = 300;

    private final String audience;
    private final Key current;
    private final Key previous;
    private final long previousUntil;
    private final Clock clock;
    private final long startupCutoff;
    private final ReplayWindow replay;
    private final Semaphore verifications = new Semaphore(16);

    StagingGatewayFilter(String audience, String currentId, String currentHex, String previousId,
                        String previousHex, String previousDeadline, Clock clock) {
        this(audience, currentId, currentHex, previousId, previousHex, previousDeadline, clock, CAPACITY);
    }

    StagingGatewayFilter(String audience, String currentId, String currentHex, String previousId,
                        String previousHex, String previousDeadline, Clock clock, int capacity) {
        this.audience = validatedAudience(audience);
        this.current = key(currentId, currentHex);
        this.clock = clock;
        long started = clock.instant().getEpochSecond();
        this.startupCutoff = started + SKEW;
        this.replay = new ReplayWindow(started, capacity);
        if (previousId == null && previousHex == null && previousDeadline == null) {
            this.previous = null;
            this.previousUntil = 0;
            return;
        }
        this.previous = key(previousId, previousHex);
        if (current.id().equals(previous.id()) ||
                MessageDigest.isEqual(current.secret().getEncoded(), previous.secret().getEncoded()) ||
                !matches(TIMESTAMP, previousDeadline)) {
            throw new IllegalStateException("Invalid staging gateway key rotation configuration");
        }
        this.previousUntil = Long.parseLong(previousDeadline);
        if (previousUntil > started + MAX_ROTATION_OVERLAP) {
            throw new IllegalStateException("Invalid staging gateway key rotation deadline");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain downstream) throws IOException, ServletException {
        String method = request.getMethod();
        String path = request.getRequestURI();
        String query = request.getQueryString();
        if ("GET".equals(method) && "/api/v1/health".equals(path) && query == null) {
            downstream.doFilter(request, response);
            return;
        }

        String target = target(method, path, query);
        if (target == null || !verifications.tryAcquire()) {
            reject(response);
            return;
        }

        HttpServletRequest verified;
        try {
            verified = verify(request, method, target);
        } catch (InvalidHeaders | IOException failure) {
            verified = null;
        } finally {
            verifications.release();
        }
        if (verified == null) {
            reject(response);
            return;
        }
        downstream.doFilter(verified, response);
    }

    private HttpServletRequest verify(HttpServletRequest request, String method, String target)
            throws InvalidHeaders, IOException {
        long now = clock.instant().getEpochSecond();
        if (now <= startupCutoff || !replay.observe(now)) return null;

        var id = header(request, KEY_ID);
        var timestamp = header(request, TIME);
        var nonce = header(request, NONCE);
        var provided = header(request, SIGNATURE);
        var bodyDigest = header(request, BODY_DIGEST);
        if (request.getHeader("content-encoding") != null || !matches(TIMESTAMP, timestamp) ||
                !matches(NONCE_PATTERN, nonce) || !matches(SHA256_HEX, provided) || !matches(SHA256_HEX, bodyDigest)) {
            return null;
        }
        var key = keyFor(id, now);
        long signedAt = Long.parseLong(timestamp);
        if (key == null || !fresh(signedAt, now) || request.getContentLengthLong() > MAX_BODY) return null;

        var enclosed = new ArrayList<String>(SIGNED_HEADERS.size());
        for (String name : SIGNED_HEADERS) enclosed.add(header(request, name));
        byte[] expected = expected(key, method, target, timestamp, nonce, bodyDigest, enclosed);
        if (!MessageDigest.isEqual(expected, HEX.parseHex(provided))) return null;

        long verifiedAt = clock.instant().getEpochSecond();
        if (!fresh(signedAt, verifiedAt) || keyFor(id, verifiedAt) != key ||
                !replay.remember(id, nonce, signedAt + SKEW, verifiedAt)) {
            return null;
        }

        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY || ("GET".equals(method) && bytes.length != 0) ||
                !MessageDigest.isEqual(digest(bytes), HEX.parseHex(bodyDigest))) {
            return null;
        }
        long finishedAt = clock.instant().getEpochSecond();
        if (!fresh(signedAt, finishedAt) || keyFor(id, finishedAt) != key || !replay.observe(finishedAt)) return null;
        return new BufferedRequest(request, bytes);
    }

    private static String target(String method, String path, String query) {
        if (!METHODS.contains(method) || path == null ||
                (long) path.length() + (query == null ? 0L : query.length() + 1L) > MAX_TARGET ||
                !validPath(path) || (query != null && !validQuery(query))) {
            return null;
        }
        return query == null ? path : path + "?" + query;
    }

    private static boolean validPath(String path) {
        if (!path.startsWith(PATH_PREFIX)) return false;
        boolean hasSegment = false;
        for (int i = PATH_PREFIX.length(); i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '/' && hasSegment) hasSegment = false;
            else if (asciiAlphanumeric(c) || c == '-' || c == '_') hasSegment = true;
            else return false;
        }
        return hasSegment;
    }

    private static boolean validQuery(String query) {
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (asciiAlphanumeric(c) || QUERY_PUNCTUATION.indexOf(c) >= 0) continue;
            if (c != '%' || i + 2 >= query.length() || !asciiHex(query.charAt(i + 1)) ||
                    !asciiHex(query.charAt(i + 2))) return false;
            i += 2;
        }
        return true;
    }

    private static boolean asciiAlphanumeric(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean asciiHex(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
    }

    private boolean fresh(long timestamp, long now) {
        return timestamp > startupCutoff && timestamp >= now - SKEW && timestamp <= now + SKEW;
    }

    private Key keyFor(String id, long now) {
        if (current.id().equals(id)) return current;
        return previous != null && previous.id().equals(id) && now <= previousUntil ? previous : null;
    }

    private static String header(HttpServletRequest request, String name) throws InvalidHeaders {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) return null;
        String value = values.nextElement();
        if (values.hasMoreElements() || value.length() > MAX_HEADER || !HEADER_VALUE.matcher(value).matches()) {
            throw new InvalidHeaders();
        }
        return value;
    }

    private byte[] expected(Key key, String method, String target, String timestamp, String nonce,
                            String bodyDigest, List<String> headers) throws IOException {
        try {
            byte[] canonical = JSON.writeValueAsBytes(new Object[]{
                VERSION, audience, method, target, key.id(), timestamp, nonce, bodyDigest, headers
            });
            var mac = Mac.getInstance(ALGORITHM);
            mac.init(key.secret());
            return mac.doFinal(canonical);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Staging gateway cryptography unavailable");
        }
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Staging gateway cryptography unavailable");
        }
    }

    private static String validatedAudience(String input) {
        try {
            URI parsed = URI.create(input);
            String host = parsed.getHost();
            int port = parsed.getPort();
            if ("https".equals(parsed.getScheme()) && host != null && host.indexOf(':') < 0 &&
                    host.equals(host.toLowerCase(java.util.Locale.ROOT)) && (port == -1 || (port > 0 && port <= 65535 && port != 443)) &&
                    input.equals("https://" + host + (port == -1 ? "" : ":" + port))) {
                return input;
            }
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // Emit a configuration error without including the input.
        }
        throw new IllegalStateException("Invalid staging gateway audience");
    }

    private static Key key(String id, String hex) {
        if (!matches(KEY_PATTERN, id) || !matches(SHA256_HEX, hex)) {
            throw new IllegalStateException("Invalid staging gateway key configuration");
        }
        return new Key(id, new SecretKeySpec(HEX.parseHex(hex), ALGORITHM));
    }

    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":{\"code\":\"GATEWAY_DENIED\",\"message\":\"Request not allowed.\",\"details\":[]}}");
    }

    private record Key(String id, SecretKeySpec secret) {}
    private static final class InvalidHeaders extends Exception {}

    private static final class ReplayWindow {
        private record Entry(String nonce, long expiry) {}
        private final PriorityQueue<Entry> expiry = new PriorityQueue<>(Comparator.comparingLong(Entry::expiry));
        private final Set<String> used = new HashSet<>();
        private final int capacity;
        private long latest;

        ReplayWindow(long started, int capacity) {
            this.latest = started;
            this.capacity = capacity;
        }

        synchronized boolean observe(long now) {
            if (now < latest) return false;
            latest = now;
            return true;
        }

        synchronized boolean remember(String key, String nonce, long expires, long now) {
            if (!observe(now)) return false;
            while (!expiry.isEmpty() && expiry.peek().expiry() < now) used.remove(expiry.remove().nonce());
            String identity = key + ":" + nonce;
            if (used.size() >= capacity || !used.add(identity)) return false;
            expiry.add(new Entry(identity, expires));
            return true;
        }
    }

    private static final class BufferedRequest extends HttpServletRequestWrapper {
        private final ByteArrayInputStream stream;
        private final ServletInputStream input;
        private BufferedReader reader;
        private boolean streamUsed;

        BufferedRequest(HttpServletRequest request, byte[] bytes) {
            super(request);
            this.stream = new ByteArrayInputStream(bytes);
            this.input = new ServletInputStream() {
                @Override public int read() { return stream.read(); }
                @Override public int read(byte[] data, int offset, int length) { return stream.read(data, offset, length); }
                @Override public boolean isFinished() { return stream.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Staging gateway requests use blocking servlet I/O");
                }
            };
        }

        @Override public ServletInputStream getInputStream() {
            if (reader != null) throw new IllegalStateException("The request reader is already in use");
            streamUsed = true;
            return input;
        }

        @Override public BufferedReader getReader() {
            if (streamUsed) throw new IllegalStateException("The request stream is already in use");
            if (reader == null) {
                String encoding = getCharacterEncoding();
                reader = new BufferedReader(new InputStreamReader(input,
                    encoding == null ? StandardCharsets.ISO_8859_1 : Charset.forName(encoding)));
            }
            return reader;
        }
    }
}

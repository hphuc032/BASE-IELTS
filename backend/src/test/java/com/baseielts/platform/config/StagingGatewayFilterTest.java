package com.baseielts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class StagingGatewayFilterTest {
    private static final String AUDIENCE = "https://backend.fixture.invalid";
    private static final String KEY = "fixture-current";
    private static final String RAW_KEY = "4a".repeat(32);
    private static final String PREVIOUS = "fixture-previous";
    private static final String PREVIOUS_KEY = "6b".repeat(32);
    private static final long START = 1796357910L;
    private static final long READY = 1796358000L;
    private static final String USER = "/api/v1/users/me";
    private static final List<String> SIGNED = List.of("accept", "content-type", "cookie", "if-match", "origin",
        "publication-operation-id", "x-csrf-token");
    private static final HexFormat HEX = HexFormat.of();
    private static final FilterChain ADMIT = (request, response) -> ((HttpServletResponse) response).setStatus(202);
    private final MutableClock clock = new MutableClock(START);
    private final StagingGatewayFilter filter = makeFilter();

    @Test
    void independentNodeBffVectorReplaysExactBytesThroughExistingIdentityBoundary() throws Exception {
        var request = request("PATCH", USER, "q=%C3%A9%2Btest&q=second+value", "{\"value\":\"é\"}");
        request.addHeader("accept", "application/json");
        request.addHeader("content-type", "application/json");
        request.addHeader("if-match", "rev-17");
        request.addHeader("origin", "https://bff.fixture.invalid");
        request.addHeader("x-csrf-token", "opaque-fixture");
        addProof(request, KEY, READY, "004882d5a02a3ea5c5b8743b57fe0015",
            "f246e101005b53f9b4ec736337fed5755a17966dbc3b1d869ac3c74ff6d47dd5");
        clock.epoch = READY;
        var response = through(filter, request, (wrapped, out) ->
            new IdentityRequestBoundary().doFilter(wrapped, out, (authenticatedRequest, authenticatedResponse) -> {
                var http = (HttpServletRequest) authenticatedRequest;
                assertThat(http.getInputStream().readAllBytes()).isEqualTo(request.getContentAsByteArray());
                assertThat(http.getQueryString()).isEqualTo(request.getQueryString());
                assertThat(http.getHeader("x-csrf-token")).isEqualTo("opaque-fixture");
                assertThat(http.getSession(false)).isNull();
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
                ((HttpServletResponse) authenticatedResponse).setStatus(202);
            }));
        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
    }

    @Test
    void directOrMalformedRequestsAreDeniedBeforeDownstreamWithoutReflectingProof() throws Exception {
        clock.epoch = READY;
        var direct = request("GET", USER, null, "");
        var rejected = through(filter, direct, ADMIT);
        assertThat(rejected.getStatus()).isEqualTo(403);
        assertThat(rejected.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(rejected.getContentAsString()).contains("GATEWAY_DENIED").doesNotContain(AUDIENCE, RAW_KEY);
        assertThat(through(filter, request("GET", "/api/v1/health", null, ""), ADMIT).getStatus()).isEqualTo(202);
        assertThat(through(filter, request("GET", "/api/v1/health", "", ""), ADMIT).getStatus()).isEqualTo(403);
        assertThat(through(filter, request("HEAD", "/api/v1/health", null, ""), ADMIT).getStatus()).isEqualTo(403);

        for (var malformed : List.of(
                signed("GET", "/api/v1/%75sers/me", null, "", READY, 1),
                signed("GET", "/api/v1/users/../me", null, "", READY, 2),
                signed("GET", "/api/v1/users//me", null, "", READY, 3),
                signed("GET", USER, "q=%2Q", "", READY, 4),
                signed("GET", USER, "q=a#fragment", "", READY, 5),
                signed("GET", USER, "q=" + "a".repeat(8192), "", READY, 6),
                signed("DELETE", USER, null, "", READY, 7))) {
            assertThat(through(filter, malformed, ADMIT).getStatus()).isEqualTo(403);
        }
        var doubled = signed("GET", USER, null, "", READY, 8);
        doubled.addHeader("x-base-gateway-key", KEY);
        assertThat(through(filter, doubled, ADMIT).getStatus()).isEqualTo(403);
        var repeatedCookie = signed("GET", USER, null, "", READY, 9);
        repeatedCookie.addHeader("cookie", "one=value");
        repeatedCookie.addHeader("cookie", "another=value");
        assertThat(through(filter, repeatedCookie, ADMIT).getStatus()).isEqualTo(403);
    }

    @Test
    void signedProofBindsMethodPathQueryBodyAndSecurityHeaders() throws Exception {
        clock.epoch = READY;
        var changedMethod = signed("GET", USER, null, "", READY, 11);
        changedMethod.setMethod("POST");
        var changedPath = signed("GET", USER, null, "", READY, 12);
        changedPath.setRequestURI("/api/v1/auth/csrf");
        var changedQuery = signed("GET", USER, "q=a%2b&q=b+c", "", READY, 13);
        changedQuery.setQueryString("q=a%2B&q=b+c");
        var changedBody = signed("PATCH", USER, null, "{}", READY, 14);
        changedBody.setContent("{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        var changedCsrf = signed("PATCH", USER, null, "{}", READY, 15);
        changedCsrf.addHeader("x-csrf-token", "synthetic-context");
        var wrongKey = request("GET", USER, null, "");
        sign(wrongKey, "unknown-fixture", RAW_KEY, READY, 16);
        var wrongDigest = request("GET", USER, null, "");
        addProof(wrongDigest, KEY, READY, nonce(17), "00".repeat(32));
        for (var invalid : List.of(changedMethod, changedPath, changedQuery, changedBody, changedCsrf, wrongKey, wrongDigest)) {
            assertThat(through(filter, invalid, ADMIT).getStatus()).isEqualTo(403);
        }
        assertThat(through(filter, signed("PATCH", USER, "q=a%2b&q=b+c", "{}", READY, 18), ADMIT)
            .getStatus()).isEqualTo(202);
    }

    @Test
    void rejectsInvalidSignatureBeforeRequestBodyIsAccessed() throws Exception {
        clock.epoch = READY;
        var request = new MockHttpServletRequest("POST", USER) {
            @Override public jakarta.servlet.ServletInputStream getInputStream() {
                throw new AssertionError("An unauthenticated request body was accessed");
            }
        };
        request.setContent(new byte[0]);
        addProof(request, KEY, READY, nonce(19), "0".repeat(64));
        assertThat(through(filter, request, ADMIT).getStatus()).isEqualTo(403);
    }

    @Test
    void signedRequestsRemainSubjectToDownstreamIdentityAndCsrf() throws Exception {
        clock.epoch = READY;
        var request = signed("GET", USER, null, "", READY, 21);
        var deniedByApplication = through(filter, request, (incoming, response) -> {
            var http = (HttpServletRequest) incoming;
            assertThat(http.getUserPrincipal()).isNull();
            assertThat(http.getSession(false)).isNull();
            assertThat(http.getHeader("cookie")).isNull();
            ((HttpServletResponse) response).setStatus(401);
        });
        assertThat(deniedByApplication.getStatus()).isEqualTo(401);

        var mutation = request("PATCH", USER, null, "{}");
        mutation.addHeader("cookie", "__Secure-BASEIELTS-AUTH=opaque-fixture");
        mutation.addHeader("x-csrf-token", "stale-fixture-value");
        sign(mutation, KEY, RAW_KEY, READY, 22);
        var rejectedCsrf = through(filter, mutation, (incoming, response) -> {
            assertThat(((HttpServletRequest) incoming).getHeader("x-csrf-token")).isEqualTo("stale-fixture-value");
            ((HttpServletResponse) response).setStatus(403);
        });
        assertThat(rejectedCsrf.getStatus()).isEqualTo(403);
        assertThat(rejectedCsrf.getContentAsString()).isEmpty();
    }

    @Test
    void replayReservationHasOneWinnerAndCapacityRejectsUntilExpiry() throws Exception {
        var bounded = new StagingGatewayFilter(AUDIENCE, KEY, RAW_KEY, null, null, null, clock, 1);
        clock.epoch = READY;
        try (var workers = Executors.newFixedThreadPool(4)) {
            var jobs = new ArrayList<java.util.concurrent.Callable<Integer>>();
            for (int i = 0; i < 8; i++) {
                jobs.add(() -> through(bounded, signed("GET", USER, null, "", READY, 31), ADMIT).getStatus());
            }
            var results = workers.invokeAll(jobs);
            var statuses = new ArrayList<Integer>();
            for (var result : results) statuses.add(result.get());
            assertThat(statuses).containsOnly(202, 403);
            assertThat(statuses.stream().filter(status -> status == 202)).hasSize(1);
        }
        assertThat(through(bounded, signed("GET", USER, null, "", READY, 32), ADMIT).getStatus()).isEqualTo(403);
        clock.epoch = READY + 31;
        assertThat(through(bounded, signed("GET", USER, null, "", clock.epoch, 33), ADMIT).getStatus()).isEqualTo(202);
    }

    @Test
    void restartRejectsPreviouslyAcceptableTimestampsAndWallClockRollbackFailsClosed() throws Exception {
        clock.epoch = READY;
        long latestOldProof = READY + 30;
        assertThat(through(filter, signed("GET", USER, null, "", latestOldProof, 41), ADMIT).getStatus())
            .isEqualTo(202);
        var replacement = makeFilter();
        clock.epoch = READY + 31;
        assertThat(through(replacement, signed("GET", USER, null, "", latestOldProof, 41), ADMIT).getStatus())
            .isEqualTo(403);
        assertThat(through(replacement, signed("GET", USER, null, "", clock.epoch, 42), ADMIT).getStatus())
            .isEqualTo(202);
        clock.epoch = READY + 32;
        assertThat(through(replacement, signed("GET", USER, null, "", clock.epoch, 43), ADMIT).getStatus())
            .isEqualTo(202);
        clock.epoch = READY + 31;
        assertThat(through(replacement, signed("GET", USER, null, "", clock.epoch, 44), ADMIT).getStatus())
            .isEqualTo(403);
        clock.epoch = READY + 33;
        assertThat(through(replacement, signed("GET", USER, null, "", clock.epoch, 45), ADMIT).getStatus())
            .isEqualTo(202);
    }

    @Test
    void previousKeyOverlapExpiresAndInvalidConfigurationFailsClosed() throws Exception {
        var rotating = new StagingGatewayFilter(AUDIENCE, KEY, RAW_KEY, PREVIOUS, PREVIOUS_KEY,
            Long.toString(READY + 8), clock);
        clock.epoch = READY;
        var linked = request("GET", USER, null, "");
        sign(linked, PREVIOUS, PREVIOUS_KEY, READY, 51);
        assertThat(through(rotating, linked, ADMIT).getStatus()).isEqualTo(202);
        clock.epoch = READY + 9;
        var expired = request("GET", USER, null, "");
        sign(expired, PREVIOUS, PREVIOUS_KEY, clock.epoch, 52);
        assertThat(through(rotating, expired, ADMIT).getStatus()).isEqualTo(403);
        assertThat(through(rotating, signed("GET", USER, null, "", clock.epoch, 53), ADMIT).getStatus()).isEqualTo(202);
        assertThat(through(rotating, signed("GET", USER, null, "", clock.epoch - 31, 54), ADMIT).getStatus()).isEqualTo(403);
        assertThat(through(rotating, signed("GET", USER, null, "", clock.epoch + 31, 55), ADMIT).getStatus()).isEqualTo(403);
        assertThatThrownBy(() -> new StagingGatewayFilter("http://backend.fixture.invalid", KEY, RAW_KEY, null,
            null, null, clock)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new StagingGatewayFilter(AUDIENCE, KEY, RAW_KEY, PREVIOUS, RAW_KEY,
            Long.toString(clock.epoch + 60), clock)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void gatewayBodyPreservesSingleStreamAndRejectsOversize() throws Exception {
        clock.epoch = READY;
        var max = signed("PATCH", USER, null, "a".repeat(768 * 1024), READY, 61);
        assertThat(through(filter, max, (input, output) -> {
            var http = (HttpServletRequest) input;
            var stream = http.getInputStream();
            assertThat(http.getInputStream()).isSameAs(stream);
            assertThat(stream.readAllBytes()).hasSize(768 * 1024);
            assertThat(stream.isFinished()).isTrue();
            assertThatThrownBy(http::getReader).isInstanceOf(IllegalStateException.class);
            ((HttpServletResponse) output).setStatus(202);
        }).getStatus()).isEqualTo(202);
        assertThat(through(filter, signed("PATCH", USER, null, "1".repeat(768 * 1024 + 1), READY, 62), ADMIT)
            .getStatus()).isEqualTo(403);
        assertThat(through(filter, signed("GET", USER, null, "", READY, 63), (input, output) -> {
            var http = (HttpServletRequest) input;
            assertThat(http.getInputStream().read()).isEqualTo(-1);
            ((HttpServletResponse) output).setStatus(202);
        }).getStatus()).isEqualTo(202);
    }

    @Test
    void onlyExplicitStagingCreatesServletRegistrationBeforeSecurity() {
        var runner = new ApplicationContextRunner().withUserConfiguration(StagingGatewayConfiguration.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(FilterRegistrationBean.class));
        var configured = runner.withPropertyValues("base.gateway.enabled=true", "BASE_GATEWAY_AUDIENCE=" + AUDIENCE,
            "BASE_GATEWAY_KEY_ID=" + KEY, "BASE_GATEWAY_KEY_HEX=" + RAW_KEY);
        configured.withInitializer(context -> context.getEnvironment().setActiveProfiles("staging")).run(context -> {
            assertThat(context).hasSingleBean(FilterRegistrationBean.class);
            var registration = context.getBean(FilterRegistrationBean.class);
            assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 20);
            assertThat(registration.getUrlPatterns()).containsExactly("/*");
        });
        configured.withInitializer(context -> context.getEnvironment().setActiveProfiles("staging", "production"))
            .run(context -> assertThat(context).hasFailed());
        configured.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo", "staging"))
            .run(context -> assertThat(context).hasSingleBean(FilterRegistrationBean.class));
        configured.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo"))
            .run(context -> assertThat(context).hasFailed());
        configured.run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("base.gateway.enabled=true")
            .withInitializer(context -> context.getEnvironment().setActiveProfiles("staging"))
            .run(context -> assertThat(context).hasFailed());
    }

    private StagingGatewayFilter makeFilter() {
        return new StagingGatewayFilter(AUDIENCE, KEY, RAW_KEY, null, null, null, clock);
    }

    private static MockHttpServletResponse through(StagingGatewayFilter filter, MockHttpServletRequest request,
                                                    FilterChain downstream) throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, downstream);
        return response;
    }

    private static MockHttpServletRequest request(String method, String path, String query, String body) {
        var request = new MockHttpServletRequest(method, path);
        request.setQueryString(query);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static MockHttpServletRequest signed(String method, String path, String query, String body,
                                                 long epoch, int index) throws Exception {
        var request = request(method, path, query, body);
        sign(request, KEY, RAW_KEY, epoch, index);
        return request;
    }

    private static void sign(MockHttpServletRequest request, String key, String hex, long epoch, int index) throws Exception {
        var signature = Mac.getInstance("HmacSHA256");
        signature.init(new SecretKeySpec(HEX.parseHex(hex), "HmacSHA256"));
        var digest = MessageDigest.getInstance("SHA-256").digest(request.getContentAsByteArray());
        var target = request.getRequestURI();
        if (request.getQueryString() != null) target += "?" + request.getQueryString();
        var context = SIGNED.stream().map(request::getHeader).toList();
        byte[] canonical = new ObjectMapper().writeValueAsBytes(new Object[]{
            "base-ielts-g02-bff-v1", AUDIENCE, request.getMethod(), target, key,
            Long.toString(epoch), nonce(index), HEX.formatHex(digest), context
        });
        addProof(request, key, epoch, nonce(index), HEX.formatHex(signature.doFinal(canonical)));
    }

    private static String nonce(int index) { return "%032x".formatted(index); }

    private static void addProof(MockHttpServletRequest request, String key, long epoch, String nonce, String signature) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(request.getContentAsByteArray());
        request.addHeader("x-base-gateway-body-sha256", HEX.formatHex(digest));
        request.addHeader("x-base-gateway-key", key);
        request.addHeader("x-base-gateway-time", Long.toString(epoch));
        request.addHeader("x-base-gateway-nonce", nonce);
        request.addHeader("x-base-gateway-signature", signature);
    }

    private static final class MutableClock extends Clock {
        private volatile long epoch;

        MutableClock(long epoch) { this.epoch = epoch; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochSecond(epoch); }
    }
}

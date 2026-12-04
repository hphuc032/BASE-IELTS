package com.baseielts.platform.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("staging")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1/base_ielts_test",
    "spring.datasource.username=fixture",
    "spring.datasource.password=fixture",
    "base.gateway.enabled=true",
    "BASE_GATEWAY_AUDIENCE=" + StagingGatewayWireTest.AUDIENCE,
    "BASE_GATEWAY_KEY_ID=wire-test",
    "BASE_GATEWAY_KEY_HEX=" + StagingGatewayWireTest.FIXTURE_KEY
})
class StagingGatewayWireTest {
    static final String AUDIENCE = "https://gateway.example.invalid";
    static final String FIXTURE_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final HexFormat HEX = HexFormat.of();
    private static final String USER = "/api/v1/users/me";

    @LocalServerPort
    private int port;

    @Test
    @Timeout(65)
    void embeddedServerEnforcesGatewayBeforeItsOwnAuthenticationAndCsrf() throws Exception {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var health = send(client, request("/api/v1/health").GET().build());
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.headers().allValues("Set-Cookie")).isEmpty();
            var unsigned = send(client, request(USER).GET().build());
            assertThat(unsigned.statusCode()).isEqualTo(403);
            assertThat(unsigned.body()).contains("\"code\":\"GATEWAY_DENIED\"");

            // The real process must finish the configured restart replay quarantine.
            Thread.sleep(Duration.ofSeconds(31));
            var anonymous = send(client, signed("GET", "00000000000000000000000000000001"));
            assertThat(anonymous.statusCode()).isEqualTo(401);
            assertThat(anonymous.body()).contains("\"code\":\"AUTH_REQUIRED\"");
            assertThat(anonymous.headers().allValues("Set-Cookie")).isEmpty();

            var missingCsrf = send(client, signed("PATCH", "00000000000000000000000000000002"));
            assertThat(missingCsrf.statusCode()).isEqualTo(403);
            assertThat(missingCsrf.body()).contains("\"code\":\"FORBIDDEN\"");
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(4));
    }

    private HttpRequest signed(String method, String nonce) throws Exception {
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(new byte[0]);
        byte[] canonical = new ObjectMapper().writeValueAsBytes(new Object[] {
            "base-ielts-g02-bff-v1", AUDIENCE, method, USER, "wire-test", timestamp,
            nonce, HEX.formatHex(digest), new Object[7]
        });
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HEX.parseHex(FIXTURE_KEY), "HmacSHA256"));
        return request(USER).method(method, HttpRequest.BodyPublishers.noBody())
            .header("x-base-gateway-key", "wire-test")
            .header("x-base-gateway-time", timestamp)
            .header("x-base-gateway-nonce", nonce)
            .header("x-base-gateway-body-sha256", HEX.formatHex(digest))
            .header("x-base-gateway-signature", HEX.formatHex(mac.doFinal(canonical)))
            .build();
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

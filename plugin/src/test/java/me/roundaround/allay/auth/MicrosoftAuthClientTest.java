package me.roundaround.allay.auth;

import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicrosoftAuthClientTest {

    @Test
    void requestDeviceCodeReturnsParsedFields() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/devicecode", exchange -> respondJson(exchange, 200, """
                    {
                      "device_code": "AAAAA",
                      "user_code": "ABCD-EFGH",
                      "verification_uri": "https://microsoft.com/link",
                      "expires_in": 900,
                      "interval": 5
                    }
                    """));
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.DeviceCodeResponse response = client.requestDeviceCode();
            assertEquals("AAAAA", response.deviceCode());
            assertEquals("ABCD-EFGH", response.userCode());
            assertEquals("https://microsoft.com/link", response.verificationUri());
            assertEquals(5, response.intervalSeconds());
            assertEquals(Duration.ofSeconds(900), response.expiresIn());
        }
    }

    @Test
    void requestDeviceCodeFailsLoudWhenClientIdMissing() {
        MicrosoftAuthClient client = new MicrosoftAuthClient(
                /*clientId*/ "", "u", "u", "u", "u", "u", "u");
        MicrosoftAuthClient.AuthException ex = assertThrows(
                MicrosoftAuthClient.AuthException.class, client::requestDeviceCode);
        assertTrue(ex.getMessage().contains("Azure"), "error must mention the Azure prereq: " + ex.getMessage());
    }

    @Test
    void pollForTokenSucceedsAfterAuthorizationPending() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            AtomicInteger calls = new AtomicInteger();
            server.route("/token", exchange -> {
                int n = calls.incrementAndGet();
                if (n < 3) {
                    respondJson(exchange, 400, """
                            { "error": "authorization_pending", "error_description": "User hasn't completed sign-in" }
                            """);
                } else {
                    respondJson(exchange, 200, """
                            { "access_token": "ms-access", "refresh_token": "ms-refresh", "expires_in": 3600 }
                            """);
                }
            });
            MicrosoftAuthClient client = clientWith(server, "test-client-id");
            MicrosoftAuthClient.DeviceCodeResponse device = new MicrosoftAuthClient.DeviceCodeResponse(
                    "dev", "ABCD", "https://link", /*interval*/ 0,
                    Duration.ofSeconds(60));

            MicrosoftAuthClient.TokenResponse tokens = client.pollForToken(device, ms -> {});
            assertEquals("ms-access", tokens.accessToken());
            assertEquals("ms-refresh", tokens.refreshToken());
            assertNotNull(tokens.accessTokenExpiry());
            assertEquals(3, calls.get(), "client polled until the server stopped saying pending");
        }
    }

    @Test
    void pollForTokenSurfacesAccessDenied() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/token", exchange ->
                    respondJson(exchange, 400, """
                            { "error": "access_denied", "error_description": "User declined" }
                            """));
            MicrosoftAuthClient client = clientWith(server, "test-client-id");
            MicrosoftAuthClient.DeviceCodeResponse device = new MicrosoftAuthClient.DeviceCodeResponse(
                    "dev", "ABCD", "https://link", 0, Duration.ofSeconds(60));

            MicrosoftAuthClient.AuthException ex = assertThrows(
                    MicrosoftAuthClient.AuthException.class,
                    () -> client.pollForToken(device, ms -> {}));
            assertTrue(ex.getMessage().contains("access_denied"));
        }
    }

    @Test
    void refreshSwapsForFreshTokens() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            List<String> bodies = new ArrayList<>();
            server.route("/token", exchange -> {
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                respondJson(exchange, 200, """
                        { "access_token": "ms-access-NEW", "refresh_token": "ms-refresh-NEW", "expires_in": 3600 }
                        """);
            });
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.TokenResponse out = client.refresh("ms-refresh-OLD");
            assertEquals("ms-access-NEW", out.accessToken());
            assertEquals("ms-refresh-NEW", out.refreshToken());

            Map<String, String> form = parseFormBody(bodies.get(0));
            assertEquals("refresh_token", form.get("grant_type"));
            assertEquals("ms-refresh-OLD", form.get("refresh_token"));
            assertEquals("test-client-id", form.get("client_id"));
            assertEquals(MicrosoftAuthClient.OAUTH_SCOPE, form.get("scope"));
        }
    }

    @Test
    void refreshFailsLoudOnRejection() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/token", exchange ->
                    respondJson(exchange, 401, """
                            { "error": "invalid_grant", "error_description": "Refresh token expired" }
                            """));
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.AuthException ex = assertThrows(
                    MicrosoftAuthClient.AuthException.class,
                    () -> client.refresh("expired"));
            assertTrue(ex.getMessage().contains("allayLogin"),
                    "rejection error should point at the recovery action: " + ex.getMessage());
        }
    }

    @Test
    void exchangeForMinecraftSessionWalksTheFullChain() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/xbl", exchange ->
                    respondJson(exchange, 200, """
                            {
                              "Token": "xbl-token",
                              "DisplayClaims": { "xui": [ { "uhs": "user-hash" } ] }
                            }
                            """));
            server.route("/xsts", exchange ->
                    respondJson(exchange, 200, """
                            {
                              "Token": "xsts-token",
                              "DisplayClaims": { "xui": [ { "uhs": "user-hash" } ] }
                            }
                            """));
            List<String> mojangLoginBody = new ArrayList<>();
            server.route("/login_with_xbox", exchange -> {
                mojangLoginBody.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                respondJson(exchange, 200, """
                        { "access_token": "mc-token", "expires_in": 86400 }
                        """);
            });
            server.route("/profile", exchange -> {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (!"Bearer mc-token".equals(auth)) {
                    respondJson(exchange, 401, "{}");
                    return;
                }
                respondJson(exchange, 200, """
                        { "id": "069a79f444e94726a5befca90e38aaf5", "name": "Notch" }
                        """);
            });
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.MinecraftSession session = client.exchangeForMinecraftSession("ms-access");
            assertEquals("mc-token", session.mcAccessToken());
            assertEquals("069a79f444e94726a5befca90e38aaf5", session.uuid());
            assertEquals("Notch", session.username());
            assertNotNull(session.mcAccessTokenExpiry());
            assertTrue(mojangLoginBody.get(0).contains("XBL3.0 x=user-hash;xsts-token"),
                    "Mojang login body carries XBL3.0 prefix + uhs + xsts: " + mojangLoginBody.get(0));
        }
    }

    @Test
    void xstsXErrSurfacesActionableMessage() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/xbl", exchange ->
                    respondJson(exchange, 200, """
                            {
                              "Token": "xbl-token",
                              "DisplayClaims": { "xui": [ { "uhs": "user-hash" } ] }
                            }
                            """));
            server.route("/xsts", exchange ->
                    respondJson(exchange, 401, """
                            { "XErr": 2148916233, "Message": "" }
                            """));
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.AuthException ex = assertThrows(
                    MicrosoftAuthClient.AuthException.class,
                    () -> client.exchangeForMinecraftSession("ms-access"));
            assertTrue(ex.getMessage().contains("Xbox Live profile"),
                    "XErr 2148916233 surfaces as 'no Xbox Live profile': " + ex.getMessage());
        }
    }

    @Test
    void profileNotFoundSurfacesActionableMessage() throws Exception {
        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/xbl", exchange ->
                    respondJson(exchange, 200, """
                            { "Token": "x", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                            """));
            server.route("/xsts", exchange ->
                    respondJson(exchange, 200, """
                            { "Token": "x", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                            """));
            server.route("/login_with_xbox", exchange ->
                    respondJson(exchange, 200, """
                            { "access_token": "mc-token", "expires_in": 86400 }
                            """));
            server.route("/profile", exchange -> respondJson(exchange, 404, "{}"));
            MicrosoftAuthClient client = clientWith(server, "test-client-id");

            MicrosoftAuthClient.AuthException ex = assertThrows(
                    MicrosoftAuthClient.AuthException.class,
                    () -> client.exchangeForMinecraftSession("ms-access"));
            assertTrue(ex.getMessage().contains("purchase"),
                    "404 from /profile names the underlying account state: " + ex.getMessage());
        }
    }

    @Test
    void formEncodingAlternatesKvsAndUrlEncodes() {
        String body = MicrosoftAuthClient.form(
                "client_id", "abc",
                "scope", "XboxLive.signin offline_access",
                "weird", "a&b=c");
        assertEquals(
                "client_id=abc&scope=XboxLive.signin+offline_access&weird=a%26b%3Dc",
                body);
    }

    private static MicrosoftAuthClient clientWith(LocalHttpServer server, String clientId) {
        return new MicrosoftAuthClient(
                clientId,
                server.urlFor("/devicecode"),
                server.urlFor("/token"),
                server.urlFor("/xbl"),
                server.urlFor("/xsts"),
                server.urlFor("/login_with_xbox"),
                server.urlFor("/profile"));
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, String> parseFormBody(String body) {
        Map<String, String> out = new HashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}

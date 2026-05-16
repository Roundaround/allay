package me.roundaround.allay.auth;

import com.sun.net.httpserver.HttpExchange;
import org.gradle.process.CommandLineArgumentProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthenticatedRunArgsProviderTest {

    @TempDir Path tmp;

    @Test
    void throwsWithActionableMessageWhenNoCredentials() {
        AuthenticatedRunArgsProvider provider = new AuthenticatedRunArgsProvider(
                tmp.resolve("credentials.json"), "test-client-id");
        MicrosoftAuthClient.AuthException ex = assertThrows(
                MicrosoftAuthClient.AuthException.class,
                () -> provider.asArguments().forEach(s -> {}));
        assertTrue(ex.getMessage().contains(":allayLogin"),
                "missing-credentials error names :allayLogin: " + ex.getMessage());
    }

    @Test
    void returnsArgsAsIsWhenAllTokensFresh() {
        Instant now = Instant.now();
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt", "ms", now.plus(Duration.ofMinutes(50)),
                "mc-token-FRESH", now.plus(Duration.ofHours(20)),
                "069a79f444e94726a5befca90e38aaf5", "Notch"));

        // Provider without an overridden client — production constructor.
        // Since no token is expired, asArguments() never touches the network.
        AuthenticatedRunArgsProvider provider = new AuthenticatedRunArgsProvider(
                store.credentialsFile(), "test-client-id");
        assertEquals(List.of(
                "--username", "Notch",
                "--uuid", "069a79f444e94726a5befca90e38aaf5",
                "--accessToken", "mc-token-FRESH",
                "--userType", "msa"), collect(provider));
    }

    @Test
    void refreshesMsTokenWhenExpired() throws Exception {
        Instant now = Instant.now();
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt-OLD",
                "ms-OLD", now.minus(Duration.ofMinutes(5)),
                "mc-OLD", now.minus(Duration.ofHours(1)),
                "069a79f444e94726a5befca90e38aaf5", "Notch"));

        try (LocalHttpServer server = new LocalHttpServer()) {
            AtomicInteger refreshCalls = new AtomicInteger();
            server.route("/token", exchange -> {
                refreshCalls.incrementAndGet();
                respondJson(exchange, 200, """
                        { "access_token": "ms-NEW", "refresh_token": "rt-NEW", "expires_in": 3600 }
                        """);
            });
            server.route("/xbl", exchange -> respondJson(exchange, 200, """
                    { "Token": "xbl", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                    """));
            server.route("/xsts", exchange -> respondJson(exchange, 200, """
                    { "Token": "xsts", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                    """));
            server.route("/login_with_xbox", exchange -> respondJson(exchange, 200, """
                    { "access_token": "mc-NEW", "expires_in": 86400 }
                    """));
            server.route("/profile", exchange -> respondJson(exchange, 200, """
                    { "id": "069a79f444e94726a5befca90e38aaf5", "name": "NotchRenamed" }
                    """));

            AuthenticatedRunArgsProvider provider = stubbedProvider(
                    store.credentialsFile(), server);

            List<String> args = collect(provider);
            assertEquals("mc-NEW", args.get(args.indexOf("--accessToken") + 1));
            assertEquals("NotchRenamed", args.get(args.indexOf("--username") + 1));
            assertEquals(1, refreshCalls.get());

            // Persisted state advanced.
            Optional<MinecraftCredentials> persisted = store.read();
            assertTrue(persisted.isPresent());
            assertEquals("ms-NEW", persisted.get().msAccessToken());
            assertEquals("rt-NEW", persisted.get().refreshToken());
            assertEquals("mc-NEW", persisted.get().mcAccessToken());
            assertEquals("NotchRenamed", persisted.get().username());
        }
    }

    @Test
    void refreshesMcOnlyWhenMsStillValid() throws Exception {
        Instant now = Instant.now();
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt",
                "ms", now.plus(Duration.ofMinutes(45)),            // fresh
                "mc-OLD", now.minus(Duration.ofMinutes(5)),        // expired
                "069a79f444e94726a5befca90e38aaf5", "Notch"));

        try (LocalHttpServer server = new LocalHttpServer()) {
            AtomicInteger refreshCalls = new AtomicInteger();
            server.route("/token", exchange -> {
                refreshCalls.incrementAndGet();
                respondJson(exchange, 200, "{}");
            });
            server.route("/xbl", exchange -> respondJson(exchange, 200, """
                    { "Token": "xbl", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                    """));
            server.route("/xsts", exchange -> respondJson(exchange, 200, """
                    { "Token": "xsts", "DisplayClaims": { "xui": [ { "uhs": "u" } ] } }
                    """));
            server.route("/login_with_xbox", exchange -> respondJson(exchange, 200, """
                    { "access_token": "mc-NEW", "expires_in": 86400 }
                    """));
            server.route("/profile", exchange -> respondJson(exchange, 200, """
                    { "id": "069a79f444e94726a5befca90e38aaf5", "name": "Notch" }
                    """));

            AuthenticatedRunArgsProvider provider = stubbedProvider(
                    store.credentialsFile(), server);

            assertEquals("mc-NEW", collect(provider).get(
                    collect(provider).indexOf("--accessToken") + 1));
            assertEquals(0, refreshCalls.get(),
                    "/token must not be called when MS access token is still valid");
        }
    }

    @Test
    void surfacesRefreshFailureWithLoginNextStep() throws Exception {
        Instant now = Instant.now();
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt-EXPIRED",
                "ms", now.minus(Duration.ofMinutes(5)),
                "mc", now.minus(Duration.ofHours(1)),
                "069a79f444e94726a5befca90e38aaf5", "Notch"));

        try (LocalHttpServer server = new LocalHttpServer()) {
            server.route("/token", exchange -> respondJson(exchange, 401, """
                    { "error": "invalid_grant", "error_description": "Refresh token expired" }
                    """));

            AuthenticatedRunArgsProvider provider = stubbedProvider(
                    store.credentialsFile(), server);

            MicrosoftAuthClient.AuthException ex = assertThrows(
                    MicrosoftAuthClient.AuthException.class,
                    () -> provider.asArguments().forEach(s -> {}));
            assertTrue(ex.getMessage().contains("allayLogin"));
        }
    }

    @Test
    void providerIsSerializable() throws Exception {
        AuthenticatedRunArgsProvider provider = new AuthenticatedRunArgsProvider(
                tmp.resolve("credentials.json"), "test-client-id");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(provider);
        }
        assertTrue(baos.size() > 0);
    }

    /**
     * Subclass that overrides {@link AuthenticatedRunArgsProvider#createAuthClient()}
     * to point at the test {@link LocalHttpServer} instead of Microsoft.
     */
    private static AuthenticatedRunArgsProvider stubbedProvider(
            Path credentialsFile, LocalHttpServer server) {
        return new AuthenticatedRunArgsProvider(credentialsFile, "test-client-id") {
            @Override
            protected MicrosoftAuthClient createAuthClient() {
                return new MicrosoftAuthClient(
                        "test-client-id",
                        server.urlFor("/devicecode"),
                        server.urlFor("/token"),
                        server.urlFor("/xbl"),
                        server.urlFor("/xsts"),
                        server.urlFor("/login_with_xbox"),
                        server.urlFor("/profile"));
            }
        };
    }

    private static List<String> collect(CommandLineArgumentProvider provider) {
        List<String> out = new ArrayList<>();
        provider.asArguments().forEach(out::add);
        return out;
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}

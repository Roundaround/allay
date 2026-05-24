package me.roundaround.allay.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

/**
 * OAuth 2.0 Device Authorization Grant flow for Microsoft accounts,
 * followed by the Xbox Live → XSTS → Mojang exchange chain that yields
 * a Minecraft session access token (SPEC §5.12).
 *
 * <h2>Flow summary</h2>
 *
 * <ol>
 *   <li><b>Device Code request.</b> POST to Microsoft's
 *       {@code /devicecode} with the public {@code client_id}, scope
 *       {@code XboxLive.signin offline_access}. Returns a
 *       {@code device_code}, a short user-facing {@code user_code}
 *       (e.g. "ABCD-EFGH"), and a {@code verification_uri} the user
 *       opens in a browser.</li>
 *   <li><b>Polling.</b> Poll the {@code /token} endpoint every
 *       {@code interval} seconds with the {@code device_code}. While
 *       the user hasn't completed sign-in, the server responds with
 *       {@code authorization_pending}; once they do, the response
 *       carries an {@code access_token} + {@code refresh_token}.</li>
 *   <li><b>Xbox Live.</b> POST the MS access token to
 *       {@code https://user.auth.xboxlive.com/user/authenticate}.
 *       Returns an XBL token + user hash (under
 *       {@code DisplayClaims.xui[0].uhs}).</li>
 *   <li><b>XSTS.</b> POST the XBL token to
 *       {@code https://xsts.auth.xboxlive.com/xsts/authorize} with
 *       relying party {@code rp://api.minecraftservices.com/}. Returns
 *       an XSTS token (same uhs).</li>
 *   <li><b>Mojang exchange.</b> POST {@code identityToken: "XBL3.0 x=<uhs>;<xsts>"}
 *       to {@code https://api.minecraftservices.com/authentication/login_with_xbox}.
 *       Returns the Minecraft access token + {@code expires_in} seconds.</li>
 *   <li><b>Profile.</b> GET {@code /minecraft/profile} with the Mojang
 *       token as bearer. Returns {@code { id, name }} = UUID + gamertag.</li>
 * </ol>
 *
 * <p>The refresh-token half of the contract: when the MS access token
 * expires, {@link #refresh(String)} POSTs to the same {@code /token}
 * endpoint with {@code grant_type=refresh_token} instead of
 * {@code device_code} and gets a fresh access + refresh pair (the
 * refresh token itself can rotate).
 *
 * <h2>Configuration-cache friendliness</h2>
 *
 * The client is constructed fresh per task invocation; the
 * {@link HttpClient} is captured on the instance and not serialized.
 * Test code can swap the base URLs to point at a localhost stub
 * server (see {@code MicrosoftAuthClientTest}).
 *
 * <h2>Azure app registration</h2>
 *
 * The {@code clientId} is a public OAuth client identifier — not a
 * secret. Mojang's {@code login_with_xbox} endpoint allowlists which
 * Azure apps may exchange XSTS tokens for Minecraft sessions, and
 * stopped accepting new third-party launcher registrations around
 * late 2024. See {@code scripts/azure-app-setup.md} for the policy
 * background and how to choose the right value for
 * {@link #DEFAULT_CLIENT_ID} in different contexts.
 */
public final class MicrosoftAuthClient {

    /**
     * The default OAuth {@code client_id} Allay ships. Ships with
     * Prism Launcher's grandfathered allowlisted ID so a fresh
     * Allay checkout authenticates end-to-end without each maintainer
     * having to register + apply for a Mojang allowlist exception.
     * See {@code scripts/azure-app-setup.md} for the rationale and
     * for switching to a maintainer-owned ID.
     *
     * <p>Allay's own (currently un-allowlisted) registration:
     * {@code 63b6b8ae-22cf-4daf-a0f8-86af239b6455}. Swap back when
     * Microsoft processes an allowlist exception for the Allay app.
     */
    public static final String DEFAULT_CLIENT_ID = "c36a9fb6-4f2a-41ff-90bd-ae7cc92031eb";

    public static final String DEFAULT_DEVICE_CODE_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode";
    public static final String DEFAULT_TOKEN_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    public static final String DEFAULT_XBL_URL =
            "https://user.auth.xboxlive.com/user/authenticate";
    public static final String DEFAULT_XSTS_URL =
            "https://xsts.auth.xboxlive.com/xsts/authorize";
    public static final String DEFAULT_MOJANG_LOGIN_URL =
            "https://api.minecraftservices.com/authentication/login_with_xbox";
    public static final String DEFAULT_PROFILE_URL =
            "https://api.minecraftservices.com/minecraft/profile";

    public static final String OAUTH_SCOPE = "XboxLive.signin offline_access";

    private final String clientId;
    private final String deviceCodeUrl;
    private final String tokenUrl;
    private final String xblUrl;
    private final String xstsUrl;
    private final String mojangLoginUrl;
    private final String profileUrl;
    private final HttpClient http;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().create();

    public MicrosoftAuthClient() {
        this(DEFAULT_CLIENT_ID, DEFAULT_DEVICE_CODE_URL, DEFAULT_TOKEN_URL,
                DEFAULT_XBL_URL, DEFAULT_XSTS_URL, DEFAULT_MOJANG_LOGIN_URL,
                DEFAULT_PROFILE_URL);
    }

    public MicrosoftAuthClient(
            String clientId,
            String deviceCodeUrl,
            String tokenUrl,
            String xblUrl,
            String xstsUrl,
            String mojangLoginUrl,
            String profileUrl) {
        this.clientId = clientId;
        this.deviceCodeUrl = deviceCodeUrl;
        this.tokenUrl = tokenUrl;
        this.xblUrl = xblUrl;
        this.xstsUrl = xstsUrl;
        this.mojangLoginUrl = mojangLoginUrl;
        this.profileUrl = profileUrl;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Step 1 of the Device Code Flow. Returns the user-facing
     * {@code user_code} + {@code verification_uri} the caller prints,
     * plus the {@code device_code} the caller polls with.
     */
    public DeviceCodeResponse requestDeviceCode() throws IOException, InterruptedException {
        if (clientId == null || clientId.isBlank()) {
            throw new AuthException(
                    "MicrosoftAuthClient: no OAuth client_id configured. The Allay maintainer needs"
                            + " to register an Azure app (scopes 'XboxLive.signin offline_access',"
                            + " Device Code Flow, no redirect URI) and ship the GUID as"
                            + " MicrosoftAuthClient.DEFAULT_CLIENT_ID. Until then, allayLogin"
                            + " cannot complete.");
        }
        String body = form(
                "client_id", clientId,
                "scope", OAUTH_SCOPE);
        HttpRequest request = HttpRequest.newBuilder(URI.create(deviceCodeUrl))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new AuthException("Device code request failed: HTTP " + response.statusCode()
                    + " — " + response.body());
        }
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        return new DeviceCodeResponse(
                json.get("device_code").getAsString(),
                json.get("user_code").getAsString(),
                json.get("verification_uri").getAsString(),
                json.has("interval") ? json.get("interval").getAsInt() : 5,
                Duration.ofSeconds(json.has("expires_in") ? json.get("expires_in").getAsInt() : 900));
    }

    /**
     * Step 2: poll the token endpoint with the {@code device_code}
     * until the user completes sign-in (or the device code expires).
     * Blocks; intended to be called from a task action.
     *
     * <p>The Microsoft server signals "still waiting" with
     * {@code error=authorization_pending} (HTTP 400). Any other
     * non-200 response is treated as fatal.
     */
    public TokenResponse pollForToken(DeviceCodeResponse device, java.util.function.LongConsumer sleeper)
            throws IOException, InterruptedException {
        Instant deadline = Instant.now().plus(device.expiresIn());
        long intervalMs = device.intervalSeconds() * 1000L;
        while (Instant.now().isBefore(deadline)) {
            sleeper.accept(intervalMs);
            String body = form(
                    "grant_type", "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id", clientId,
                    "device_code", device.deviceCode());
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .timeout(Duration.ofSeconds(30))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() == 200) {
                return TokenResponse.fromJson(json);
            }
            String error = json.has("error") ? json.get("error").getAsString() : "";
            switch (error) {
                case "authorization_pending":
                    continue;
                case "slow_down":
                    intervalMs += 5_000;
                    continue;
                case "expired_token":
                case "access_denied":
                default:
                    throw new AuthException("Device code polling failed (" + error + "): "
                            + response.body());
            }
        }
        throw new AuthException("Device code expired before sign-in completed. Re-run :allayLogin.");
    }

    /**
     * Refresh: exchange a still-valid refresh token for a fresh MS
     * access + refresh pair. Used by
     * {@link AuthenticatedRunArgsProvider} when the cached MS access
     * token is past its expiry but the refresh token is still good.
     */
    public TokenResponse refresh(String refreshToken) throws IOException, InterruptedException {
        if (clientId == null || clientId.isBlank()) {
            throw new AuthException("MicrosoftAuthClient: no OAuth client_id configured.");
        }
        String body = form(
                "client_id", clientId,
                "grant_type", "refresh_token",
                "refresh_token", refreshToken,
                "scope", OAUTH_SCOPE);
        HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new AuthException("Refresh token rejected (HTTP " + response.statusCode()
                    + "): " + response.body() + ". Re-run :allayLogin.");
        }
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        return TokenResponse.fromJson(json);
    }

    /**
     * Steps 3–6: trade an MS access token for a Minecraft access token
     * + identity. Returns the full chain output ready to be merged
     * into a {@link MinecraftCredentials} record.
     */
    public MinecraftSession exchangeForMinecraftSession(String msAccessToken)
            throws IOException, InterruptedException {
        XblResponse xbl = authenticateWithXboxLive(msAccessToken);
        XblResponse xsts = authorizeWithXsts(xbl.token());
        MinecraftToken mc = loginWithXbox(xsts.userHash(), xsts.token());
        Profile profile = fetchProfile(mc.token());
        return new MinecraftSession(mc.token(), mc.expiresAt(), profile.id(), profile.name());
    }

    private XblResponse authenticateWithXboxLive(String msAccessToken)
            throws IOException, InterruptedException {
        JsonObject props = new JsonObject();
        props.addProperty("AuthMethod", "RPS");
        props.addProperty("SiteName", "user.auth.xboxlive.com");
        props.addProperty("RpsTicket", "d=" + msAccessToken);
        JsonObject root = new JsonObject();
        root.add("Properties", props);
        root.addProperty("RelyingParty", "http://auth.xboxlive.com");
        root.addProperty("TokenType", "JWT");
        return postJsonForXbl(xblUrl, root);
    }

    private XblResponse authorizeWithXsts(String xblToken)
            throws IOException, InterruptedException {
        JsonObject props = new JsonObject();
        props.addProperty("SandboxId", "RETAIL");
        JsonArray tokens = new JsonArray();
        tokens.add(xblToken);
        props.add("UserTokens", tokens);
        JsonObject root = new JsonObject();
        root.add("Properties", props);
        root.addProperty("RelyingParty", "rp://api.minecraftservices.com/");
        root.addProperty("TokenType", "JWT");
        return postJsonForXbl(xstsUrl, root);
    }

    private XblResponse postJsonForXbl(String url, JsonObject body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("x-xbl-contract-version", "1")
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)))
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 401 && url.equals(xstsUrl)) {
            // XSTS communicates account-specific failures via the body's
            // XErr code — most commonly 2148916233 ("account is not linked
            // to Xbox Live") or 2148916238 ("under-18 region restriction").
            // Surface these as actionable errors rather than a bare 401.
            String body2 = response.body();
            String reason;
            try {
                JsonObject json = JsonParser.parseString(body2).getAsJsonObject();
                long xerr = json.has("XErr") ? json.get("XErr").getAsLong() : -1;
                reason = switch ((int) xerr) {
                    case (int) 2148916233L -> "Microsoft account has no Xbox Live profile";
                    case (int) 2148916235L -> "Xbox Live is not available in your region";
                    case (int) 2148916236L -> "Adult verification needed on this Xbox account";
                    case (int) 2148916237L -> "Adult verification needed on this Xbox account (South Korea)";
                    case (int) 2148916238L -> "Account is under 18 and needs to be added to a Family group";
                    default -> "XSTS error " + xerr;
                };
            } catch (RuntimeException e) {
                reason = "XSTS authorization failed";
            }
            throw new AuthException(reason + " (response: " + body2 + ")");
        }
        if (response.statusCode() != 200) {
            throw new AuthException("Xbox Live request to " + url + " failed: HTTP "
                    + response.statusCode() + " — " + response.body());
        }
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        String token = json.get("Token").getAsString();
        JsonArray xui = json.getAsJsonObject("DisplayClaims").getAsJsonArray("xui");
        String userHash = xui.get(0).getAsJsonObject().get("uhs").getAsString();
        return new XblResponse(token, userHash);
    }

    private MinecraftToken loginWithXbox(String userHash, String xstsToken)
            throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("identityToken", "XBL3.0 x=" + userHash + ";" + xstsToken);
        HttpRequest request = HttpRequest.newBuilder(URI.create(mojangLoginUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)))
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new AuthException("Mojang login_with_xbox failed: HTTP "
                    + response.statusCode() + " — " + response.body());
        }
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        String accessToken = json.get("access_token").getAsString();
        long expiresIn = json.has("expires_in") ? json.get("expires_in").getAsLong() : 86400L;
        return new MinecraftToken(accessToken, Instant.now().plusSeconds(expiresIn));
    }

    private Profile fetchProfile(String mcAccessToken) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(profileUrl))
                .header("Authorization", "Bearer " + mcAccessToken)
                .header("Accept", "application/json")
                .GET()
                .timeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) {
            throw new AuthException("Mojang account has no Minecraft profile — you may need to"
                    + " purchase the game or migrate from a legacy account.");
        }
        if (response.statusCode() != 200) {
            throw new AuthException("Profile fetch failed: HTTP " + response.statusCode()
                    + " — " + response.body());
        }
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        return new Profile(json.get("id").getAsString(), json.get("name").getAsString());
    }

    /**
     * Build an {@code application/x-www-form-urlencoded} body from
     * alternating key/value strings. Caller-owned ordering; no escaping
     * beyond standard URL encoding.
     */
    static String form(String... kvs) {
        if (kvs.length % 2 != 0) {
            throw new IllegalArgumentException("form() expects alternating key/value strings");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kvs.length; i += 2) {
            if (i > 0) sb.append('&');
            sb.append(URLEncoder.encode(kvs[i], StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(kvs[i + 1], StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    public record DeviceCodeResponse(
            String deviceCode,
            String userCode,
            String verificationUri,
            int intervalSeconds,
            Duration expiresIn
    ) {}

    public record TokenResponse(
            String accessToken,
            String refreshToken,
            Instant accessTokenExpiry
    ) {
        static TokenResponse fromJson(JsonObject json) {
            String accessToken = json.get("access_token").getAsString();
            String refreshToken = json.has("refresh_token")
                    ? json.get("refresh_token").getAsString() : null;
            long expiresIn = json.has("expires_in") ? json.get("expires_in").getAsLong() : 3600L;
            return new TokenResponse(accessToken, refreshToken,
                    Instant.now().plusSeconds(expiresIn));
        }
    }

    public record MinecraftSession(
            String mcAccessToken,
            Instant mcAccessTokenExpiry,
            String uuid,
            String username
    ) {}

    private record XblResponse(String token, String userHash) {}

    private record MinecraftToken(String token, Instant expiresAt) {}

    private record Profile(String id, String name) {}

    /**
     * Unchecked because almost every caller treats auth failure as a
     * build-fatal "re-run :allayLogin" condition; the message carries
     * actionable text rather than relying on the stack trace.
     */
    public static final class AuthException extends RuntimeException {
        public AuthException(String message) {
            super(message);
        }
    }
}

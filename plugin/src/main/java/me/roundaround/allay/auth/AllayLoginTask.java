package me.roundaround.allay.auth;

import me.roundaround.allay.AllayTaskGroups;

import org.gradle.api.DefaultTask;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Runs the Microsoft OAuth Device Code Flow interactively from
 * {@code stdout}, exchanges the resulting token for a Minecraft
 * session, and persists the credentials to
 * {@code {gradleUserHome}/caches/allay/auth/credentials.json} for
 * every {@code :runClientAuthenticated} invocation on this machine
 * to reuse (SPEC §5.12).
 *
 * <p>Marked {@code notCompatibleWithConfigurationCache} for two
 * reasons:
 * <ul>
 *   <li>It writes a global mutable file (the credentials cache);
 *       its outputs are not declared via {@code @OutputFile}
 *       because they're outside the project tree.</li>
 *   <li>It prompts the user via stdout and blocks on user action;
 *       a configuration-cache hit would silently skip the prompt
 *       and leave the user wondering why nothing happens.</li>
 * </ul>
 *
 * <h2>UX</h2>
 *
 * Prints a single block to stdout:
 *
 * <pre>
 * Allay: sign in to Minecraft
 *
 *   1. Open https://www.microsoft.com/link in any browser
 *   2. Enter code:  ABCD-EFGH
 *   3. Sign in with your Microsoft account
 *
 * Waiting for you to complete sign-in...
 * </pre>
 *
 * Then polls the token endpoint every {@code interval} seconds (~5s
 * per RFC 8628) until the user completes the flow or the device code
 * expires (~15 minutes typically).
 */
public abstract class AllayLoginTask extends DefaultTask {

    @Input
    public abstract Property<String> getAuthDir();

    @Input
    public abstract Property<String> getClientId();

    public AllayLoginTask() {
        setGroup(AllayTaskGroups.AUTH);
        setDescription("Sign in to a Microsoft / Minecraft account once; the cached login serves every Allay project on this machine.");
        notCompatibleWithConfigurationCache(
                "AllayLoginTask is interactive and writes a global credentials file outside the project tree.");
    }

    @TaskAction
    public void login() throws IOException, InterruptedException {
        Path authDir = Path.of(getAuthDir().get());
        CredentialsStore store = new CredentialsStore(authDir);

        MicrosoftAuthClient client = new MicrosoftAuthClient(
                getClientId().get(),
                MicrosoftAuthClient.DEFAULT_DEVICE_CODE_URL,
                MicrosoftAuthClient.DEFAULT_TOKEN_URL,
                MicrosoftAuthClient.DEFAULT_XBL_URL,
                MicrosoftAuthClient.DEFAULT_XSTS_URL,
                MicrosoftAuthClient.DEFAULT_MOJANG_LOGIN_URL,
                MicrosoftAuthClient.DEFAULT_PROFILE_URL);

        MicrosoftAuthClient.DeviceCodeResponse device = client.requestDeviceCode();

        getLogger().lifecycle("");
        getLogger().lifecycle("Allay: sign in to Minecraft");
        getLogger().lifecycle("");
        getLogger().lifecycle("  1. Open {} in any browser", device.verificationUri());
        getLogger().lifecycle("  2. Enter code:  {}", device.userCode());
        getLogger().lifecycle("  3. Sign in with your Microsoft account");
        getLogger().lifecycle("");
        getLogger().lifecycle("Waiting for you to complete sign-in (this prompt expires in {} minutes)...",
                device.expiresIn().toMinutes());

        MicrosoftAuthClient.TokenResponse tokens = client.pollForToken(
                device, ms -> {
                    try {
                        Thread.sleep(ms);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                });

        MicrosoftAuthClient.MinecraftSession session =
                client.exchangeForMinecraftSession(tokens.accessToken());

        MinecraftCredentials credentials = new MinecraftCredentials(
                tokens.refreshToken(),
                tokens.accessToken(),
                tokens.accessTokenExpiry(),
                session.mcAccessToken(),
                session.mcAccessTokenExpiry(),
                session.uuid(),
                session.username());
        store.write(credentials);

        getLogger().lifecycle("");
        getLogger().lifecycle("Signed in as {} (UUID {}). Credentials cached at {}.",
                session.username(), session.uuid(), store.credentialsFile());
        getLogger().lifecycle("Use :runClientAuthenticated to launch the game with this account.");
    }
}

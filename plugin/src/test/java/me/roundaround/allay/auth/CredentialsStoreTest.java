package me.roundaround.allay.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CredentialsStoreTest {

    @TempDir Path tmp;

    private static MinecraftCredentials sample() {
        return new MinecraftCredentials(
                "M.R3_BAY.refresh-token-blob",
                "ms-access-token",
                Instant.parse("2026-05-16T13:00:00Z"),
                "mc-access-token",
                Instant.parse("2026-05-17T12:00:00Z"),
                "069a79f444e94726a5befca90e38aaf5",
                "Notch");
    }

    @Test
    void readReturnsEmptyWhenFileMissing() {
        CredentialsStore store = new CredentialsStore(tmp);
        assertTrue(store.read().isEmpty());
    }

    @Test
    void writeThenReadRoundTripsAllFields() {
        CredentialsStore store = new CredentialsStore(tmp);
        MinecraftCredentials creds = sample();
        store.write(creds);

        Optional<MinecraftCredentials> readBack = store.read();
        assertTrue(readBack.isPresent());
        assertEquals(creds, readBack.get());
    }

    @Test
    void readReturnsEmptyOnCorruptedJson() throws IOException {
        CredentialsStore store = new CredentialsStore(tmp);
        Files.createDirectories(tmp);
        Files.writeString(store.credentialsFile(), "{ this is not valid json",
                StandardCharsets.UTF_8);
        assertTrue(store.read().isEmpty(),
                "corrupted JSON degrades to 'no credentials' so the user re-runs allayLogin");
    }

    @Test
    void writeCreatesParentDir() {
        Path nested = tmp.resolve("a/b/c/auth");
        assertFalse(Files.exists(nested), "parent dir does not pre-exist");
        CredentialsStore store = new CredentialsStore(nested);
        store.write(sample());
        assertTrue(Files.exists(store.credentialsFile()));
    }

    @Test
    void writeIsAtomic() throws IOException {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(sample());

        // The tmp sidecar must not survive a successful write.
        Path sidecar = store.credentialsFile().resolveSibling("credentials.json.tmp");
        assertFalse(Files.exists(sidecar), "tmp file should be moved into place, not left behind");
    }

    @Test
    void deleteRemovesFileAndReturnsTrue() {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(sample());
        assertTrue(Files.exists(store.credentialsFile()));

        assertTrue(store.delete());
        assertFalse(Files.exists(store.credentialsFile()));
    }

    @Test
    void deleteOnMissingFileReturnsFalse() {
        CredentialsStore store = new CredentialsStore(tmp);
        assertFalse(store.delete());
    }

    @Test
    void overwriteReplacesPriorContent() {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(sample());

        MinecraftCredentials updated = new MinecraftCredentials(
                "new-refresh", "new-ms", Instant.parse("2026-05-16T14:00:00Z"),
                "new-mc", Instant.parse("2026-05-17T13:00:00Z"),
                "069a79f444e94726a5befca90e38aaf5", "NotchRenamed");
        store.write(updated);

        Optional<MinecraftCredentials> readBack = store.read();
        assertTrue(readBack.isPresent());
        assertEquals("NotchRenamed", readBack.get().username());
        assertEquals("new-refresh", readBack.get().refreshToken());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void filePermsAreOwnerOnlyOnPosix() throws IOException {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(sample());

        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(store.credentialsFile());
        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms,
                "credentials file must be 0600");
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void dirPermsAreOwnerOnlyOnPosix() throws IOException {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(sample());

        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(tmp);
        assertEquals(Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE), perms,
                "credentials dir must be 0700");
    }

    @Test
    void defaultAuthDirSitsUnderAllayCache() {
        Path gradleUserHome = tmp.resolve("gradle-home");
        Path authDir = CredentialsStore.defaultAuthDir(gradleUserHome);
        assertEquals(gradleUserHome.resolve("caches/allay/auth"), authDir);
    }
}

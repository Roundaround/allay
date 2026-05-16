package me.roundaround.allay.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Persists {@link MinecraftCredentials} to a single per-machine global
 * file at {@code {gradleUserHome}/caches/allay/auth/credentials.json}.
 *
 * <h2>Atomicity</h2>
 *
 * Writes go to a sibling {@code credentials.json.tmp}, then
 * {@link Files#move move} the tmp file into place with
 * {@link StandardCopyOption#ATOMIC_MOVE ATOMIC_MOVE}. Concurrent Gradle
 * invocations across two projects can't corrupt the file mid-write.
 *
 * <h2>File permissions</h2>
 *
 * The refresh token is the long-lived sensitive credential; an attacker
 * with read access could mint Minecraft access tokens indefinitely. We
 * therefore restrict the file (and its parent dir) to owner-only access:
 *
 * <ul>
 *   <li>POSIX: {@code chmod 600} on the file, {@code chmod 700} on the
 *       parent. Applied via {@link Files#setPosixFilePermissions}.</li>
 *   <li>Windows: ACL trimmed to the current user's
 *       {@code READ_DATA + WRITE_DATA + APPEND_DATA + DELETE} (the
 *       Java equivalents). Other principals get nothing.</li>
 * </ul>
 *
 * <p>OS-keychain integration (Windows Credential Manager / macOS
 * Keychain / Linux libsecret) is intentionally out of scope for v1 —
 * file permissions match what Prism Launcher and Mojang's official
 * launcher use as their fallback when keychain integration is
 * unavailable.
 *
 * <h2>JSON shape</h2>
 *
 * Stored as a single flat object with ISO-8601 string expiries:
 *
 * <pre>{@code
 * {
 *   "refreshToken": "...",
 *   "msAccessToken": "...",
 *   "msAccessTokenExpiry": "2026-05-16T13:00:00Z",
 *   "mcAccessToken": "...",
 *   "mcAccessTokenExpiry": "2026-05-17T12:00:00Z",
 *   "uuid": "069a79f4...",
 *   "username": "Notch"
 * }
 * }</pre>
 */
public final class CredentialsStore {

    private static final String FILE_NAME = "credentials.json";

    private final Path credentialsFile;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public CredentialsStore(Path authDir) {
        this.credentialsFile = authDir.resolve(FILE_NAME);
    }

    /**
     * The full path to the credentials file. Useful for tasks that
     * want to declare it as a CC-tracked input.
     */
    public Path credentialsFile() {
        return credentialsFile;
    }

    /**
     * The conventional auth directory under the per-Gradle-user-home
     * Allay cache. The {@code auth/} sibling to {@code game/} keeps
     * credentials separate from game artifacts (so a
     * {@code cleanGameArtifacts} wipe doesn't take the login with it).
     */
    public static Path defaultAuthDir(Path gradleUserHome) {
        return gradleUserHome.resolve("caches/allay/auth");
    }

    /**
     * Read the persisted credentials. Returns {@link Optional#empty()}
     * when the file doesn't exist (user hasn't run {@code allayLogin}
     * yet) or fails to parse (corrupted on disk).
     */
    public Optional<MinecraftCredentials> read() {
        if (!Files.exists(credentialsFile)) {
            return Optional.empty();
        }
        try {
            String json = Files.readString(credentialsFile, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            return Optional.of(new MinecraftCredentials(
                    stringOrNull(root, "refreshToken"),
                    stringOrNull(root, "msAccessToken"),
                    instantOrNull(root, "msAccessTokenExpiry"),
                    stringOrNull(root, "mcAccessToken"),
                    instantOrNull(root, "mcAccessTokenExpiry"),
                    stringOrNull(root, "uuid"),
                    stringOrNull(root, "username")));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + credentialsFile, e);
        } catch (RuntimeException e) {
            // Corrupted JSON / bad shape: treat as "no credentials"
            // rather than failing every build. The user re-runs
            // :allayLogin to recover.
            return Optional.empty();
        }
    }

    /**
     * Write the credentials atomically (tmpfile + move) with restrictive
     * file perms. Creates the parent dir if missing.
     */
    public void write(MinecraftCredentials credentials) {
        try {
            Path parent = credentialsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
                restrictDirPermissions(parent);
            }

            JsonObject root = new JsonObject();
            root.addProperty("refreshToken", credentials.refreshToken());
            root.addProperty("msAccessToken", credentials.msAccessToken());
            if (credentials.msAccessTokenExpiry() != null) {
                root.addProperty("msAccessTokenExpiry", credentials.msAccessTokenExpiry().toString());
            }
            root.addProperty("mcAccessToken", credentials.mcAccessToken());
            if (credentials.mcAccessTokenExpiry() != null) {
                root.addProperty("mcAccessTokenExpiry", credentials.mcAccessTokenExpiry().toString());
            }
            root.addProperty("uuid", credentials.uuid());
            root.addProperty("username", credentials.username());

            Path tmp = credentialsFile.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(tmp, gson.toJson(root), StandardCharsets.UTF_8);
            restrictFilePermissions(tmp);

            try {
                Files.move(tmp, credentialsFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException atomicNotSupported) {
                // Cross-filesystem move (rare in our case — parent is fixed):
                // fall back to non-atomic and accept the tiny race window.
                Files.move(tmp, credentialsFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write " + credentialsFile, e);
        }
    }

    /**
     * Delete the credentials file if it exists. No-op when already gone.
     * Returns {@code true} iff a file was actually removed.
     */
    public boolean delete() {
        try {
            return Files.deleteIfExists(credentialsFile);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to delete " + credentialsFile, e);
        }
    }

    private static String stringOrNull(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    private static Instant instantOrNull(JsonObject obj, String key) {
        String s = stringOrNull(obj, key);
        return s == null ? null : Instant.parse(s);
    }

    /**
     * Owner-only read/write/execute on the directory. POSIX: 0700.
     * Windows: ACL trimmed to the current user. Failures here are
     * non-fatal — log via the caller's logger and continue, since the
     * credentials still land successfully even if perms can't be tightened
     * on some exotic filesystem.
     */
    private static void restrictDirPermissions(Path dir) throws IOException {
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        } else {
            tryRestrictAcl(dir, true);
        }
    }

    /**
     * Owner-only read/write on the file. POSIX: 0600. Windows: ACL
     * trimmed to the current user only.
     */
    static void restrictFilePermissions(Path file) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(file, perms);
        } else {
            tryRestrictAcl(file, false);
        }
    }

    /**
     * Windows ACL tightening — sets the ACL to a single entry: current
     * user, {@code ALLOW}, full file/dir access. All other principals
     * lose access. Non-fatal on failure.
     */
    private static void tryRestrictAcl(Path path, boolean isDir) {
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (view == null) {
            return;
        }
        try {
            UserPrincipal owner = view.getOwner();
            EnumSet<AclEntryPermission> perms = EnumSet.of(
                    AclEntryPermission.READ_DATA,
                    AclEntryPermission.WRITE_DATA,
                    AclEntryPermission.APPEND_DATA,
                    AclEntryPermission.READ_ATTRIBUTES,
                    AclEntryPermission.WRITE_ATTRIBUTES,
                    AclEntryPermission.READ_NAMED_ATTRS,
                    AclEntryPermission.WRITE_NAMED_ATTRS,
                    AclEntryPermission.DELETE,
                    AclEntryPermission.READ_ACL,
                    AclEntryPermission.SYNCHRONIZE);
            if (isDir) {
                perms.add(AclEntryPermission.LIST_DIRECTORY);
                perms.add(AclEntryPermission.ADD_FILE);
                perms.add(AclEntryPermission.ADD_SUBDIRECTORY);
                perms.add(AclEntryPermission.DELETE_CHILD);
                perms.add(AclEntryPermission.EXECUTE);
            }
            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(perms)
                    .build();
            view.setAcl(List.of(entry));
        } catch (IOException ignored) {
            // Best-effort. Some filesystems (network mounts, virtual
            // FUSE mounts) don't support ACL writes; users on those
            // accept the looser default perms.
        }
    }
}

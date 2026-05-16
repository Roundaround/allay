package me.roundaround.allay.auth;

import org.gradle.testfixtures.ProjectBuilder;
import org.gradle.api.Project;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllayLogoutWhoamiTaskTest {

    @TempDir Path tmp;

    @Test
    void logoutDeletesCredentialsWhenPresent() throws IOException {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt", "ms", Instant.now().plus(Duration.ofHours(1)),
                "mc", Instant.now().plus(Duration.ofHours(24)),
                "069a79f444e94726a5befca90e38aaf5", "Notch"));
        assertTrue(java.nio.file.Files.exists(store.credentialsFile()));

        Project project = ProjectBuilder.builder().build();
        AllayLogoutTask task = project.getTasks().register("allayLogout", AllayLogoutTask.class).get();
        task.getAuthDir().set(tmp.toString());
        task.logout();

        assertFalse(java.nio.file.Files.exists(store.credentialsFile()));
    }

    @Test
    void logoutIsNoOpWhenNotLoggedIn() {
        Project project = ProjectBuilder.builder().build();
        AllayLogoutTask task = project.getTasks().register("allayLogout", AllayLogoutTask.class).get();
        task.getAuthDir().set(tmp.toString());
        // Should not throw — just lifecycle-log "nothing to clear".
        task.logout();
    }

    @Test
    void whoamiPrintsNotLoggedInWhenAbsent() {
        Project project = ProjectBuilder.builder().build();
        AllayWhoamiTask task = project.getTasks().register("allayWhoami", AllayWhoamiTask.class).get();
        task.getAuthDir().set(tmp.toString());
        task.whoami(); // Just exercising the no-credentials path.
    }

    @Test
    void whoamiRendersExpiryWindows() {
        CredentialsStore store = new CredentialsStore(tmp);
        store.write(new MinecraftCredentials(
                "rt", "ms", Instant.now().plus(Duration.ofMinutes(30)),
                "mc", Instant.now().plus(Duration.ofHours(20)),
                "069a79f444e94726a5befca90e38aaf5", "Notch"));

        Project project = ProjectBuilder.builder().build();
        AllayWhoamiTask task = project.getTasks().register("allayWhoami", AllayWhoamiTask.class).get();
        task.getAuthDir().set(tmp.toString());
        // Just exercising — output goes through Gradle's logger, hard to
        // capture from a ProjectBuilder build. The integration test
        // covers stdout capture; here we just verify no exception.
        task.whoami();
    }
}

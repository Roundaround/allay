package me.roundaround.allay.auth;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinecraftCredentialsTest {

    private static MinecraftCredentials sample(Instant msExpiry, Instant mcExpiry) {
        return new MinecraftCredentials(
                "M.R3_BAY.refresh-token-blob",
                "EwBoBAA…ms-access-token…",
                msExpiry,
                "eyJhbGc…mc-access-token…",
                mcExpiry,
                "069a79f444e94726a5befca90e38aaf5",
                "Notch");
    }

    @Test
    void roundTripsThroughJavaSerialization() throws IOException, ClassNotFoundException {
        Instant now = Instant.parse("2026-05-16T12:00:00Z");
        MinecraftCredentials creds = sample(
                now.plus(Duration.ofHours(1)),
                now.plus(Duration.ofHours(24)));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(creds);
        }
        Object readBack;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            readBack = ois.readObject();
        }
        assertEquals(creds, readBack);
    }

    @Test
    void msAccessTokenExpiryHonorsSkew() {
        Instant now = Instant.parse("2026-05-16T12:00:00Z");
        // Expires in 90 seconds → already considered expired (within 2-min skew).
        MinecraftCredentials almostExpired = sample(
                now.plus(Duration.ofSeconds(90)),
                now.plus(Duration.ofHours(24)));
        assertTrue(almostExpired.isMsAccessTokenExpired(now),
                "token expiring inside the 2-min skew window counts as expired");

        // Expires in 5 minutes → not yet expired.
        MinecraftCredentials freshEnough = sample(
                now.plus(Duration.ofMinutes(5)),
                now.plus(Duration.ofHours(24)));
        assertFalse(freshEnough.isMsAccessTokenExpired(now));
    }

    @Test
    void mcAccessTokenExpiryHonorsSkew() {
        Instant now = Instant.parse("2026-05-16T12:00:00Z");
        MinecraftCredentials almostExpired = sample(
                now.plus(Duration.ofHours(1)),
                now.plus(Duration.ofSeconds(60)));
        assertTrue(almostExpired.isMcAccessTokenExpired(now));

        MinecraftCredentials freshEnough = sample(
                now.plus(Duration.ofHours(1)),
                now.plus(Duration.ofHours(6)));
        assertFalse(freshEnough.isMcAccessTokenExpired(now));
    }

    @Test
    void nullExpiryCountsAsExpired() {
        Instant now = Instant.parse("2026-05-16T12:00:00Z");
        MinecraftCredentials noExpiry = new MinecraftCredentials(
                "refresh", "ms", null, "mc", null,
                "069a79f444e94726a5befca90e38aaf5", "Notch");
        assertTrue(noExpiry.isMsAccessTokenExpired(now));
        assertTrue(noExpiry.isMcAccessTokenExpired(now));
    }
}

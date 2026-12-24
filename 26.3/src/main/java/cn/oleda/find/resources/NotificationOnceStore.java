package cn.oleda.find.resources;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Properties;

/** Atomic cross-launch marker for true once-only update notifications. */
public final class NotificationOnceStore {
    private static final Object LOCK = new Object();

    private NotificationOnceStore() {
    }

    public static boolean claim(Path configDirectory, String channel, String identity) {
        if (configDirectory == null || blank(channel) || blank(identity)) {
            return false;
        }
        synchronized (LOCK) {
            Path marker = marker(configDirectory);
            Properties values = load(marker);
            String key = "shown." + digest(channel);
            String value = digest(identity);
            if (value.equals(values.getProperty(key))) {
                return false;
            }
            values.setProperty(key, value);
            store(marker, values);
            return true;
        }
    }

    public static boolean isClaimed(Path configDirectory, String channel, String identity) {
        if (configDirectory == null || blank(channel) || blank(identity)) {
            return false;
        }
        synchronized (LOCK) {
            return digest(identity).equals(load(marker(configDirectory))
                    .getProperty("shown." + digest(channel)));
        }
    }

    private static Path marker(Path configDirectory) {
        return configDirectory.toAbsolutePath().normalize()
                .resolve("oleda").resolve("notification-once.json");
    }

    private static Properties load(Path marker) {
        Properties values = new Properties();
        if (!Files.isRegularFile(marker)) return values;
        try (InputStream input = Files.newInputStream(marker)) {
            values.load(input);
        } catch (IOException | IllegalArgumentException ignored) {
            values.clear();
        }
        return values;
    }

    private static void store(Path marker, Properties values) {
        try {
            Files.createDirectories(marker.getParent());
            Path temporary = Files.createTempFile(
                    marker.getParent(), "notification-once-", ".tmp");
            try (OutputStream output = Files.newOutputStream(temporary)) {
                values.store(output, "OlEDA one-shot notification markers");
            }
            try {
                Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicUnsupported) {
                Files.move(temporary, marker, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException error) {
            System.err.println("[Oleda][notification] 无法保存一次性通知标记: "
                    + error.getMessage());
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

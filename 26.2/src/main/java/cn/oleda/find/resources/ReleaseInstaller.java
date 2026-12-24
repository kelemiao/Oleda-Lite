package cn.oleda.find.resources;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

/** Standalone JDK launch after shutdown, so Fabric has released the old mod file. */
public final class ReleaseInstaller {
    private ReleaseInstaller() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("Missing release installer arguments");
        var game = ProcessHandle.of(Long.parseLong(args[0]));
        if (game.isPresent()) game.get().onExit().get();
        Path installed = Path.of(args[1]), staged = Path.of(args[2]);
        if (!sha256(staged).equals(args[4])) throw new IOException("Staged update changed");
        IOException lastError = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            if (!sha256(installed).equals(args[3])) throw new IOException("Installed mod changed before update");
            Path replacement = Files.createTempFile(installed.getParent(), "oleda-", ".pending");
            try {
                Files.copy(staged, replacement, StandardCopyOption.REPLACE_EXISTING);
                if (!sha256(replacement).equals(args[4])) throw new IOException("Update copy failed verification");
                Path backups = Files.createDirectories(staged.getParent().resolve("backups"));
                Path backup = backups.resolve(args[3] + ".jar");
                if (!Files.isRegularFile(backup)) Files.copy(installed, backup);
                Files.move(replacement, installed, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                Files.delete(staged);
                System.out.println("Installed verified Oleda update: " + installed);
                return;
            } catch (IOException error) {
                lastError = error;
                TimeUnit.MILLISECONDS.sleep(400);
            } finally {
                Files.deleteIfExists(replacement);
            }
        }
        throw lastError;
    }

    static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}

package cn.oleda.find;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * XFG1 离线索引包的认证解密器。
 *
 * <p>密钥来源(2026-09-19 起):**不再内置**。旧版把 32B 密钥经 XOR 掩码藏在类里
 * (解包 mod ≈20 行即可还原);现在密钥只保存在 bot 服务器,进服务器完成在线校验后
 * 由 SecureSession 下发到内存,退出即清零。随包的 worldgen.xfg 只是密文——
 * 拿到 mod 本体而没有服务器会话,解不开任何结构数据。
 */
final class OfflinePackageCodec {

	private static final byte[] MAGIC = {'X', 'F', 'G', '1'};
	private static final int VERSION = 1;
	private static final int NONCE_BYTES = 12;
	private static final int HEADER_BYTES = MAGIC.length + 1 + NONCE_BYTES;

	private OfflinePackageCodec() {
	}

	static InputStream open(Path file, byte[] key) throws IOException {
		return openStream(Files.newInputStream(file), key);
	}

	/** Standalone mods keep their own data; the dual-version pack stores identical assets in its shell. */
    static InputStream openResource(String resource, byte[] key) throws IOException {
        return openStream(openEmbeddedResource(resource), key);
    }

    /** Read large encrypted blobs through ZipFile, avoiding Knot's large-resource stream wrapper. */
    static InputStream openEmbeddedResource(String resource) throws IOException {
        java.util.List<Path> origins = new java.util.ArrayList<>();
        try {
            origins.add(Paths.get(OfflinePackageCodec.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
            net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("oleda-versionpack")
                    .ifPresent(mod -> origins.addAll(mod.getOrigin().getPaths()));
        } catch (Exception error) {
            System.out.println("[Oleda] Resource origins unavailable; using classpath fallback: " + error);
        }
        for (Path origin : origins) {
            try {
                InputStream input = openArchiveResource(origin, resource);
                if (input != null) {
                    System.out.println("[Oleda] Embedded resource via ZipFile: " + resource + " from " + origin.getFileName());
                    return input;
                }
            } catch (IOException error) {
                System.out.println("[Oleda] Resource archive unreadable: " + origin + " " + error);
            }
        }
        InputStream input = OfflinePackageCodec.class.getResourceAsStream(resource);
        if (input == null) throw new IOException("Embedded resource missing: " + resource);
        return input;
    }

    /** Materialize before closing the ZIP so callers never retain an invalid entry stream. */
    static InputStream openArchiveResource(Path archive, String resource) throws IOException {
        if (!Files.isRegularFile(archive)) return null;
        String name = resource.startsWith("/") ? resource.substring(1) : resource;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) return null;
            try (InputStream input = zip.getInputStream(entry)) {
                return new ByteArrayInputStream(input.readAllBytes());
            }
        }
    }

	static InputStream openStream(InputStream input, byte[] key) throws IOException {
		if (key == null || key.length != 32) {
			throw new IOException("离线包密钥无效（需要服务器会话密钥）");
		}
		try {
			byte[] header = input.readNBytes(HEADER_BYTES);
			if (header.length != HEADER_BYTES || !Arrays.equals(MAGIC, Arrays.copyOf(header, MAGIC.length))) {
				throw new IOException("离线包不是 XFG1 格式");
			}
			if (Byte.toUnsignedInt(header[MAGIC.length]) != VERSION) {
				throw new IOException("离线包版本不受支持");
			}
			byte[] nonce = Arrays.copyOfRange(header, MAGIC.length + 1, HEADER_BYTES);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
			return new CipherInputStream(input, cipher);
		} catch (GeneralSecurityException | IOException e) {
			try {
				input.close();
			} catch (IOException ignored) {
			}
			if (e instanceof IOException io) throw io;
			throw new IOException("离线包解密器初始化失败", e);
		}
	}
}

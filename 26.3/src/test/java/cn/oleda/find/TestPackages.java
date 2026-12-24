package cn.oleda.find;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Assumptions;

public final class TestPackages {

	public static final byte[] KEY = new byte[] {
			0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x01,
			0x12, 0x23, 0x34, 0x45, 0x56, 0x67, 0x70, 0x02,
			0x13, 0x24, 0x35, 0x46, 0x57, 0x60, 0x71, 0x03,
			0x14, 0x25, 0x36, 0x47, 0x50, 0x61, 0x72, 0x04
	};

	private TestPackages() {
	}

	/**
	 * 真实离线数据(worldgen.xfg)的会话密钥 —— 2026-09-19 起密钥不再进仓库/进包,
	 * 只保存在 bot 服务器与开发者本机的私密文件里。测试按需读取,取不到就跳过:
	 * <ol>
	 *   <li>系统属性 {@code -Doleda.dataKey=<base64url>};</li>
	 *   <li>或文件 {@code -Doleda.dataKeyFile=<path>}(缺省 {@code ~/.oleda-secrets/data-key.txt},一行 base64url)。</li>
	 * </ol>
	 */
	static byte[] dataKeyOrSkip() {
		String b64 = System.getProperty("oleda.dataKey");
		if (b64 == null || b64.isBlank()) {
			Path file = Path.of(System.getProperty("oleda.dataKeyFile",
					System.getProperty("user.home") + "/.oleda-secrets/data-key.txt"));
			try {
				if (Files.isRegularFile(file)) {
					for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
						String t = line.trim();
						if (!t.isEmpty() && !t.startsWith("#")) {
							b64 = t;
							break;
						}
					}
				}
			} catch (IOException ignored) {
			}
		}
		Assumptions.assumeTrue(b64 != null && !b64.isBlank(),
				"未提供真实数据密钥(-Doleda.dataKey 或 ~/.oleda-secrets/data-key.txt),跳过");
		byte[] key = Base64.getUrlDecoder().decode(b64.trim());
		Assumptions.assumeTrue(key.length == 32, "数据密钥长度必须为 32 字节");
		return key;
	}

	static Path xfg(String json) throws IOException {
		Path gzip = Files.createTempFile("oleda-test", ".json.gz");
		try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(gzip))) {
			output.write(json.getBytes(StandardCharsets.UTF_8));
		}
		Path encrypted = Files.createTempFile("oleda-test", ".xfg");
		try {
			byte[] nonce = new byte[12];
			new SecureRandom().nextBytes(nonce);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, nonce));
			byte[] payload = cipher.doFinal(Files.readAllBytes(gzip));
			byte[] file = new byte[17 + payload.length];
			file[0] = 'X';
			file[1] = 'F';
			file[2] = 'G';
			file[3] = '1';
			file[4] = 1;
			System.arraycopy(nonce, 0, file, 5, nonce.length);
			System.arraycopy(payload, 0, file, 17, payload.length);
			Files.write(encrypted, file);
			return encrypted;
		} catch (GeneralSecurityException e) {
			throw new IOException(e);
		} finally {
			Files.deleteIfExists(gzip);
		}
	}

	static Path plaintextGzip(String json) throws IOException {
		Path file = Files.createTempFile("oleda-test", ".json.gz");
		try (GZIPOutputStream output = new GZIPOutputStream(Files.newOutputStream(file))) {
			output.write(json.getBytes(StandardCharsets.UTF_8));
		}
		return file;
	}

	static String audited(String body) {
		return "{\"format\":\"xaero-find-worldgen\",\"schemaVersion\":2,\"coverage\":{\"failed\":[]},"
				+ body.trim().substring(1);
	}
}

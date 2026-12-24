package cn.oleda.find;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;

/** Decode shipped lossless WebP once; persist only authenticated encrypted PNGs, never keys. */
final class LosslessImageCache {
    private static final int LIMIT = 16 << 20;
    private static final byte[] FORMAT = {'O','I','C',1};
    private LosslessImageCache() {}

    static byte[] png(byte[] source, Path directory, byte[] key) throws IOException {
        if (source.length > LIMIT) throw new IOException("Image exceeds cache budget");
        byte[] identity;
        try { identity = MessageDigest.getInstance("SHA-256").digest(source); }
        catch (GeneralSecurityException e) { throw new IOException(e); }
        Path file = directory == null ? null : directory.resolve(HexFormat.of().formatHex(identity) + ".oic");
        if (file != null && key != null) {
            try {
                if (Files.size(file) <= LIMIT + 32) {
                    byte[] cached = Files.readAllBytes(file);
                    if (cached.length > 32 && java.util.Arrays.equals(FORMAT, java.util.Arrays.copyOf(cached,4))) {
                        return crypt(Cipher.DECRYPT_MODE, key, java.util.Arrays.copyOfRange(cached,4,16),
                                identity, java.util.Arrays.copyOfRange(cached,16,cached.length));
                    }
                }
            } catch (IOException | GeneralSecurityException ignored) { /* stale/corrupt: rebuild */ }
        }
        byte[] png = decode(source);
        if (file != null && key != null) {
            Path temporary = null;
            try {
                Files.createDirectories(directory);
                byte[] nonce = new byte[12]; new SecureRandom().nextBytes(nonce);
                byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE,key,nonce,identity,png);
                temporary = Files.createTempFile(directory,"image-", ".tmp");
                try(var out = Files.newOutputStream(temporary)) { out.write(FORMAT);out.write(nonce);out.write(ciphertext); }
                try { Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException e) { Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING); }
            } catch (IOException | GeneralSecurityException ignored) { /* read-only disk: retain memory copy */ }
            finally { if (temporary != null) try { Files.deleteIfExists(temporary); } catch(IOException ignored) {} }
        }
        return png;
    }

    private static byte[] crypt(int mode, byte[] key, byte[] nonce, byte[] identity, byte[] data)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(FORMAT); cipher.updateAAD(identity);
        return cipher.doFinal(data);
    }

    private static byte[] decode(byte[] source) throws IOException {
        var reader = new WebPImageReaderSpi().createReaderInstance();
        try(var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(source))) {
            reader.setInput(input);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (width < 1 || height < 1 || (long) width * height > 16_000_000)
                throw new IOException("Image dimensions exceed budget");
            var image = reader.read(0);
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image,"PNG",output) || output.size() > LIMIT)
                throw new IOException("PNG cache exceeds budget");
            return output.toByteArray();
        } catch (RuntimeException e) { throw new IOException("Invalid lossless image",e); }
        finally { reader.dispose(); }
    }
}

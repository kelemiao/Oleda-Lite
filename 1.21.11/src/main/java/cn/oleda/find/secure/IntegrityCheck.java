package cn.oleda.find.secure;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 防篡改自检(2026-09-19,与服务器会话挑战配套)。
 *
 * <h2>两层,目标都是"抬高改包的工程量",不是"不可破"(诚实条款见 SERVER-SESSION-GATE 文档)</h2>
 * <ol>
 *   <li><b>本地自检</b>:构建时对最终 jar 的每个 .class 生成 sha256 清单(assets/oleda/integrity.json),
 *       启动后逐类对账。改过字节码、反编译重编译、删检查点的"魔改版",这一层直接对不上——
 *       引擎侧表现为:客户端拒绝服务器会话,保留默认飞行参数(数据仍须通过会话验证，不弹窗、日志留痕)。</li>
 *   <li><b>服务器挑战</b>:服务端每次会话随机点名几个类要哈希(SecureSession 走 /session/attest),
 *       拿通用 jar 硬编码"正确 md5"的糊弄法失效——要过验就得真拦截哈希计算链(而且要跟着每次
 *       发版重做)。服务器策略 gate.attestation = off / warn / enforce 热切。</li>
 * </ol>
 *
 * <p>正式 jar 缺清单/空清单/解析异常/哈希异常一律 fail-closed。只有直接从
 * classes 目录运行的开发/测试环境才允许无清单放行。
 */
public final class IntegrityCheck {

    private static final String MANIFEST_RESOURCE = "/assets/oleda/integrity.json";
    /** null=未跑;true/false=自检结论。 */
    private static volatile Boolean selfPassed;
    private static volatile String selfDetail = "未自检";

    private IntegrityCheck() {
    }

    /** 启动期预热(异步,别卡渲染线程):跑一次自检并缓存结论。 */
    public static void warmUp() {
        if (selfPassed != null) {
            return;
        }
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                verifySelf();
            } catch (Throwable t) {
                selfPassed = false;
                selfDetail = "自检异常: " + t;
            }
        });
    }

    /** 自检结论。尚未跑完或异常时都不得放行。 */
    public static boolean selfCheckPassed() {
        return Boolean.TRUE.equals(selfPassed);
    }

    public static boolean selfCheckPending() {
        return selfPassed == null;
    }

    public static String selfCheckDetail() {
        return selfDetail;
    }

    /** 对服务端挑战的类名列表算 sha256(hex);读不到的类不放进结果(服务器按缺失判失败)。 */
    public static Map<String, String> hashClasses(List<String> internalNames) {
        Map<String, String> out = new LinkedHashMap<>();
        Path src = ownCodeSource();
        if (src == null) {
            return out;
        }
        try (ZipFile zip = Files.isRegularFile(src) ? new ZipFile(src.toFile()) : null) {
            for (String name : internalNames) {
                if (name == null || name.isEmpty() || name.contains("..")) {
                    continue;
                }
                byte[] bytes = zip != null ? readFromZip(zip, name) : readFromDir(src, name);
                if (bytes != null) {
                    out.put(name, sha256Hex(bytes));
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private static synchronized void verifySelf() {
        if (selfPassed != null) {
            return;
        }
        Path src = ownCodeSource();
        String manifestText = readManifestResource();
        if (src == null) {
            selfPassed = false;
            selfDetail = "无法定位自身代码源";
            return;
        }
        if (manifestText == null || manifestText.isBlank()) {
            if (Files.isDirectory(src)) {
                selfPassed = true;
                selfDetail = "classes 开发目录无清单(开发环境)";
            } else {
                selfPassed = false;
                selfDetail = "发布 jar 缺少 integrity.json";
                System.out.println("[Oleda][integrity] " + selfDetail + "，拒绝服务器会话");
            }
            return;
        }
        int checked = 0;
        int bad = 0;
        String firstBad = "";
        try {
            JsonObject root = JsonParser.parseString(manifestText).getAsJsonObject();
            JsonObject classes = root.has("classes") ? root.getAsJsonObject("classes") : new JsonObject();
            if (classes.isEmpty()) {
                selfPassed = false;
                selfDetail = "integrity 清单为空";
                System.out.println("[Oleda][integrity] " + selfDetail + "，拒绝服务器会话");
                return;
            }
            try (ZipFile zip = Files.isRegularFile(src) ? new ZipFile(src.toFile()) : null) {
                for (String name : classes.keySet()) {
                    String expected = classes.get(name).getAsString();
                    byte[] bytes = zip != null ? readFromZip(zip, name) : readFromDir(src, name);
                    if (bytes == null) {
                        bad++;
                        firstBad = firstBad.isEmpty() ? name + "(缺失)" : firstBad;
                        continue;
                    }
                    checked++;
                    if (!sha256Hex(bytes).equalsIgnoreCase(expected)) {
                        bad++;
                        firstBad = firstBad.isEmpty() ? name : firstBad;
                    }
                }
            }
        } catch (Throwable t) {
            selfPassed = false;
            selfDetail = "清单解析失败: " + t;
            return;
        }
        selfPassed = bad == 0;
        selfDetail = bad == 0
                ? "通过(" + checked + " 类对账一致)"
                : "不匹配 " + bad + " 类,首个: " + firstBad;
        if (bad != 0) {
            System.out.println("[Oleda][integrity] 自身完整性校验未通过: " + selfDetail
                    + " —— 本次不请求服务器会话(保留默认飞行参数，数据等待验证)");
        } else {
            System.out.println("[Oleda][integrity] 自身完整性校验通过(" + checked + " 类)");
        }
    }

    private static Path ownCodeSource() {
        try {
            return Paths.get(IntegrityCheck.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            return null;
        }
    }

    private static String readManifestResource() {
        try (InputStream in = IntegrityCheck.class.getResourceAsStream(MANIFEST_RESOURCE)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static byte[] readFromZip(ZipFile zip, String internalName) {
        ZipEntry entry = zip.getEntry(internalName + ".class");
        if (entry == null) {
            return null;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static byte[] readFromDir(Path dir, String internalName) {
        Path file = dir.resolve(internalName + ".class");
        try {
            return Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    static String sha256Hex(byte[] data) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(h.length * 2);
            for (byte b : h) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 unavailable", e);
        }
    }

    /** 测试用:对指定 jar/目录与清单文本做一次对账。 */
    static boolean verifyAgainst(Path codeSource, String manifestText) {
        if (codeSource == null || manifestText == null || manifestText.isBlank()) {
            return false;
        }
        try (ZipFile zip = Files.isRegularFile(codeSource) ? new ZipFile(codeSource.toFile()) : null) {
            JsonObject classes = JsonParser.parseString(manifestText)
                    .getAsJsonObject().getAsJsonObject("classes");
            if (classes == null || classes.isEmpty()) {
                return false;
            }
            for (String name : classes.keySet()) {
                byte[] bytes = zip != null ? readFromZip(zip, name) : readFromDir(codeSource, name);
                if (bytes == null || !sha256Hex(bytes).equalsIgnoreCase(classes.get(name).getAsString())) {
                    return false;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return true;
    }
}

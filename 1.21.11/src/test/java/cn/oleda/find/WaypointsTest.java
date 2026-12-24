package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 点位包解析与本地版本持久化(纯逻辑,不依赖图形环境)。 */
class WaypointsTest {

    @AfterEach
    void reset() {
        Waypoints.clearSession();
    }

    private static byte[] zip(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static final String POINTS_JSON = """
            {"v":1,"points":[
              {"id":"p1","type":"机器","name":"刷石机","builder":"可乐猫","remark":"主城东","efficiency":"1k/h",
               "x":1.5,"y":64,"z":-2.5,"world":"world","image":"png"},
              {"id":"p2","type":"建筑","name":"大教堂","builder":"","remark":"","x":3,"y":70,"z":4}
            ]}""";

    @Test
    void appliesLosslessImagesAndReusesEncryptedCacheAcrossSessions() throws Exception {
        byte[] webp;
        try (var in = getClass().getResourceAsStream("/image-cache/exact.webp")) { webp = in.readAllBytes(); }
        Path cache = Files.createTempDirectory("waypoint-lossless-cache");
        byte[] pack = zip(Map.of("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8), "images/p1.webp", webp));
        assertTrue(Waypoints.parseZip(pack, cache, TestPackages.KEY));
        byte[] first = Waypoints.image("p1");
        assertEquals((byte)137, first[0]); // normal PNG for Minecraft NativeImage
        long fingerprint = Waypoints.imageFingerprint("p1");
        Waypoints.clearSession();
        assertNull(Waypoints.image("p1"));
        assertTrue(Waypoints.parseZip(pack, cache, TestPackages.KEY));
        assertArrayEquals(first, Waypoints.image("p1"));
        assertEquals(fingerprint, Waypoints.imageFingerprint("p1"));
        try (var files = Files.list(cache)) { assertEquals(1, files.count()); }
    }

    @Test
    @DisplayName("解析点位表与图片：字段齐全、image 标记、按类型过滤、图片字节可取；数据令牌换代")
    void parsesPointsAndImages() throws Exception {
        Object before = Waypoints.storeToken();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("manifest.json", "{\"format\":\"oleda-waypoints\",\"v\":1}".getBytes(StandardCharsets.UTF_8));
        entries.put("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8));
        entries.put("images/p1.png", new byte[]{1, 2, 3});
        assertTrue(Waypoints.parseZip(zip(entries)));
        assertTrue(Waypoints.isLoaded());
        assertTrue(Waypoints.storeToken() != before, "装载后数据令牌必须换代(缓存失效依据)");
        Object loaded = Waypoints.storeToken();
        assertEquals(2, Waypoints.points().size());

        Waypoints.Point p1 = Waypoints.points().get(0);
        assertEquals("p1", p1.id());
        assertEquals("机器", p1.type());
        assertEquals("刷石机", p1.name());
        assertEquals("可乐猫", p1.builder());
        assertEquals("主城东", p1.remark());
        assertEquals("1k/h", p1.efficiency());
        assertEquals(1.5, p1.x());
        assertEquals(64.0, p1.y());
        assertEquals(-2.5, p1.z());
        assertEquals("world", p1.world());
        assertTrue(p1.hasImage());

        Waypoints.Point p2 = Waypoints.points().get(1);
        assertFalse(p2.hasImage());
        assertEquals("建筑", p2.type());

        assertEquals(1, Waypoints.pointsOfType("机器").size());
        assertEquals("p1", Waypoints.pointsOfType("机器").get(0).id());
        assertEquals(1, Waypoints.pointsOfType("建筑").size());
        assertEquals(0, Waypoints.pointsOfType("点位").size());
        assertArrayEquals(new byte[]{1, 2, 3}, Waypoints.image("p1"));
        assertNull(Waypoints.image("p2"));
        assertNull(Waypoints.image("不存在"));

        // 清空后再换代一次：空表 → 空表 也必须换令牌(否则列表/贴图缓存跨会话不复位)
        Waypoints.clearSession();
        assertFalse(Waypoints.isLoaded());
        assertTrue(Waypoints.storeToken() != loaded, "清空后数据令牌必须再换代");
    }

    @Test
    @DisplayName("缺 points.json / 根本不是 zip → 拒收，内存态不动")
    void rejectsMalformed() throws Exception {
        assertFalse(Waypoints.parseZip(new byte[]{1, 2, 3}));
        byte[] noPoints = zip(Map.of("images/p1.png", new byte[]{9}));
        assertFalse(Waypoints.parseZip(noPoints));
        assertFalse(Waypoints.isLoaded());
        assertEquals(0, Waypoints.points().size());
    }

    @Test
    @DisplayName("超限单图跳过（纯色兜底），不废整包")
    void oversizedImageSkipped() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8));
        entries.put("images/p1.png", new byte[(16 << 20) + 16]); // 超 16MB 上限（2026-10-09 从 2MB 放宽）
        assertTrue(Waypoints.parseZip(zip(entries)));
        assertEquals(2, Waypoints.points().size());
        assertNull(Waypoints.image("p1"));
    }

    @Test
    @DisplayName("图片文件名必须形如 <id>.<ext>：非法名不进图片表")
    void rejectsIllegalImageName() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8));
        entries.put("images/../evil.png", new byte[]{1});
        entries.put("images/含空格 的名字.png", new byte[]{1});
        assertTrue(Waypoints.parseZip(zip(entries)));
        assertNull(Waypoints.image("../evil"));
        assertEquals(0, Waypoints.imageCount());
    }

    @Test
    @DisplayName("逐图指纹：内容不变则指纹一致（可复用纹理），内容变化/被删则不同或缺失")
    void imageFingerprintsTrackContent() throws Exception {
        Map<String, byte[]> first = new LinkedHashMap<>();
        first.put("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8));
        first.put("images/p1.png", new byte[]{1, 2, 3});
        first.put("images/p2.png", new byte[]{4, 5, 6});
        assertTrue(Waypoints.parseZip(zip(first)));
        long p1 = Waypoints.imageFingerprint("p1");
        long p2 = Waypoints.imageFingerprint("p2");
        assertTrue(p1 != 0L && p2 != 0L);
        assertEquals(p1, Waypoints.fingerprintOf(new byte[]{1, 2, 3}));
        assertTrue(p1 != p2);

        // 只改 p2：p1 指纹不变（贴图可保留），p2 变化，p3 新增
        Map<String, byte[]> second = new LinkedHashMap<>();
        second.put("points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8));
        second.put("images/p1.png", new byte[]{1, 2, 3});
        second.put("images/p2.png", new byte[]{4, 5, 6, 7});
        second.put("images/p3.png", new byte[]{8});
        assertTrue(Waypoints.parseZip(zip(second)));
        assertEquals(p1, Waypoints.imageFingerprint("p1"), "未变的图指纹必须一致");
        assertTrue(p2 != Waypoints.imageFingerprint("p2"), "内容变化后指纹必须不同");
        assertTrue(Waypoints.imageFingerprint("p3") != 0L);
        // 删掉的图指纹归零
        assertTrue(Waypoints.parseZip(zip(Map.of(
                "points.json", POINTS_JSON.getBytes(StandardCharsets.UTF_8)))));
        assertEquals(0L, Waypoints.imageFingerprint("p1"));
        assertEquals(0L, Waypoints.imageFingerprint("p3"));
    }

    @Test void preparingAndClosingResourcesRetainsPublishedMetadataAndDiskBytes(@TempDir Path dir) throws Exception {
        byte[] old = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        assertTrue(Waypoints.importResources(dir, old, TestPackages.KEY, 7,
                ResourceImportTest.hash(old), () -> true));
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        byte[] oldMeta = Files.readAllBytes(dir.resolve("waypoints.meta.json"));
        Object token = Waypoints.storeToken();
        byte[] oldImage = Waypoints.image("p");
        byte[] next = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        var checked = new java.util.ArrayList<Integer>();

        try (var prepared = Waypoints.prepareResources(dir, next, TestPackages.KEY, 14,
                ResourceImportTest.hash(next), () -> true, checked::add)) {
            assertEquals(java.util.List.of(1), checked);
            assertEquals(153, Waypoints.destination("p").x());
            assertSame(token, Waypoints.storeToken());
            assertSame(oldImage, Waypoints.image("p"));
            assertEquals(7, Waypoints.resourceVersion());
            assertArrayEquals(old, Files.readAllBytes(Waypoints.packageFile(dir)));
            assertArrayEquals(oldMeta, Files.readAllBytes(dir.resolve("waypoints.meta.json")));
        }
        try (var files = Files.list(dir)) { assertEquals(2, files.count()); }
        assertSame(token, Waypoints.storeToken());
    }

    @Test void resourceCommitDoesNotRepeatImageValidationAndCloseRetainsTheCommit(@TempDir Path dir) throws Exception {
        byte[] blob = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        var checked = new java.util.ArrayList<Integer>();
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        try (var prepared = Waypoints.prepareResources(dir, blob, TestPackages.KEY, 14,
                ResourceImportTest.hash(blob), () -> true, checked::add)) {
            assertEquals(java.util.List.of(1), checked);
            assertTrue(Waypoints.commitResources(prepared, () -> true));
            assertEquals(java.util.List.of(1), checked);
            assertEquals(153, Waypoints.destination("p").x());
            assertEquals(14, Waypoints.resourceVersion());
        }
        assertArrayEquals(blob, Files.readAllBytes(Waypoints.packageFile(dir)));
        assertEquals(14, Waypoints.readLocalVersion(dir));
        assertEquals(153, Waypoints.destination("p").x());
        try (var files = Files.list(dir)) { assertEquals(2, files.count()); }
    }

    @Test void resourceRollbackRestoresExactFilesAndRetainsTheMetadataOverlay(@TempDir Path dir) throws Exception {
        byte[] old = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        assertTrue(Waypoints.importResources(dir, old, TestPackages.KEY, 7,
                ResourceImportTest.hash(old), () -> true));
        byte[] metadataBytes = "{ \"version\" : 7, \"extra\" : \"keep\" }\n".getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("waypoints.meta.json"), metadataBytes);
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        byte[] oldImage = Waypoints.image("p");
        long fingerprint = Waypoints.imageFingerprint("p");
        Object token = Waypoints.storeToken();
        byte[] next = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        try (var prepared = Waypoints.prepareResources(dir, next, TestPackages.KEY, 14,
                ResourceImportTest.hash(next), () -> true, ignored -> {})) {
            assertTrue(prepared.commit(() -> true));
            Object committedToken = Waypoints.storeToken();
            prepared.rollback();
            assertEquals(153, Waypoints.destination("p").x());
            assertSame(oldImage, Waypoints.image("p"));
            assertEquals(fingerprint, Waypoints.imageFingerprint("p"));
            assertEquals(7, Waypoints.resourceVersion());
            assertNotSame(token, Waypoints.storeToken());
            assertNotSame(committedToken, Waypoints.storeToken());
            assertArrayEquals(old, Files.readAllBytes(Waypoints.packageFile(dir)));
            assertArrayEquals(metadataBytes, Files.readAllBytes(dir.resolve("waypoints.meta.json")));
        }
        // The restored signed overlay must also survive the next successful picture import.
        assertTrue(Waypoints.importResources(dir, next, TestPackages.KEY, 14,
                ResourceImportTest.hash(next), () -> true));
        assertEquals(153, Waypoints.destination("p").x());
    }

    @Test void cancelledAndClearedSessionCannotCommitPreparedResources(@TempDir Path dir) throws Exception {
        byte[] blob = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        try (var prepared = Waypoints.prepareResources(dir, blob, TestPackages.KEY, 14,
                ResourceImportTest.hash(blob), () -> true, ignored -> {})) {
            Object token = Waypoints.storeToken();
            assertFalse(prepared.commit(() -> false));
            assertSame(token, Waypoints.storeToken());
            assertFalse(Files.exists(Waypoints.packageFile(dir)));
        }
        try (var prepared = Waypoints.prepareResources(dir, blob, TestPackages.KEY, 14,
                ResourceImportTest.hash(blob), () -> true, ignored -> {})) {
            Waypoints.clearSession();
            assertFalse(prepared.commit(() -> true));
            assertFalse(Waypoints.isLoaded());
            assertFalse(Files.exists(Waypoints.packageFile(dir)));
        }
    }

    @Test void metadataArrivingAfterPrepareCannotBeOverwrittenByThePreparedResource(@TempDir Path dir) throws Exception {
        byte[] blob = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        try (var prepared = Waypoints.prepareResources(dir, blob, TestPackages.KEY, 14,
                ResourceImportTest.hash(blob), () -> true, ignored -> {})) {
            assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(222)));
            assertFalse(prepared.commit(() -> true));
            assertEquals(222, Waypoints.destination("p").x());
            assertFalse(Files.exists(Waypoints.packageFile(dir)));
        }
    }

    @Test void malformedImageAndCancellationThrowDuringPrepareWithoutPublishing(@TempDir Path dir) throws Exception {
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        Object token = Waypoints.storeToken();
        byte[] bad = ResourceImportTest.encrypt(zip(Map.of(
                "points.json", ResourceImportTest.document(2).toString().getBytes(StandardCharsets.UTF_8),
                "images/p.png", new byte[]{1, 2, 3})));
        assertThrows(java.io.IOException.class, () -> Waypoints.prepareResources(dir, bad,
                TestPackages.KEY, 14, ResourceImportTest.hash(bad), () -> true, ignored -> {}));
        byte[] valid = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        var checked = new java.util.ArrayList<Integer>();
        assertThrows(java.io.IOException.class, () -> Waypoints.prepareResources(dir, valid,
                TestPackages.KEY, 14, ResourceImportTest.hash(valid), checked::isEmpty, checked::add));
        assertEquals(java.util.List.of(1), checked);
        assertSame(token, Waypoints.storeToken());
        assertEquals(153, Waypoints.destination("p").x());
        assertFalse(Files.exists(Waypoints.packageFile(dir)));
        if (Files.exists(dir)) try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }

    @Test void failureReplacingVersionRestoresTheOldPackageWithoutPublishing(@TempDir Path dir) throws Exception {
        byte[] old = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        assertTrue(Waypoints.importResources(dir, old, TestPackages.KEY, 7,
                ResourceImportTest.hash(old), () -> true));
        assertTrue(Waypoints.applyMetadata(ResourceImportTest.document(153)));
        Path metadata = dir.resolve("waypoints.meta.json");
        Files.delete(metadata);
        Files.createDirectory(metadata);
        Files.writeString(metadata.resolve("locked-entry"), "keep");
        byte[] next = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        Object token = Waypoints.storeToken();
        try (var prepared = Waypoints.prepareResources(dir, next, TestPackages.KEY, 14,
                ResourceImportTest.hash(next), () -> true, ignored -> {})) {
            assertThrows(java.io.IOException.class, () -> prepared.commit(() -> true));
            prepared.rollback();
            assertArrayEquals(old, Files.readAllBytes(Waypoints.packageFile(dir)));
            assertEquals("keep", Files.readString(metadata.resolve("locked-entry")));
            assertSame(token, Waypoints.storeToken());
            assertEquals(153, Waypoints.destination("p").x());
            assertEquals(7, Waypoints.resourceVersion());
        }
    }

    @Test
    @DisplayName("本地版本号读写：缺失=0，写入后读回，再写 0 清空")
    void versionRoundTrip(@TempDir Path dir) throws Exception {
        assertEquals(0, Waypoints.readLocalVersion(dir));
        Waypoints.writeLocalVersion(dir, 7);
        assertEquals(7, Waypoints.readLocalVersion(dir));
        assertTrue(Files.isRegularFile(dir.resolve("waypoints.meta.json")));
        Waypoints.writeLocalVersion(dir, 0);
        assertEquals(0, Waypoints.readLocalVersion(dir));
        // 损坏的 meta 按 0 处理
        Files.writeString(dir.resolve("waypoints.meta.json"), "{not json");
        assertEquals(0, Waypoints.readLocalVersion(dir));
    }
}

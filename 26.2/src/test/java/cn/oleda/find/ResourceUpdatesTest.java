package cn.oleda.find;

import com.google.gson.*;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ResourceUpdatesTest {
    @TempDir Path temp;
    private String oldCache;
    @BeforeEach void setup() {
        oldCache=System.getProperty("oleda.resources.cache");
        System.setProperty("oleda.resources.cache",temp.resolve("shared").toString());
        Waypoints.clearSession();
        CloudUiAssets.useDirectoryForTests(Path.of("cloud-assets"));
    }
    @AfterEach void cleanup() {
        Waypoints.clearSession();
        CloudUiAssets.resetForTests();
        if(oldCache==null)System.clearProperty("oleda.resources.cache");else System.setProperty("oleda.resources.cache",oldCache);
    }
    private JsonObject metadata(byte[] blob,String resourceHash,boolean distribution)throws Exception {
        JsonObject document=ResourceImportTest.document(153);
        document.addProperty("version",14);document.addProperty("packageSha256",ResourceImportTest.hash(blob));
        document.addProperty("resourceHash",resourceHash);
        if(distribution) {
            JsonObject source=new JsonObject();source.addProperty("name","Public release");source.addProperty("url","https://example.com/fixed-v14.oledapack");
            JsonArray sources=new JsonArray();sources.add(source);
            JsonObject manifest=new JsonObject();manifest.addProperty("version",14);manifest.addProperty("sha256",ResourceImportTest.hash(blob));
            manifest.addProperty("bytes",blob.length);manifest.add("sources",sources);document.add("distribution",manifest);
        }
        return document;
    }
    @Test void signedOptionalDistributionImportsVerifiedSharedCacheWithoutBlockingMetadata()throws Exception {
        String resources="b".repeat(64);
        var bytes=new java.io.ByteArrayOutputStream();
        try(var zip=new java.util.zip.ZipOutputStream(bytes)) {
            JsonObject embedded=ResourceImportTest.document(2);embedded.addProperty("resourceHash",resources);
            zip.putNextEntry(new java.util.zip.ZipEntry("points.json"));zip.write(embedded.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("images/p.png"));zip.write(ResourceImportTest.image());zip.closeEntry();
        }
        byte[] blob=ResourceImportTest.encrypt(bytes.toByteArray());
        JsonObject doc=metadata(blob,resources,true);assertTrue(Waypoints.applyMetadata(doc));
        Path shared=temp.resolve("shared");Files.createDirectories(shared);Files.write(shared.resolve(ResourceImportTest.hash(blob)+".oledapack"),blob);
        ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true);
        // Complete the actual worker before touching downstream Minecraft utilities: a worker
        // that initializes client/logging classes can poison their later main-thread use.
        var automatic=ResourceUpdates.class.getDeclaredField("automatic");automatic.setAccessible(true);
        ((java.util.concurrent.Future<?>)automatic.get(null)).get(5,java.util.concurrent.TimeUnit.SECONDS);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(Waypoints.image("p")==null&&System.nanoTime()<deadline)Thread.sleep(20);
        assertArrayEquals(ResourceImportTest.image(),Waypoints.image("p"));assertEquals(153,Waypoints.destination("p").x());
        assertArrayEquals(blob,Files.readAllBytes(Waypoints.packageFile(temp.resolve("config"))));
        assertFalse(ResourceUpdates.available());
        var notifications=new java.util.ArrayList<String>();
        assertFalse(ResourceUpdates.deliverNotification(false,notifications::add));
        assertTrue(notifications.isEmpty());
        assertTrue(ResourceUpdates.deliverNotification(true,notifications::add));
        assertEquals(1,notifications.size());
        assertFalse(ResourceUpdates.deliverNotification(true,notifications::add));
        assertEquals(2,new net.minecraft.core.BlockPos(1,2,3).getY());
        Waypoints.clearSession();
        ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true);
        ((java.util.concurrent.Future<?>)automatic.get(null)).get(5,java.util.concurrent.TimeUnit.SECONDS);
        Waypoints.clearSession();
        assertFalse(ResourceUpdates.deliverNotification(true,notifications::add));
        assertEquals(1,notifications.size());
    }
    @Test void downloadVerificationDoesNotReportReadyWhenEncryptedImportFails()throws Exception {
        byte[] invalid=new byte[64];JsonObject doc=metadata(invalid,"b".repeat(64),true);
        assertTrue(Waypoints.applyMetadata(doc));
        Path shared=temp.resolve("shared");Files.createDirectories(shared);Files.write(shared.resolve(ResourceImportTest.hash(invalid)+".oledapack"),invalid);
        ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(!ResourceUpdates.label().contains("失败")&&System.nanoTime()<deadline)Thread.sleep(20);
        assertEquals(cn.oleda.find.resources.ResourceDownloadCache.Stage.FAILED,ResourceUpdates.progress().stage());
        assertTrue(ResourceUpdates.available());assertNull(Waypoints.image("p"));assertEquals(153,Waypoints.destination("p").x());
        assertFalse(Files.exists(Waypoints.packageFile(temp.resolve("config"))));
    }
    @Test void startupChecksCombinedCacheOnceAndAuthorizationResumesWithoutDownloadBackoff() throws Exception {
        var rawIndex = new java.io.ByteArrayOutputStream();
        try (var gzip = new java.util.zip.GZIPOutputStream(rawIndex)) {
            gzip.write("""
                    {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},
                     "structures":[{"id":"minecraft:village_plains","set":"minecraft:villages","x":1,"z":2}],
                     "biomes":{}}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] structure = ResourceImportTest.encrypt(rawIndex.toByteArray());
        byte[] pictures = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(bytes)) {
            out.writeBytes("OLR1");
            out.writeInt(pictures.length);
            out.writeInt(structure.length);
            out.write(pictures);
            out.write(structure);
        }
        byte[] blob = bytes.toByteArray();
        String sha = ResourceImportTest.hash(blob);
        Path shared = Files.createDirectories(temp.resolve("shared"));
        Path cache = Files.write(shared.resolve(sha + ".oledapack"), blob);
        // Use a matching local image snapshot so the test isolates the structure path.
        JsonObject pictureMetadata = ResourceImportTest.document(153);
        String resources = "c".repeat(64);
        pictureMetadata.addProperty("resourceHash", resources);
        var imageZip = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(imageZip)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("points.json"));
            zip.write(pictureMetadata.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] local = ResourceImportTest.encrypt(imageZip.toByteArray());
        Path config = temp.resolve("config");
        var doc = metadata(pictures, resources, true);
        var combined = doc.remove("distribution").getAsJsonObject();
        combined.addProperty("format", 1);
        combined.addProperty("sha256", sha);
        combined.addProperty("bytes", blob.length);
        combined.addProperty("structureVersion", 2);
        combined.addProperty("structureSha256", ResourceImportTest.hash(structure));
        combined.addProperty("waypointVersion", 14);
        combined.addProperty("waypointResourceHash", resources);
        combined.addProperty("waypointSha256", ResourceImportTest.hash(pictures));
        doc.add("combinedDistribution", combined);

        var startup = ResourceUpdates.class.getDeclaredField("startupCheck");
        startup.setAccessible(true);
        var verified = ResourceUpdates.class.getDeclaredField("verifiedPack");
        verified.setAccessible(true);
        var remembered = ResourceUpdates.class.getDeclaredField("preparedIndex");
        remembered.setAccessible(true);
        var session = cn.oleda.find.secure.SecureSession.class;
        var authorize = session.getDeclaredMethod("applyForTest", byte[].class, int.class, long.class,
                cn.oleda.find.localflight.FlightParams.class);
        authorize.setAccessible(true);
        // 2026-12-19 起进游戏时的资源校验默认关。这条用例测的正是「启动时校验过、后面的安装直接用那份字节」,
        // 所以显式打开开关(以前靠「配置没读到 = 开」才成立)。
        var configField = cn.oleda.find.OledaFind.class.getDeclaredField("config");
        configField.setAccessible(true);
        Object previousConfig = configField.get(null);
        FindConfig checkedConfig = new FindConfig(temp.resolve("settings"));
        checkedConfig.launchIntegrityCheck = true;
        configField.set(null, checkedConfig);
        try {
            ResourceUpdates.warmUp();
            var check = (java.util.concurrent.Future<?>) startup.get(null);
            check.get(5, java.util.concurrent.TimeUnit.SECONDS);
            Files.delete(cache); // Later work must use the exact bytes verified at startup.
            assertTrue(Waypoints.applyRemoteUpdate(config, local, TestPackages.KEY, 14));
            assertTrue(Waypoints.applyMetadata(doc));
            ResourceUpdates.configure(config, doc, TestPackages.KEY, () -> true);
            long timeout = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
            while (!ResourceUpdates.label().equals("等待结构索引授权") && System.nanoTime() < timeout) Thread.sleep(10);
            assertEquals("等待结构索引授权", ResourceUpdates.label());
            assertNull(ResourceUpdates.index(2));
            authorize.invoke(null, TestPackages.KEY.clone(), 2, System.currentTimeMillis() + 60_000L, null);
            ResourceUpdates.onIndexAuthorization();
            var first = waitForIndex();
            assertEquals(1, first.data().totalStructures());
            cn.oleda.find.secure.SecureSession.clear("test disconnect");
            assertNull(ResourceUpdates.index(2));
            ResourceUpdates.warmUp();
            assertSame(check, startup.get(null));
            assertTrue(Waypoints.applyCached(config, TestPackages.KEY, 14));
            assertTrue(Waypoints.applyMetadata(doc));
            authorize.invoke(null, TestPackages.KEY.clone(), 2, System.currentTimeMillis() + 60_000L, null);
            ResourceUpdates.configure(config, doc, TestPackages.KEY, () -> true);
            assertSame(first.data(), waitForIndex().data());
        } finally {
            configField.set(null, previousConfig);
            cn.oleda.find.secure.SecureSession.clear("test cleanup");
            startup.set(null, null);
            verified.set(null, null);
            remembered.set(null, null);
        }
    }

    private static ResourceUpdates.Index waitForIndex() throws InterruptedException {
        long timeout = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
        ResourceUpdates.Index result;
        while ((result = ResourceUpdates.index(2)) == null && System.nanoTime() < timeout) Thread.sleep(10);
        assertNotNull(result, ResourceUpdates.label());
        return result;
    }

    @Test void metadataOnlyOfferPreservesManualImportAndStartsNoOptionalDownload()throws Exception {
        byte[] blob=ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        ResourceUpdates.configure(temp.resolve("config"),metadata(blob,"b".repeat(64),false),TestPackages.KEY, () -> true);
        assertTrue(ResourceUpdates.available());assertNull(ResourceUpdates.progress());
        assertFalse(Files.exists(temp.resolve("shared")));assertFalse(Files.exists(Waypoints.packageFile(temp.resolve("config"))));
    }
    @Test void invalidOptionalDistributionKeepsAuthenticatedMetadataAndManualOffer()throws Exception {
        byte[] blob=ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        JsonObject doc=metadata(blob,"b".repeat(64),true);doc.getAsJsonObject("distribution").addProperty("version",13);
        assertTrue(Waypoints.applyMetadata(doc));
        assertDoesNotThrow(()->ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true));
        assertTrue(ResourceUpdates.available());assertEquals(153,Waypoints.destination("p").x());
        assertFalse(Files.exists(temp.resolve("shared")));
    }

    @Test void failedResourceImportRemainsAManualUpdateTargetUntilItIsRepaired() throws Exception {
        byte[] invalid=new byte[64];
        JsonObject doc=metadata(invalid,"b".repeat(64),true);
        assertTrue(Waypoints.applyMetadata(doc));
        Path shared=Files.createDirectories(temp.resolve("shared"));
        Files.write(shared.resolve(ResourceImportTest.hash(invalid)+".oledapack"),invalid);
        ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(ResourceUpdates.progress()==null&&System.nanoTime()<deadline)Thread.sleep(20);
        while(ResourceUpdates.progress().stage()!=cn.oleda.find.resources.ResourceDownloadCache.Stage.FAILED
                &&System.nanoTime()<deadline)Thread.sleep(20);
        assertEquals(cn.oleda.find.resources.ResourceDownloadCache.Stage.FAILED,ResourceUpdates.progress().stage());
        assertTrue(ResourceUpdates.manualImportNeeded());
        assertTrue(ResourceUpdates.available());
    }

    @Test void missingRequiredResourcesWithoutAnAutomaticOfferStillOpenManualImport() throws Exception {
        JsonObject doc=metadata(new byte[64],"b".repeat(64),false);
        assertTrue(Waypoints.applyMetadata(doc));
        ResourceUpdates.configure(temp.resolve("config"),doc,TestPackages.KEY, () -> true);
        assertTrue(ResourceUpdates.available());
        assertTrue(ResourceUpdates.manualImportNeeded());
        assertEquals("有新资源可更新",ResourceUpdates.label());
    }

    @Test void authorizedOlr2PackInstallsUiArt() throws Exception {
        var rawIndex = new java.io.ByteArrayOutputStream();
        try (var gzip = new java.util.zip.GZIPOutputStream(rawIndex)) {
            gzip.write("""
                    {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},
                     "structures":[{"id":"minecraft:village_plains","set":"minecraft:villages","x":1,"z":2}],
                     "biomes":{}}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] structure = ResourceImportTest.encrypt(rawIndex.toByteArray());
        byte[] pictures = ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        byte[] ui = ResourceImportTest.encrypt(cloudUiArchive());
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(bytes)) {
            out.writeBytes("OLR2");
            out.writeInt(pictures.length);
            out.writeInt(structure.length);
            out.writeInt(ui.length);
            out.write(pictures);
            out.write(structure);
            out.write(ui);
        }
        byte[] blob = bytes.toByteArray();
        Path config = temp.resolve("config");
        String resources = "c".repeat(64);
        var doc = metadata(pictures, resources, false);
        var combined = new JsonObject();
        combined.addProperty("format", 2);
        combined.addProperty("version", 15);
        combined.addProperty("bytes", blob.length);
        combined.addProperty("sha256", ResourceImportTest.hash(blob));
        combined.addProperty("waypointVersion", 14);
        combined.addProperty("waypointSha256", ResourceImportTest.hash(pictures));
        combined.addProperty("waypointResourceHash", resources);
        combined.addProperty("structureVersion", 2);
        combined.addProperty("structureSha256", ResourceImportTest.hash(structure));
        combined.addProperty("uiAssetsSha256", ResourceImportTest.hash(ui));
        JsonObject source = new JsonObject();
        source.addProperty("name", "test");
        source.addProperty("url", "https://example.com/v15.oledapack");
        JsonArray sources = new JsonArray();
        sources.add(source);
        combined.add("sources", sources);
        doc.add("combinedDistribution", combined);

        Path shared = Files.createDirectories(temp.resolve("shared"));
        Files.write(shared.resolve(ResourceImportTest.hash(blob) + ".oledapack"), blob);
        CloudUiAssets.useRootForTests(temp.resolve("ui-cache"));
        var session = cn.oleda.find.secure.SecureSession.class;
        var authorize = session.getDeclaredMethod("applyForTest", byte[].class, int.class, long.class,
                cn.oleda.find.localflight.FlightParams.class);
        authorize.setAccessible(true);
        try {
            assertTrue(Waypoints.applyMetadata(doc));
            ResourceUpdates.configure(config, doc, TestPackages.KEY, () -> true);
            authorize.invoke(null, TestPackages.KEY.clone(), 2,
                    System.currentTimeMillis() + 60_000L, null);
            ResourceUpdates.onIndexAuthorization();
            waitForIndex();
            assertTrue(CloudUiAssets.installed(ResourceImportTest.hash(ui)));
            assertArrayEquals("font".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    CloudUiAssets.open("font/phigros_title_cjk.ttf").readAllBytes());
        } finally {
            cn.oleda.find.secure.SecureSession.clear("test cleanup");
            CloudUiAssets.resetForTests();
        }
    }

    @Test void invalidStructureOrPicturesCannotPublishAStagedUiRevision() throws Exception {
        CloudUiAssets.useRootForTests(temp.resolve("ui-cache"));
        byte[] previousUi=ResourceImportTest.encrypt(cloudUiArchive());
        String previousSha=ResourceImportTest.hash(previousUi);
        assertTrue(CloudUiAssets.install(previousUi,TestPackages.KEY,previousSha,()->true,p->{}));
        long previousGeneration=CloudUiAssets.generation();
        Path previousPath=CloudUiAssets.path("font/phigros_title_cjk.ttf");
        try {
            for(boolean invalidStructure:java.util.List.of(true,false)) {
                byte[] nextUi=ResourceImportTest.encrypt(cloudUiArchive());
                byte[] structure=ResourceImportTest.encrypt(invalidStructure?new byte[]{1,2,3}:validStructure());
                byte[] pictures=ResourceImportTest.encrypt(ResourceImportTest.archive(
                        invalidStructure?"images/p.png":"../invalid.png"));
                var doc=combinedMetadata(pictures,structure,nextUi);
                Path config=temp.resolve(invalidStructure?"bad-structure":"bad-pictures");
                authorizeIndex();
                ResourceUpdates.configure(config,doc,TestPackages.KEY,()->true);
                awaitAutomatic();
                assertEquals(cn.oleda.find.resources.ResourceDownloadCache.Stage.FAILED,ResourceUpdates.progress().stage());
                assertTrue(CloudUiAssets.installed(previousSha));
                assertEquals(previousGeneration,CloudUiAssets.generation());
                assertEquals(previousPath,CloudUiAssets.path("font/phigros_title_cjk.ttf"));
                assertNull(ResourceUpdates.index(2));
                assertFalse(Files.exists(Waypoints.packageFile(config)));
                cn.oleda.find.secure.SecureSession.clear("next invalid component");
            }
        } finally {
            cn.oleda.find.secure.SecureSession.clear("staged resource cleanup");CloudUiAssets.resetForTests();
        }
    }

    @Test void authorizationLostAfterUiPreparationCannotPublishAnyComponent() throws Exception {
        CloudUiAssets.useRootForTests(temp.resolve("ui-cache"));
        byte[] previousUi=ResourceImportTest.encrypt(cloudUiArchive());
        String previousSha=ResourceImportTest.hash(previousUi);
        assertTrue(CloudUiAssets.install(previousUi,TestPackages.KEY,previousSha,()->true,p->{}));
        long previousGeneration=CloudUiAssets.generation();
        byte[] nextUi=ResourceImportTest.encrypt(cloudUiArchive());
        byte[] structure=ResourceImportTest.encrypt(validStructure());
        byte[] pictures=ResourceImportTest.encrypt(ResourceImportTest.archive("images/p.png"));
        var doc=combinedMetadata(pictures,structure,nextUi);
        Path config=temp.resolve("stale");
        try {
            authorizeIndex();
            var authorized=new java.util.concurrent.atomic.AtomicBoolean(true);
            ResourceUpdates.configure(config,doc,TestPackages.KEY,()->{
                var p=ResourceUpdates.progress();
                if(p!=null&&p.task().equals("校验点位图片")&&p.completed()>0)authorized.set(false);
                return authorized.get();
            });
            awaitAutomatic();
            assertFalse(authorized.get(),"the old offer was revoked after component verification");
            assertTrue(CloudUiAssets.installed(previousSha));
            assertEquals(previousGeneration,CloudUiAssets.generation());
            assertNull(ResourceUpdates.index(2));
            assertFalse(Files.exists(Waypoints.packageFile(config)));
        } finally {
            cn.oleda.find.secure.SecureSession.clear("stale resource cleanup");CloudUiAssets.resetForTests();
        }
    }

    private static byte[] validStructure() throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();
        try(var gzip=new java.util.zip.GZIPOutputStream(bytes)) {
            gzip.write("""
                    {"format":"xaero-find-worldgen","schemaVersion":2,"coverage":{"failed":[]},
                     "structures":[{"id":"minecraft:village_plains","set":"minecraft:villages","x":1,"z":2}],
                     "biomes":{}}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }


    private JsonObject combinedMetadata(byte[] pictures,byte[] structure,byte[] ui) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();
        try(var out=new java.io.DataOutputStream(bytes)) {
            out.writeBytes("OLR2");out.writeInt(pictures.length);out.writeInt(structure.length);out.writeInt(ui.length);
            out.write(pictures);out.write(structure);out.write(ui);
        }
        byte[] blob=bytes.toByteArray();
        var doc=metadata(pictures,"c".repeat(64),true);
        var combined=doc.remove("distribution").getAsJsonObject();
        combined.addProperty("format",2);combined.addProperty("version",15);
        combined.addProperty("bytes",blob.length);combined.addProperty("sha256",ResourceImportTest.hash(blob));
        combined.addProperty("waypointVersion",14);combined.addProperty("waypointSha256",ResourceImportTest.hash(pictures));
        combined.addProperty("waypointResourceHash","c".repeat(64));combined.addProperty("structureVersion",2);
        combined.addProperty("structureSha256",ResourceImportTest.hash(structure));
        combined.addProperty("uiAssetsSha256",ResourceImportTest.hash(ui));doc.add("combinedDistribution",combined);
        Path shared=Files.createDirectories(temp.resolve("shared"));
        Files.write(shared.resolve(ResourceImportTest.hash(blob)+".oledapack"),blob);
        return doc;
    }

    private static void authorizeIndex() throws Exception {
        var authorize=cn.oleda.find.secure.SecureSession.class.getDeclaredMethod("applyForTest",
                byte[].class,int.class,long.class,cn.oleda.find.localflight.FlightParams.class);
        authorize.setAccessible(true);
        authorize.invoke(null,TestPackages.KEY.clone(),2,System.currentTimeMillis()+60_000L,null);
    }

    private static void awaitAutomatic() throws Exception {
        var automatic=ResourceUpdates.class.getDeclaredField("automatic");automatic.setAccessible(true);
        var work=(java.util.concurrent.Future<?>)automatic.get(null);assertNotNull(work);
        work.get(5,java.util.concurrent.TimeUnit.SECONDS);
    }

    private static byte[] cloudUiArchive() throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(output)) {
            for (String name : new String[]{
                    "assets/oleda/font/phigros_title_cjk.ttf",
                    "assets/oleda/font/phigros_title.ttf",
                    "assets/oleda/font/modernui/inter-frozen-medium.otf",
                    "assets/oleda/font/modernui/muii18ncompat.ttf",
                    "assets/oleda/font/modernui/source-han-sans-cn-medium.otf",
                    "assets/oleda/font/white_space/selawik_light.ttf",
                    "assets/oleda/font/white_space/selawik_semilight.ttf",
                    "assets/oleda/wallpapers/default_1123.png",
                    "assets/oleda/textures/gui/structure_side.png"}) {
                zip.putNextEntry(new java.util.zip.ZipEntry(name));
                zip.write(name.endsWith("phigros_title_cjk.ttf")
                        ? "font".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        : new byte[]{1, 2, 3});
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}

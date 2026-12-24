package cn.oleda.find;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class InitializationDataSourceRegressionTest {
    @org.junit.jupiter.api.io.TempDir Path game;

    private static java.lang.reflect.Field field(Class<?> type,String name) throws Exception {
        var result=type.getDeclaredField(name);result.setAccessible(true);return result;
    }

    private static void loadSource() throws Exception {
        var load=OledaFind.class.getDeclaredMethod("loadDataAsync");load.setAccessible(true);load.invoke(null);
    }

    private static void tickSource() throws Exception {
        var tick=OledaFind.class.getDeclaredMethod("tickDataLoading",net.minecraft.client.Minecraft.class);
        tick.setAccessible(true);tick.invoke(null,new Object[]{null});
    }

    private AutoCloseable sourceSession(boolean online) throws Exception {
        var config=field(OledaFind.class,"config");Object previous=config.get(null);
        var startup=field(ResourceUpdates.class,"startupCheck");Object priorStartup=startup.get(null);
        var reset=OledaFind.class.getDeclaredMethod("resetStructureLoad");reset.setAccessible(true);
        Waypoints.clearSession();reset.invoke(null);
        config.set(null,new FindConfig(game));OledaFind.config().loadOfflinePackage=true;
        var authorize=cn.oleda.find.secure.SecureSession.class.getDeclaredMethod("applyForTest",
                byte[].class,int.class,long.class,cn.oleda.find.localflight.FlightParams.class);
        authorize.setAccessible(true);
        authorize.invoke(null,TestPackages.KEY.clone(),2,System.currentTimeMillis()+60_000L,null);
        // Hold scheduling without starting a network request; tick sees a real signed offer queued for work.
        startup.set(null,new java.util.concurrent.CompletableFuture<Void>());
        if(online) {
            var doc=com.google.gson.JsonParser.parseString("""
                    {"version":14,"packageSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "resourceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                    "combinedDistribution":{"format":2,"version":15,"bytes":98304,
                    "sha256":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                    "waypointVersion":14,"waypointSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "waypointResourceHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                    "structureVersion":2,"structureSha256":"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                    "uiAssetsSha256":"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
                    "sources":[{"name":"signed release","url":"https://example.com/resource.oledapack"}]}}
                    """).getAsJsonObject();
            ResourceUpdates.configure(game.resolve("config"),doc,TestPackages.KEY,()->true);
        }
        return ()->{
            cn.oleda.find.secure.SecureSession.clear("source regression cleanup");
            reset.invoke(null);config.set(null,previous);startup.set(null,priorStartup);
        };
    }

    @Test void healthyResourceWorkDoesNotBecomeAMissingSourceFailure() throws Exception {
        try(var ignored=sourceSession(true)) {
            var progress=field(ResourceUpdates.class,"progress");
            for(var stage:java.util.List.of(cn.oleda.find.resources.ResourceDownloadCache.Stage.CACHE_CHECK,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.WAITING,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.PROBING,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.DOWNLOADING,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.MERGING,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.VERIFYING,
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.APPLYING)) {
                progress.set(null,new cn.oleda.find.resources.ResourceDownloadCache.Progress(stage,"test",1,2,0));
                field(OledaFind.class,"sourceWaitStartedAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
                loadSource();
                org.junit.jupiter.api.Assertions.assertNull(OledaFind.initializationDataFailure(),stage.toString());
                org.junit.jupiter.api.Assertions.assertEquals(0,field(OledaFind.class,"sourceWaitStartedAt").getLong(null));
                org.junit.jupiter.api.Assertions.assertEquals(2,field(OledaFind.class,"attemptedStructureKeyVersion").getInt(null));
            }
        }
    }

    @Test void missingSourceFailureRetainsItsAttemptAndBackoffAcrossTicks() throws Exception {
        try(var ignored=sourceSession(false)) {
            field(OledaFind.class,"sourceWaitStartedAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
            loadSource();
            String failure=OledaFind.initializationDataFailure();
            org.junit.jupiter.api.Assertions.assertNotNull(failure);
            long failureAt=field(OledaFind.class,"loadFailureAt").getLong(null);
            tickSource();tickSource();
            org.junit.jupiter.api.Assertions.assertEquals(failure,OledaFind.initializationDataFailure());
            org.junit.jupiter.api.Assertions.assertEquals(failureAt,field(OledaFind.class,"loadFailureAt").getLong(null));
            org.junit.jupiter.api.Assertions.assertEquals(2,field(OledaFind.class,"attemptedStructureKeyVersion").getInt(null));
        }
    }

    @Test void automaticRetryKeepsTheSameFailureChatDeduplicated() throws Exception {
        try(var ignored=sourceSession(false)) {
            var notification=OledaFind.class.getDeclaredMethod("claimDataFailureNotification",boolean.class);
            notification.setAccessible(true);
            field(OledaFind.class,"sourceWaitStartedAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
            loadSource();
            org.junit.jupiter.api.Assertions.assertNull(notification.invoke(null,false));
            org.junit.jupiter.api.Assertions.assertNotNull(notification.invoke(null,true));
            org.junit.jupiter.api.Assertions.assertNull(notification.invoke(null,true));
            field(OledaFind.class,"loadFailureAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(9));
            tickSource();
            field(OledaFind.class,"sourceWaitStartedAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
            loadSource();
            org.junit.jupiter.api.Assertions.assertNotNull(OledaFind.initializationDataFailure());
            org.junit.jupiter.api.Assertions.assertNull(notification.invoke(null,true));
        }
    }

    @Test void aPreviousIndexWithTheSameKeyCannotHideWorkForTheNewSignedHash() throws Exception {
        try(var ignored=sourceSession(true)) {
            field(ResourceUpdates.class,"index").set(null,new ResourceUpdates.Index(2,"f".repeat(64),null));
            org.junit.jupiter.api.Assertions.assertNull(ResourceUpdates.index(2));
            org.junit.jupiter.api.Assertions.assertTrue(ResourceUpdates.indexPreparationPending(2));
            field(ResourceUpdates.class,"progress").set(null,new cn.oleda.find.resources.ResourceDownloadCache.Progress(
                    cn.oleda.find.resources.ResourceDownloadCache.Stage.FAILED,"test",0,0,0));
            org.junit.jupiter.api.Assertions.assertFalse(ResourceUpdates.indexPreparationPending(2));
        }
    }

    @Test void reconnectRestartsTheMissingSourceGracePeriod() throws Exception {
        try(var ignored=sourceSession(false)) {
            loadSource();
            var generation=field(cn.oleda.find.onboarding.ClientAccess.class,"generation");
            long previous=generation.getLong(null);
            try {
                field(OledaFind.class,"sourceWaitStartedAt").setLong(null,System.nanoTime()-java.util.concurrent.TimeUnit.SECONDS.toNanos(30));
                generation.setLong(null,previous+1);
                tickSource();
                org.junit.jupiter.api.Assertions.assertNull(OledaFind.initializationDataFailure());
                org.junit.jupiter.api.Assertions.assertTrue(System.nanoTime()-field(OledaFind.class,"sourceWaitStartedAt").getLong(null)
                        <java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
            } finally { generation.setLong(null,previous); }
        }
    }

    @Test void reconnectCanReportTheSameRealFailureOnceForTheNewConnection() throws Exception {
        try(var ignored=sourceSession(false)) {
            var notification=OledaFind.class.getDeclaredMethod("claimDataFailureNotification",boolean.class);
            notification.setAccessible(true);
            var generation=field(cn.oleda.find.onboarding.ClientAccess.class,"generation");
            long previous=generation.getLong(null);
            try {
                field(OledaFind.class,"loadFailure").set(null,"same source failure");
                org.junit.jupiter.api.Assertions.assertNotNull(notification.invoke(null,true));
                org.junit.jupiter.api.Assertions.assertNull(notification.invoke(null,true));
                generation.setLong(null,previous+1);
                org.junit.jupiter.api.Assertions.assertNotNull(notification.invoke(null,true));
                org.junit.jupiter.api.Assertions.assertNull(notification.invoke(null,true));
            } finally { generation.setLong(null,previous); }
        }
    }

    @Test
    void missingOnlineAndLegacyIndexEntersAnObservableAutomaticRetryPath() throws Exception { 
        String source = Files.readString(
                Path.of("src/main/java/cn/oleda/find/OledaFind.java"),
                StandardCharsets.UTF_8);

        assertFalse(source.contains(
                        "if(online==null&&!Files.isRegularFile(legacy)) return;"),
                "a missing source must never silently return while the HUD remains OPENING");
        assertTrue(source.contains("WAITING_FOR_SOURCE"),
                "the 4/5 card needs a distinct waiting source state");
        assertTrue(source.contains("SOURCE_WAIT_TIMEOUT"),
                "waiting forever must become a visible, automatically retryable timeout");
        assertTrue(source.contains("ResourceUpdates.indexLoadProgress"),
                "step 4/5 must consume live server structure parse progress");

        String resourceUpdates = Files.readString(
                Path.of("src/main/java/cn/oleda/find/ResourceUpdates.java"),
                StandardCharsets.UTF_8);
        assertTrue(resourceUpdates.contains("indexLoadState=new IndexLoadState"),
                "the server parser must publish phase and byte progress before installing the index");
        assertTrue(resourceUpdates.contains("pack.structure().length"),
                "live parse progress must use the real encoded component length");
    }
}

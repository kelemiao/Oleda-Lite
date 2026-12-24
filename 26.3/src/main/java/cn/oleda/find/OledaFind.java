package cn.oleda.find;

import java.io.BufferedReader;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import cn.oleda.find.render.ConnectionLineRenderer;

import xaero.hud.minimap.BuiltInHudModules;
import xaero.hud.minimap.module.MinimapSession;
import xaero.hud.minimap.world.MinimapWorld;
import xaero.hud.minimap.world.MinimapWorldManager;
import xaero.hud.minimap.world.container.MinimapWorldContainer;

/**
 * Xaero Structure Finder 注入模组入口。
 *
 * <p>主要走 Xaero 官方第三方标点 + Fabric 命令/事件；另有少量 Mixin 用于 Xaero 地图右键传送接管：
 * <ol>
 *   <li>启动时注册 /xfind 命令树并按需异步解密解析离线索引 worldgen.xfg
 *       （config/oleda/）；命令在数据未就绪时给出可见提示而非消失；</li>
 *   <li>每 tick 探测 Xaero 会话/世界容器，按维度与玩家位置把「常显类型」的结构
 *       经 ThirdPartyWaypointManager 灌入地图渲染（Minimap + World Map 共用）；</li>
 *   <li>/xfind 命令树：标记、快速到达、查找、隐藏标记、设置、重试。</li>
 * </ol>
 */
public final class OledaFind implements ClientModInitializer {

	private static volatile WorldgenData data;
	private static volatile FindConfig config;
	private static volatile MarkerService markers;
	private static volatile StructureNames structureNames;
	private static volatile StructureCatalog structureCatalog;
	private static volatile StructureNames biomesNames;
	private static volatile Object currentContainer;
	private static String lastDimension = "";
	private static volatile boolean loading;

	private static volatile boolean loaded;
	/** 离线数据加载失败的人类可读原因；由 tick 展示一次。null=尚无失败。 */
	private static volatile String loadFailure;
	private static volatile boolean usedEmbeddedData;
	/** 已加载数据所用的数据密钥版本(0=未加载)。服务端换钥后版本变化 → 重载。 */
	private static volatile int loadedKeyVersion;
    private static final long SOURCE_WAIT_TIMEOUT = java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
    private static final long SOURCE_RETRY_DELAY = java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
    private static volatile long sourceWaitStartedAt;
    private static volatile long loadFailureAt;

	public static WorldgenData data() {
		return data;
	}

	public static FindConfig config() {
		return config;
	}

	public static boolean usesEmbeddedData() {
		return usedEmbeddedData;
	}

	public static MarkerService markers() {
		return markers;
	}

	public static StructureNames names() {
		return structureNames;
	}

	public static StructureCatalog catalog() {
		return structureCatalog;
	}

	public static StructureNames biomes() {
		return biomesNames;
	}

	public static MinimapWorldContainer currentContainer() {
		return currentContainer == null ? null : (MinimapWorldContainer) currentContainer;
	}

	public static String currentDimension() {
		Minecraft mc = Minecraft.getInstance();
		return mc.player == null || mc.player.level() == null ? "" : mc.player.level().dimension().toString();
	}

	public static void onConfigChanged() {
		if (config != null) config.normalizeLineOptions();
	}

	@Override
	public void onInitializeClient() {
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(
				client -> cn.oleda.find.compat.EmfPinnedModelGuard.release());
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(
				client -> baritone.cache.WorldProvider.saveAllWorldsOnExit());
		// 牌子：给反编译的人留的联系方式。故意不混淆、不加密，见 cn.oleda.find.Notice 的类注释。
		Notice.print();
		// 完整性自检预热(异步):被篡改的构建自检不过 → 不请求服务器会话,保留默认飞行参数。
		cn.oleda.find.secure.IntegrityCheck.warmUp();
		FindKeyMappings.register();
		FastArrivalClient.register();
		FastArrivalHud.register();
		config = new FindConfig(Minecraft.getInstance().gameDirectory.toPath());
		config.load();
		cn.oleda.find.onboarding.ClientAccess.initialize(false);
		cn.oleda.find.onboarding.ClientAccess.register();
		ResourceUpdates.warmUp();
		// 小镇传送点本地档案(2026-09-24):自己抓的 home、云端档案缓存、上报队列
		cn.oleda.find.town.TownPoints.load(config.dataDirectory());
		// 〇.9.19:首次启动把内置壁纸解压到 config/oleda/wallpapers/builtin/
		cn.oleda.find.localflight.WallpaperService.ensureExtracted();
		// 命令树无条件注册：数据未就绪时命令给出可见提示，而不是整棵消失。
		FindCommands.register(config);
		if (config.loadOfflinePackage) {
			loadDataAsync();
		} else {
			System.out.println("[Oleda] 离线包加载已在设置中关闭");
		}

		ConnectionLineRenderer.register();
		// 26.2 removed LevelRenderer.renderLevel; dispatch Baritone's render event
		// through the Fabric BEFORE_GIZMOS bridge instead of the old mixin.
		BaritoneRenderHook.register();
		// FlightScreenMixin resolves null/terrain requests before vanilla screen init and forced rendering.
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
				(handler, mc) -> cn.oleda.find.secure.SecureSession.onDisconnect());
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			cn.oleda.find.ResourceReloadCoordinator.tick(mc);
			cn.oleda.find.localflight.LocalFlightManager.tick(mc);
			cn.oleda.find.compat.EmfPinnedModelGuard.tick(mc);
			// 手飞记录(1.3.16):玩家自己滑翔也全程留档(会话/按键/收发包与自动飞共用同一时间轴)
			cn.oleda.find.localflight.ManualWatch.tick(mc);
			// 可选的手动激流烟花：只自动化蓄力/释放，不碰视角或其他输入。
			cn.oleda.find.localflight.RiptideFireworkController.tick(mc);
			FastArrivalClient.tick();
			// 服务器门控会话:进服务器自动取「飞行调参 + 数据密钥」,退出服务器/关游戏自动销毁。
			// 放在 FastArrivalClient.tick 之后 —— enroll 由它驱动,本会话依赖 enroll 的身份。
			cn.oleda.find.secure.SecureSession.tick(mc);
			cn.oleda.find.onboarding.ClientAccess.tick(mc);
			// 资源更新完成后的那一句提示走原版叠加消息(Lite 没有右上角卡片)。
			cn.oleda.find.ResourceUpdates.deliverNotification(
					cn.oleda.find.secure.SecureSession.isRegistered()
							&& cn.oleda.find.secure.SecureSession.initializationMetadataReady(),
					message -> OverlayNotice.actionBar(mc, message));
			// 离线数据(会话密钥门控)的加载调度:有钥才加载,换钥自动重载。
			tickDataLoading(mc);
			FastArrivalHud.tick(mc);
			// Tweakeroo 伪潜行守卫：男中音寻路期间自动关掉它（没装 Tweakeroo = 一次 map 查询）。
			// 放在「离线数据就绪」检查之前 —— 它跟数据无关，数据加载失败也该照常守。
			cn.oleda.find.compat.TweakerooFakeSneakGuard.tick(mc);
			// 小镇传送观察(2026-09-24):抓 /home、/phome、/ts 的落点;补传上报队列
			cn.oleda.find.town.TownCommandWatcher.tick(mc);
			cn.oleda.find.town.TransitEnclosureScanner.tick(mc);
			cn.oleda.find.compat.HudHide.tick(mc);
			String failure = claimDataFailureNotification(mc.player != null
					&& cn.oleda.find.onboarding.ClientAccess.ready());
			if (failure != null) {
				mc.gui.hud.getChat().addClientSystemMessage(cn.oleda.find.HudText.component(
						Component.literal("§c[欧乐达] " + failure)));
			}
			if (!cn.oleda.find.onboarding.ClientAccess.ready()) {
				FindCommands.discardLockedScanInput();
				return;
			}
			if (!loaded || data == null) {
				return;
			}
			FindCommands.tickQuickPrefetch(mc);
			if (mc.player == null || mc.level == null) {
				currentContainer = null;
				return;
			}
			markers.tickTracking(currentDimension(), mc.player.position());
			try { probeAndRefresh(mc); }
			catch (LinkageError error) {
				currentContainer = null;
				cn.oleda.find.compat.XaeroCompatibility.disableWaypoints(error);
			}
			FindCommands.tickScan(mc);
		});
	}

	/** 离线数据的会话门控加载调度(每 tick 廉价判定):有会话密钥才加载;服务端换钥自动重载。 */
    public static boolean initializationDataReady() {
        if (config == null) return false;
        return !config.loadOfflinePackage || loaded && data != null && markers != null
                && cn.oleda.find.secure.SecureSession.hasSession()
                && loadedKeyVersion == cn.oleda.find.secure.SecureSession.dataKeyVersion();
    }

    public static String initializationDataFailure() { return loadFailure; }
    private static String lastDataFailureNotification;
    private static long dataFailureNotificationConnection=Long.MIN_VALUE;
    private static String claimDataFailureNotification(boolean allowed) {
        String failure=loadFailure;
        long connection=cn.oleda.find.onboarding.ClientAccess.generation();
        if(!allowed||failure==null||connection==dataFailureNotificationConnection
                &&failure.equals(lastDataFailureNotification))return null;
        dataFailureNotificationConnection=connection;
        lastDataFailureNotification=failure;
        return failure;
    }
    private record DataPreparation(long attempt, long connection, WorldgenData.LoadProgress progress) {}
    private static final java.util.concurrent.atomic.AtomicReference<DataPreparation> initializationDataProgress =
            new java.util.concurrent.atomic.AtomicReference<>(new DataPreparation(0, -1,
                    new WorldgenData.LoadProgress(WorldgenData.LoadStage.OPENING, 0, -1)));
    private static final java.util.concurrent.atomic.AtomicLong dataLoadAttempt = new java.util.concurrent.atomic.AtomicLong();
    public static WorldgenData.LoadProgress initializationDataProgress() {
        var current = initializationDataProgress.get();
        if (current.connection() != cn.oleda.find.onboarding.ClientAccess.generation()) {
            return new WorldgenData.LoadProgress(WorldgenData.LoadStage.OPENING, 0, -1);
        }
        // ResourceUpdates parses the authenticated structure component before
        // publishing its index. Surface those real source bytes while 4/5 is
        // active; otherwise the card remains at OPENING and looks stalled.
        var online = ResourceUpdates.indexLoadProgress(
                cn.oleda.find.secure.SecureSession.dataKeyVersion());
        return online == null ? current.progress() : online;
    }

    public static void retryInitializationData() {
        if (loadFailure == null || loaded) return;
        loadFailure = null;
        loadFailureAt = 0L;
        sourceWaitStartedAt = 0L;
        loading = false;
        loadDataAsync();
    }

    private static volatile String attemptedStructureHash;
    private static volatile int attemptedStructureKeyVersion;
    private static volatile long attemptedStructureConnection=Long.MIN_VALUE;

    private static void tickDataLoading(Minecraft mc) {
        if (config == null || !config.loadOfflinePackage) return;
        if(attemptedStructureConnection!=cn.oleda.find.onboarding.ClientAccess.generation())resetStructureLoad();
        long now = System.nanoTime();
        if (loadFailure != null && loadFailureAt != 0L
                && now - loadFailureAt >= SOURCE_RETRY_DELAY) {
            loadFailure = null;
            loadFailureAt = 0L;
            sourceWaitStartedAt = 0L;
        }
        int keyVersion=cn.oleda.find.secure.SecureSession.dataKeyVersion();
        var online=ResourceUpdates.index(keyVersion);
        if(loadFailure!=null&&ResourceUpdates.indexPreparationPending(keyVersion)) {
            loadFailure=null;loadFailureAt=0L;sourceWaitStartedAt=0L;
        }
        if ((loading||loaded||loadFailure!=null)&&!cn.oleda.find.secure.SecureSession.hasSession()) {
            resetStructureLoad();
            return;
        }
        if (keyVersion>0 && ((loading||loaded||loadFailure!=null)&&attemptedStructureKeyVersion!=keyVersion
                || online!=null&&!online.sha256().equals(attemptedStructureHash))) {
            resetStructureLoad();
        }
        if (!loaded&&!loading&&loadFailure==null) loadDataAsync();
    }

    private static void resetStructureLoad() {
        dataLoadAttempt.incrementAndGet();
        loaded=false;loading=false;data=null;structureNames=null;structureCatalog=null;biomesNames=null;markers=null;
        usedEmbeddedData=false;loadFailure=null;
        loadFailureAt=0L;sourceWaitStartedAt=0L;
        attemptedStructureConnection=cn.oleda.find.onboarding.ClientAccess.generation();
    }

    private static void loadDataAsync() {
        if(attemptedStructureConnection!=cn.oleda.find.onboarding.ClientAccess.generation())resetStructureLoad();
        if (loading||loaded||config==null) return;
        byte[] rawKey=cn.oleda.find.secure.SecureSession.dataKey();
        if(rawKey==null) return;
        int keyVersion=cn.oleda.find.secure.SecureSession.dataKeyVersion();
        var online=ResourceUpdates.index(keyVersion);
        Path legacy=config.dataFile();
        if(online==null&&!Files.isRegularFile(legacy)) {
            attemptedStructureKeyVersion=keyVersion;
            attemptedStructureHash=null;
            long now=System.nanoTime();
            if(ResourceUpdates.indexPreparationPending(keyVersion)) {
                sourceWaitStartedAt=0L;
                long connection=cn.oleda.find.onboarding.ClientAccess.generation();
                DataPreparation prior=initializationDataProgress.get();
                long attempt=prior.connection()==connection?prior.attempt():dataLoadAttempt.incrementAndGet();
                initializationDataProgress.set(new DataPreparation(attempt,connection,
                        new WorldgenData.LoadProgress(WorldgenData.LoadStage.WAITING_FOR_SOURCE,0,-1)));
                return;
            }
            if(sourceWaitStartedAt==0L) sourceWaitStartedAt=now;
            long connection=cn.oleda.find.onboarding.ClientAccess.generation();
            DataPreparation prior=initializationDataProgress.get();
            long attempt=prior.connection()==connection
                    &&prior.progress().stage()==WorldgenData.LoadStage.WAITING_FOR_SOURCE
                    ?prior.attempt():dataLoadAttempt.incrementAndGet();
            if(now-sourceWaitStartedAt>=SOURCE_WAIT_TIMEOUT) {
                sourceWaitStartedAt=0L;
                loadFailureAt=now;
                loadFailure="资源源尚未就绪：未收到在线索引，且本地资源包不存在。正在自动重试；也可用 /oledaresources 手动导入";
                initializationDataProgress.set(new DataPreparation(attempt,connection,
                        new WorldgenData.LoadProgress(WorldgenData.LoadStage.WAITING_FOR_SOURCE,0,-1)));
                System.err.println("[Oleda] "+loadFailure);
            } else {
                initializationDataProgress.set(new DataPreparation(attempt,connection,
                        new WorldgenData.LoadProgress(WorldgenData.LoadStage.WAITING_FOR_SOURCE,0,-1)));
            }
            return;
        }
        sourceWaitStartedAt=0L;
        loadFailureAt=0L;
        byte[] sessionKey=online==null?rawKey.clone():null;
        String structureHash=online==null?null:online.sha256();
        attemptedStructureHash=structureHash;
        attemptedStructureKeyVersion=keyVersion;
        loading=true;
        long attempt=dataLoadAttempt.incrementAndGet();
        long connection=cn.oleda.find.onboarding.ClientAccess.generation();
        initializationDataProgress.set(new DataPreparation(attempt,connection,
                new WorldgenData.LoadProgress(WorldgenData.LoadStage.OPENING,0,-1)));
        CompletableFuture.runAsync(()->{
            try {
                WorldgenData d=online==null?WorldgenData.load(OfflinePackageCodec.open(legacy,sessionKey),Files.size(legacy), update->
                        initializationDataProgress.updateAndGet(current -> current.attempt()==attempt
                                && current.connection()==connection
                                && connection==cn.oleda.find.onboarding.ClientAccess.generation()
                                ?new DataPreparation(attempt,connection,update):current)):online.data();
                // Server-authoritative data is already parsed inside ResourceUpdates.
                // The remaining name/catalog work can still take long enough to look
                // frozen, so publish the same discrete stages instead of leaving the
                // initialization card at OPENING until every cache is complete.
                reportInitializationData(attempt, connection,
                        WorldgenData.LoadStage.CATALOG, 0, 3);
                StructureNames sn=StructureNames.load(openReader("names.json",config.dataDirectory().resolve("names.json")));
                sn.mergeMissing(d.exportedLabels());
                reportInitializationData(attempt, connection,
                        WorldgenData.LoadStage.CATALOG, 1, 3);
                StructureNames biomes=StructureNames.load(openReader("biomes.json",config.dataDirectory().resolve("biomes.json")));
                biomes.mergeMissing(d.exportedLabels());
                reportInitializationData(attempt, connection,
                        WorldgenData.LoadStage.VALIDATING, 2, 3);
                var catalog=StructureCatalog.build(d,sn);
                reportInitializationData(attempt, connection,
                        WorldgenData.LoadStage.VALIDATED, 3, 3);
                var service=new MarkerService(d,config,sn,biomes);
                var mc=Minecraft.getInstance();
                mc.execute(()->{
                    if(dataLoadAttempt.get()!=attempt)return;
                    loading=false;
                    if(connection!=cn.oleda.find.onboarding.ClientAccess.generation()
                            ||keyVersion!=cn.oleda.find.secure.SecureSession.dataKeyVersion())return;
                    data=d;structureNames=sn;biomesNames=biomes;structureCatalog=catalog;markers=service;
                    loadedKeyVersion=keyVersion;loaded=true;lastDataFailureNotification=null;
                    System.out.println("[Oleda] 结构/群系索引已加载: "+d.totalStructures()+" 个结构, "+d.allSets().size()+" 种类型"
                            +(structureHash==null?"（旧版外部文件）":"（外置资源包）"));
                });
            } catch(IOException|RuntimeException error) {
                Minecraft.getInstance().execute(()->{
                    if(dataLoadAttempt.get()!=attempt)return;
                    loading=false;
                    if(connection!=cn.oleda.find.onboarding.ClientAccess.generation())return;
                    loadFailure="离线索引加载失败："+error.getMessage()+"。可用 /oledaresources 导入完整资源包";
                    loadFailureAt=System.nanoTime();
                    System.err.println("[Oleda] "+loadFailure);
                });
            } finally {
                if(sessionKey!=null)java.util.Arrays.fill(sessionKey,(byte)0);
            }
        });
    }

    private static void reportInitializationData(long attempt, long connection,
                                                 WorldgenData.LoadStage stage,
                                                 long processed, long total) {
        initializationDataProgress.updateAndGet(current -> current.attempt() == attempt
                && current.connection() == connection
                && connection == cn.oleda.find.onboarding.ClientAccess.generation()
                ? new DataPreparation(attempt, connection,
                new WorldgenData.LoadProgress(stage, processed, total)) : current);
    }

	/** 数据文件解析:外部 config 优先(便于不换 jar 更新数据),缺省回退 jar 内嵌资源。 */
	private static InputStream openData(String name, Path external) throws IOException {
		if (Files.exists(external)) {
			System.out.println("[Oleda] 离线数据 " + name + " <- 外部文件 " + external);
			return Files.newInputStream(external);
		}
		InputStream embedded = OledaFind.class.getResourceAsStream("/assets/oleda/" + name);
		if (embedded == null) {
			throw new IOException("离线数据缺失: " + name + "（外部 " + external + " 不存在，jar 内嵌资源也未找到）");
		}
		usedEmbeddedData = true;
		System.out.println("[Oleda] 离线数据 " + name + " <- jar 内嵌");
		return embedded;
	}

	private static BufferedReader openReader(String name, Path external) throws IOException {
		return new BufferedReader(new InputStreamReader(openData(name, external), StandardCharsets.UTF_8));
	}

	private static void probeAndRefresh(Minecraft mc) {
		if (mc.player == null || mc.player.level() == null) {
			return;
		}
        currentContainer = null;
        if (!cn.oleda.find.compat.XaeroCompatibility.waypointsAvailable()) return;
		String dim = mc.player.level().dimension().toString();
		try {
			MinimapSession session = BuiltInHudModules.MINIMAP.getCurrentSession();
			if (session == null) {
				return;
			}
			MinimapWorldManager wm = session.getWorldManager();
			MinimapWorld world = wm.getCurrentWorld();
			if (world == null) {
				return;
			}
			MinimapWorldContainer container = world.getContainer();
			if (container == null) {
				return;
			}
			currentContainer = container;
			markers.tickTemporaryScans(container);
			markers.ensureTargetAttached(container, dim);
			boolean dimChanged = !dim.equals(lastDimension);
			lastDimension = dim;
			double px = mc.player.getX(), pz = mc.player.getZ();
			if (dimChanged || markers.shouldRefresh(px, pz)) {
				markers.refresh(container, px, pz, dim.contains("the_nether"));
			}
		} catch (RuntimeException e) {
			// Xaero 会话尚未就绪等瞬态情况：静默跳过
		}
	}
}

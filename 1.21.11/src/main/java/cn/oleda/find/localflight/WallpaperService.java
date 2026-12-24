package cn.oleda.find.localflight;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 飞行遮罩壁纸服务(〇.9.19):随机底图 + 首启解压 + 玩家自定义。
 * - 目录:config/oleda/wallpapers/  玩家自己的壁纸(png/jpg)放根目录;
 *   mod 内置 1 张首次启动解压到 wallpapers/builtin/(缺失才补,不覆盖玩家改动);
 * - 选图:每次起飞从"玩家目录 + (未开"仅用本地壁纸"时)云端壁纸和 builtin/"真随机挑一张
 *   (2026-12-12 起;原来按文件名排序,永远是最前面那张能加载的),避免与上一张重复;
 *   云端全分辨率壁纸在时不放同名的 builtin 兜底图(见 compose);
 *   玩家目录空且仅本地 → 返回 null(遮罩只画黑幕不画底图);
 * - 提前解码:下单那一刻由 TakeoffMask.beginFlight 在后台把下一张解码好,起飞时主线程只注册贴图;
 *   下一张还是当前这张(文件没变)就沿用现有贴图,不重新解码;
 * - 兜底:builtin 被整个删掉/解压失败时,直接用 mod 内部资源贴图;
 * - 加载:文件图 NativeImage.read → DynamicTexture 注册到固定 id(注册前 release
 *   上一张,显存常驻最多一张);资源图走原版按 id 懒加载,无需注册。
 */
public final class WallpaperService {
	/** 每次选图后注册文件纹理的固定 id(同 id 重复注册前先 release,防显存泄漏)。 */
	private static final Identifier DYNAMIC_ID =
			Identifier.fromNamespaceAndPath("oleda", "dynamic_wallpaper");
	/** Only the current bundled wallpaper participates; obsolete extracted defaults are ignored. */
	private static final String[][] BUILTINS = {
			{"wallpapers/default_1123.png", "default_1123.png"}
	};
	private static final Identifier RESOURCE_FALLBACK =
			Identifier.fromNamespaceAndPath("oleda", "wallpapers/default_1123.png");

	private static boolean extracted;
	/** 上一张用的是哪个文件(按完整路径比,不按文件名:云端图和 builtin 兜底图同名)。 */
	private static Path lastPicked;
	/** 挑图用的随机源:真随机(原来按文件名排序取第一张能加载的,永远是最前面那一两张)。 */
	private static final java.util.Random RANDOM = new java.util.Random();

	/** 后台提前解码好的下一张;同一时间最多留一张,取走、丢弃、放入都在这个锁里。 */
	private static final Object PREPARED_LOCK = new Object();
	private static Prepared prepared;
	/** 每次「重新预解」或「丢弃」都 +1:后台解码完成时对不上号,就说明这张已经没人要了。 */
	private static int preparedGeneration;
	private record Prepared(Path file, NativeImage image, boolean localOnly) {}

	/** 当前注册在 {@link #DYNAMIC_ID} 上的那张;下一次还是它(文件没变)就不重新解码。 */
	private static Current current;
	private record Current(Path file, long size, long mtime, Wallpaper wallpaper) {}

	/** 选中的一张壁纸:id(可直接 blit)+ 原始宽高(cover 缩放用)+ 来源名(日志诊断用)+ 原文件(资源兜底为 null)。 */
	public record Wallpaper(Identifier id, int width, int height, String source, java.nio.file.Path file) {}

	private WallpaperService() {}

	/** 改名迁移(〇.9.25):旧目录 config/olela-finderlite/wallpapers 的玩家图搬到新目录
	 *  (只搬根目录图片,不动 builtin,目标已存在不覆盖)。 */
	private static void migrateLegacyWallpapers() {
		try {
			Path legacy = FabricLoader.getInstance().getConfigDir()
					.resolve("olela-finderlite").resolve("wallpapers");
			if (!Files.isDirectory(legacy)) return;
			Files.createDirectories(userDir());
			try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(legacy)) {
				for (Path f : ds) {
					if (!Files.isRegularFile(f)) continue;
					String n = f.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
					if (!(n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg"))) continue;
					Path target = userDir().resolve(f.getFileName().toString());
					if (Files.notExists(target)) Files.copy(f, target);
				}
			}
			System.out.println("[Oleda] 已从旧目录迁移玩家壁纸: " + legacy);
		} catch (Exception e) {
			System.err.println("[Oleda] 旧壁纸迁移失败: " + e.getMessage());
		}
	}

	/** 玩家壁纸目录:config/oleda/wallpapers(玩家自己的放这里)。 */
	public static Path userDir() {
		return FabricLoader.getInstance().getConfigDir()
				.resolve("oleda").resolve("wallpapers");
	}

	/** 内置壁纸解压目录(builtin/ 子目录,与玩家自己的区分开)。 */
	public static Path builtinDir() {
		return userDir().resolve("builtin");
	}

	/** 首次启动把内置壁纸解压到 builtin/(已存在不覆盖;玩家删了某张,下次启动会补回)。 */
	public static void ensureExtracted() {
		if (extracted) return;
		extracted = true;
		migrateLegacyWallpapers();
		try {
			Files.createDirectories(builtinDir());
			for (String[] b : BUILTINS) {
				Path target = builtinDir().resolve(b[1]);
				if (Files.exists(target)) continue;
				try (InputStream in = WallpaperService.class.getResourceAsStream("/assets/oleda/" + b[0])) {
					if (in != null) Files.copy(in, target);
				}
			}
			Path readme = userDir().resolve("说明.txt");
			if (Files.notExists(readme)) {
				Files.writeString(readme, """
						欧乐达飞行遮罩壁纸

						- 把你自己的壁纸(png/jpg)放进本目录即可,每次起飞随机换一张;
						- builtin/ 是 mod 自带的 1 张,删了会在下次启动补回;
						- 设置界面 → 个性化:
						  "仅用本地壁纸"打开后只随机本目录的图(不含 builtin/);
						  "打开壁纸文件夹"随时跳转到这里;
						  Tips 输入框改 HUD 轮播小贴士,多条用 ｜ 分隔,清空恢复默认。
						""");
			}
		} catch (Exception e) {
			System.err.println("[Oleda] 壁纸解压失败: " + e.getMessage());
		}
	}

	/** 候选池:玩家目录(+未开仅本地时的云端壁纸和 builtin/),经 {@link #compose} 挑选。 */
	private static List<Path> pool(boolean localOnly) {
		Path cloud = localOnly ? null : cloudWallpaperPath();
		List<Path> builtin = new ArrayList<>();
		if (!localOnly) {
			for (String[] entry : BUILTINS) {
				Path file = builtinDir().resolve(entry[1]);
				if (Files.isRegularFile(file)) builtin.add(file);
			}
		}
		List<Path> own = new ArrayList<>();
		scanImages(own, userDir());
		return compose(own, cloud, builtin, lastPicked);
	}

	/**
	 * 这次可以从哪些图里挑(纯计算,便于单测)。
	 * <ul>
	 *   <li>云端全分辨率壁纸在的时候,和它同名的 builtin 兜底图(只有 256×256)不进候选:
	 *       两者是同一张图的两种分辨率,没有理由去挑糊的那张;</li>
	 *   <li>候选多于 1 张时避开上一张,按完整路径比,而且只移除一个,池子不会被剔空。
	 *       以前按文件名比,云端图和兜底图同名,一起被剔掉后池子空了,每次起飞都落到
	 *       jar 里那张 256×256 的最低兜底(2026-12-13 用户实测)。</li>
	 * </ul>
	 */
	static List<Path> compose(List<Path> own, Path cloud, List<Path> builtin, Path lastPicked) {
		List<Path> pool = new ArrayList<>(own);
		if (cloud != null) pool.add(cloud);
		for (Path file : builtin) {
			if (cloud == null || !file.getFileName().toString().equals(cloud.getFileName().toString())) {
				pool.add(file);
			}
		}
		// 只移除一个:候选多于 1 张时池里至少还剩一张(重复项也剔不空)。
		if (pool.size() > 1 && lastPicked != null) pool.remove(lastPicked);
		return pool;
	}

	/**
	 * 随机挑一张:玩家目录(+未开仅本地时的云端壁纸和 builtin/),避免与上一张重复。
	 * 后台已经提前解好一张就直接注册(主线程不解码);抽到的还是当前注册的那张(文件没变)就沿用。
	 */
	public static Wallpaper pickRandom(boolean localOnly) {
		ensureExtracted();
		List<Path> pool = pool(localOnly);
		java.util.Collections.shuffle(pool, RANDOM);
		Prepared ready = takePrepared();
		if (ready != null && ready.localOnly() == localOnly && pool.contains(ready.file())
				&& !isCurrent(ready.file())) {
			Wallpaper w = register(ready.file(), ready.image());
			if (w != null) {
				lastPicked = ready.file();
				return w;
			}
		} else if (ready != null) {
			ready.image().close();      // 预解时的设置或候选池已经变了,或者它正是当前注册的这张:用不上
		}
		for (Path file : pool) {
			Wallpaper w = isCurrent(file) ? current.wallpaper() : loadFile(file);
			if (w != null) {
				lastPicked = file;
				return w;
			}
		}
		// 玩家目录没有可用的:仅本地模式就不画底图;否则用 mod 内部资源兜底
		if (localOnly) return null;
		return new Wallpaper(RESOURCE_FALLBACK, 256, 256,
				"res:" + RESOURCE_FALLBACK.getPath(), null);
	}

	/**
	 * 后台提前解码下一张壁纸。下单那一刻调({@code TakeoffMask.beginFlight}):真正要画是起飞的时候,
	 * 中间有几秒。候选池里除上一张外没别的就不解码,到时候直接沿用现在这张。
	 */
	public static void prefetch(boolean localOnly) {
		ensureExtracted();
		int ticket;
		synchronized (PREPARED_LOCK) {
			ticket = ++preparedGeneration;
			if (prepared != null) {
				prepared.image().close();
				prepared = null;
			}
		}
		List<Path> pool = pool(localOnly);
		// 只有当前注册的这一张:没什么可提前解的(否则每次起飞都白解一遍 5 MB 的 PNG 再重传贴图)
		if (pool.isEmpty() || pool.size() == 1 && isCurrent(pool.getFirst())) return;
		java.util.Collections.shuffle(pool, RANDOM);
		Thread worker = new Thread(() -> {
			for (Path file : pool) {
				NativeImage image;
				try (InputStream in = Files.newInputStream(file)) {
					image = NativeImage.read(in);
				} catch (Exception e) {
					continue;       // 这张解不开:起飞时主线程那条路会照旧报出来
				}
				boolean wanted;
				synchronized (PREPARED_LOCK) {
					wanted = ticket == preparedGeneration;
					if (wanted) prepared = new Prepared(file, image, localOnly);
				}
				if (!wanted) image.close();     // 期间被丢弃或重新预解过:这张没人要了
				return;
			}
		}, "Oleda-wallpaper-prefetch");
		worker.setDaemon(true);
		worker.start();
	}

	/** 取走后台解好的那张(没有就返回 null)。 */
	private static Prepared takePrepared() {
		synchronized (PREPARED_LOCK) {
			Prepared taken = prepared;
			prepared = null;
			return taken;
		}
	}

	/** 丢掉后台解好但没用上的那张(遮罩关掉时):别让一张解码好的大图一直占着内存。 */
	public static void discardPrepared() {
		Prepared stale;
		synchronized (PREPARED_LOCK) {
			preparedGeneration++;
			stale = prepared;
			prepared = null;
		}
		if (stale != null) stale.image().close();
	}

	/** 这张图是不是当前注册在 {@link #DYNAMIC_ID} 上的那张,而且文件没被改过。 */
	private static boolean isCurrent(Path file) {
		Current kept = current;
		if (kept == null || !kept.file().equals(file)) return false;
		try {
			return Files.size(file) == kept.size()
					&& Files.getLastModifiedTime(file).toMillis() == kept.mtime();
		} catch (Exception e) {
			return false;
		}
	}

	/** 把解码好的图注册到固定 id(渲染线程调);失败时关掉这张图并返回 null。 */
	private static Wallpaper register(Path file, NativeImage image) {
		DynamicTexture texture = null;
		try {
			Minecraft mc = Minecraft.getInstance();
			mc.getTextureManager().release(DYNAMIC_ID);
			current = null;
			texture = new DynamicTexture(() -> "olela_wallpaper", image);
			mc.getTextureManager().register(DYNAMIC_ID, texture);
			Wallpaper wallpaper = new Wallpaper(DYNAMIC_ID, image.getWidth(), image.getHeight(),
					file.getFileName().toString(), file);
			current = new Current(file, Files.size(file),
					Files.getLastModifiedTime(file).toMillis(), wallpaper);
			return wallpaper;
		} catch (Exception e) {
			if (texture != null) texture.close();
			else image.close();
			return null;
		}
	}

	/** Full-resolution wallpaper downloaded from the authenticated resource bundle. */
	public static Path cloudWallpaperPath() {
		Path path = cn.oleda.find.CloudUiAssets.path("wallpapers/default_1123.png");
		return path != null && Files.isRegularFile(path) ? path : null;
	}

	/** 加载一张文件壁纸并注册到固定 id(失败返回 null,调用方换下一张)。 */
	private static Wallpaper loadFile(Path file) {
		try (InputStream in = Files.newInputStream(file)) {
			Wallpaper wallpaper = register(file, NativeImage.read(in));
			if (wallpaper == null) throw new IllegalStateException("贴图注册失败");
			return wallpaper;
		} catch (Exception e) {
			System.err.println("[Oleda] 壁纸加载失败 " + file.getFileName() + ": " + e.getMessage());
			return null;
		}
	}

	/** 收集目录下的 png/jpg(不递归)。 */
	private static void scanImages(List<Path> out, Path dir) {
		if (!Files.isDirectory(dir)) return;
		try (Stream<Path> s = Files.list(dir)) {
			s.filter(Files::isRegularFile).sorted().forEach(p -> {
				String n = p.getFileName().toString().toLowerCase();
				if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")) out.add(p);
			});
		} catch (Exception ignored) {
		}
	}
}

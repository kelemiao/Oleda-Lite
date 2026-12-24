package cn.oleda.find;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.zip.GZIPInputStream;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/**
 * 离线世界生成索引（worldgen.json.gz，格式 xaero-find-worldgen / schemaVersion 2，格式标签随导出工具链，改名不碰）。
 *
 * <p>采用 JsonReader 流式解析：全量数据（~9 万行大数组）在客户端 ~80MB 内完成，
 * 绝不 DOM 化整树，避免真实数据下 OOM。
 *
 * <p>结构：meta{limits.inner/outer, biomeStep, queryY, versions}，
 * structures[{id,set,x,y,z,region}]，biomes.{inner|outer|nether}{bounds,step,ids,rows(RLE),surfaces}。
 */
public final class WorldgenData {
    public enum LoadStage { WAITING_FOR_SOURCE, OPENING, STRUCTURES, BIOMES, CATALOG, VALIDATING, VALIDATED }
    public record LoadProgress(LoadStage stage, long processed, long total,
                               long sourceProcessed, long sourceTotal) {
        public LoadProgress(LoadStage stage, long processed, long total) {
            this(stage, processed, total, 0, -1);
        }
    }
    private static final class LoadReporter {
        final java.util.function.Consumer<LoadProgress> listener;
        final CountingInputStream source;
        final long sourceTotal;
        long biomeRows;
        LoadReporter(java.util.function.Consumer<LoadProgress> listener,
                     CountingInputStream source, long sourceTotal) {
            this.listener = java.util.Objects.requireNonNull(listener);
            this.source = source;
            this.sourceTotal = sourceTotal;
        }
        void report(LoadStage stage, long count) {
            listener.accept(new LoadProgress(stage, count, -1,
                    source == null ? 0 : source.count, sourceTotal));
        }
    }

    static final class CountingInputStream extends java.io.FilterInputStream {
        long count;

        CountingInputStream(InputStream input) {
            super(input);
        }

        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0) count++;
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = super.read(bytes, offset, length);
            if (read > 0) count += read;
            return read;
        }

        @Override public long skip(long length) throws IOException {
            long skipped = super.skip(length);
            if (skipped > 0) count += skipped;
            return skipped;
        }
    }

	public static final int INNER_LIMIT = 35000;
	public static final int OUTER_LIMIT = 100000;

	public record StructRec(String id, String set, int x, int y, int z, String region) {
	}

	public record BiomeRec(String id, int x, int z) {
	}

	/** 导出端审计过的二级目录；scope 为“结构”或“群系”。 */
	public record CatalogCategory(String scope, String label, List<String> leafIds) {
	}

	/** 行=z 向、列=x 向的群系网格（RLE 行流式解码 + 单槽惰性缓存）。 */
	public static final class BiomeGrid {
		final int minX, minZ, maxX, maxZ, step;
		final List<String> ids;
		final List<int[]> runsByRow;
		final int columns;
		private record Row(int index, int[] cells) {}
		private volatile Row rowCache;

		BiomeGrid(int minX, int minZ, int maxX, int maxZ, int step,
				List<String> ids, List<int[]> runsByRow, int columns) {
			this.minX = minX;
			this.minZ = minZ;
			this.maxX = maxX;
			this.maxZ = maxZ;
			this.step = step;
			this.ids = ids;
			this.runsByRow = runsByRow;
			this.columns = columns;
		}

		/** 解码第 row 行成列数组（单槽缓存）。 */
		private int[] decoded(int row) {
			Row cached = rowCache;
			if (cached != null && cached.index() == row) return cached.cells();
			int[] runs = runsByRow.get(row);
			int[] out = new int[columns];
			int col = 0;
			for (int i = 0; i + 1 < runs.length; i += 2) {
				int id = runs[i];
				int len = runs[i + 1];
				for (int k = 0; k < len && col < columns; k++) {
					out[col++] = id;
				}
			}
			rowCache = new Row(row, out);
			return out;
		}

		/** biome id 索引；越界/缺失返回 -1。 */
		public int biomeIdxAt(int x, int z) {
			if (x < minX || x > maxX || z < minZ || z > maxZ) {
				return -1;
			}
			int col = (x - minX) / step;
			int row = (z - minZ) / step;
			if (row >= runsByRow.size() || col >= columns) {
				return -1;
			}
			int idx = decoded(row)[col];
			return idx >= 0 && idx < ids.size() ? idx : -1;
		}

		public String biomeNameAt(int x, int z) {
			int idx = biomeIdxAt(x, z);
			return idx >= 0 ? ids.get(idx) : null;
		}

		BiomeRec nearest(String target, int originX, int originZ, boolean outerOnly) {
			return nearest(List.of(target), originX, originZ, outerOnly);
		}

		BiomeRec nearest(List<String> targets, int originX, int originZ, boolean outerOnly) {
			List<BiomeRec> nearest = nearest(targets, originX, originZ, outerOnly, 1);
			return nearest.isEmpty() ? null : nearest.getFirst();
		}

		/**
		 * 最近查询：从起点格按切比雪夫环向外扩散，配合安全下界早停。
		 *
		 * <p>正确性与全表扫描逐位一致：每个匹配锚点恰好被枚举一次；
		 * 只有当「环上锚点到起点的最小可能距离（(ring-1)*step）已大于
		 * 当前第 limit 近的距离」时才提前终止——此时任何未枚举格都不可能
		 * 更优或以更小坐标平局。典型群系在数环内命中，复杂度从 O(全网格)
		 * 降到 O(命中半径)，罕见远距群系退化为原上限。
		 */
        List<BiomeRec> nearest(List<String> targets, int originX, int originZ, boolean outerOnly, int limit) {
            return nearest(targets, originX, originZ, outerOnly, limit, () -> false);
        }

        /** Scan RLE runs once. Only the nearest k anchors of a matching interval can enter top k. */
        List<BiomeRec> nearest(List<String> targets, int originX, int originZ, boolean outerOnly, int limit,
                               java.util.function.BooleanSupplier cancelled) {
            if (limit <= 0) return List.of();
            boolean[] wanted = new boolean[ids.size()];
            boolean any = false;
            for (String target : targets) {
                int i = ids.indexOf(target);
                if (i >= 0) { wanted[i] = true; any = true; }
            }
            if (!any) return List.of();
            Comparator<BiomeRec> order = biomeOrder(originX, originZ);
            PriorityQueue<BiomeRec> best = new PriorityQueue<>(Math.min(limit,64), order.reversed());
            for (int row = 0; row < runsByRow.size(); row++) {
                if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
                int z = minZ + row * step;
                long dz = (long) z - originZ;
                if (best.size() == limit && dz*dz > squaredDistance(best.peek(), originX, originZ)) continue;
                int[] runs = runsByRow.get(row);
                int col = 0;
                for (int i=0;i+1<runs.length && col<columns;i+=2) {
                    int end = (int)Math.min((long)columns,(long)col+Math.max(0,runs[i+1]));
                    int id = runs[i];
                    if (id>=0 && id<wanted.length && wanted[id] && end>col) {
                        if (outerOnly && Math.abs((long)z)<=INNER_LIMIT) {
                            int leftEnd = Math.min(end-1, Math.floorDiv(-INNER_LIMIT-1-minX,step));
                            int rightStart = Math.max(col, Math.floorDiv(INNER_LIMIT-minX,step)+1);
                            offerRun(best,order,ids.get(id),col,leftEnd,z,originX,originZ,limit);
                            offerRun(best,order,ids.get(id),rightStart,end-1,z,originX,originZ,limit);
                        } else offerRun(best,order,ids.get(id),col,end-1,z,originX,originZ,limit);
                    }
                    col=end;
                }
            }
            return best.stream().sorted(order).toList();
        }

        private void offerRun(PriorityQueue<BiomeRec> best, Comparator<BiomeRec> order, String id,
                              int lo, int hi, int z, int ox, int oz, int limit) {
            if (hi<lo) return;
            long ideal=Math.round(((double)ox-minX)/step);
            int center=(int)Math.max(lo,Math.min(hi,ideal));
            // At most k candidates on either side; any further anchor already has k closer peers.
            int start=(int)Math.max(lo,(long)center-limit), end=(int)Math.min(hi,(long)center+limit);
            for(int col=start;col<=end;col++) {
                BiomeRec hit=new BiomeRec(id,minX+col*step,z);
                if(best.size()<limit) best.add(hit);
                else if(order.compare(hit,best.peek())<0) {best.poll();best.add(hit);}
            }
        }

	}

	private final List<StructRec> all = new ArrayList<>();
	private final Map<String, List<StructRec>> bySet = new HashMap<>();
	private final Map<String, List<StructRec>> byId = new HashMap<>();
	private final Map<String, LinkedHashSet<String>> childIdsBySet = new HashMap<>();
	private final List<CatalogCategory> exportedCategories = new ArrayList<>();
	private final Map<String, String> exportedLabels = new HashMap<>();
	/** {@link #all} 的坐标网格,实时扫描做半径预筛用;第一次查的时候在后台建,建好只读。 */
	private volatile StructureGrid structureGrid;
	private final java.util.concurrent.atomic.AtomicBoolean structureGridStarted =
			new java.util.concurrent.atomic.AtomicBoolean();
	private BiomeGrid inner;
	private BiomeGrid outer;
	private BiomeGrid nether;

	private WorldgenData() {
	}

	/** 从 XFG1 加密文件加载;key = 服务器会话密钥(见 SecureSession,退出即销毁)。 */
	static WorldgenData load(Path file, byte[] key) throws IOException {
		return load(OfflinePackageCodec.open(file, key));
	}

	/** Accept legacy server gzip and compact bundled XZ without changing any parsed data. */
    private static InputStream compressedInput(InputStream decrypted) throws IOException {
        var buffered = new java.io.BufferedInputStream(decrypted, 65536);
        try {
            buffered.mark(6);
            byte[] prefix = buffered.readNBytes(6);
            buffered.reset();
            if (java.util.Arrays.equals(prefix, new byte[]{(byte)0xFD, '7', 'z', 'X', 'Z', 0}))
                return new org.tukaani.xz.XZInputStream(buffered, 16384);
            return new GZIPInputStream(buffered, 65536);
        } catch (IOException | RuntimeException error) {
            try { buffered.close(); } catch (IOException ignored) {}
            throw error;
        }
    }

	/** 从已解密的 gzip 流解析（jar 内嵌离线数据走这条路径）。 */
	public static WorldgenData load(InputStream decrypted) throws IOException {
		return load(decrypted, update -> {});
	}

    /** Counts records only after they are parsed and applied; compressed EOF is not readiness. */
    public static WorldgenData load(InputStream decrypted, java.util.function.Consumer<LoadProgress> listener) throws IOException {
        return load(decrypted, -1L, listener);
    }

    /** Adds real consumed-byte progress when the caller knows the encoded source size. */
    public static WorldgenData load(InputStream decrypted, long sourceTotal,
                                    java.util.function.Consumer<LoadProgress> listener) throws IOException {
        var counted = new CountingInputStream(decrypted);
        var reporter = new LoadReporter(listener, counted, sourceTotal);
        reporter.report(LoadStage.OPENING, 0);
		try (InputStream is = compressedInput(counted);
				Reader r = new InputStreamReader(is, StandardCharsets.UTF_8);
				JsonReader jr = new JsonReader(r)) {
			if (jr.peek() != JsonToken.BEGIN_OBJECT) {
				throw new IOException("bad root json");
			}
			jr.beginObject();
			WorldgenData d = new WorldgenData();
			String format = null;
			int schemaVersion = -1;
			boolean coverageSeen = false;
			boolean coverageFailed = false;
			while (jr.hasNext()) {
				String name = jr.nextName();
				switch (name) {
				case "format" -> format = jr.nextString();
				case "schemaVersion" -> schemaVersion = jr.nextInt();
				case "coverage" -> {
					coverageSeen = true;
					coverageFailed = readCoverageHasFailures(jr);
				}
				case "structures" -> d.readStructures(jr, reporter);
				case "biomes" -> readBiomes(jr, d, reporter);
				case "catalog" -> {
                    reporter.report(LoadStage.CATALOG, 0);
                    d.readCatalog(jr);
                    reporter.report(LoadStage.CATALOG, d.exportedCategories.size() + d.exportedLabels.size());
                }
				default -> jr.skipValue();
				}
			}
			jr.endObject();
            reporter.report(LoadStage.VALIDATING, d.all.size());
			// 数据契约(〇.9.25 改名注记):format 标签 "xaero-find-worldgen" 由导出工具链
			// (OlelaSystem,未改名)写入数据文件,客户端校验必须与之逐字一致,不得随 mod 改名。
			if (!"xaero-find-worldgen".equals(format) || schemaVersion != 2) {
				throw new IOException("需要经审计的 xaero-find-worldgen schema v2 世界生成索引");
			}
			if (!coverageSeen || coverageFailed) {
				throw new IOException("世界生成覆盖清单缺失或包含失败项");
			}
            reporter.report(LoadStage.VALIDATED, d.all.size());
			return d;
		}
	}

	private static boolean readCoverageHasFailures(JsonReader jr) throws IOException {
		if (jr.peek() != JsonToken.BEGIN_OBJECT) {
			jr.skipValue();
			return true;
		}
		boolean hasFailures = false;
		jr.beginObject();
		while (jr.hasNext()) {
			String name = jr.nextName();
			if (!"failed".equals(name)) {
				jr.skipValue();
				continue;
			}
			if (jr.peek() != JsonToken.BEGIN_ARRAY) {
				jr.skipValue();
				return true;
			}
			jr.beginArray();
			if (jr.hasNext()) {
				hasFailures = true;
				jr.skipValue();
			}
			while (jr.hasNext()) {
				jr.skipValue();
			}
			jr.endArray();
		}
		jr.endObject();
		return hasFailures;
	}

	private void readStructures(JsonReader jr, LoadReporter reporter) throws IOException {
        reporter.report(LoadStage.STRUCTURES, 0);
		jr.beginArray();
		while (jr.hasNext()) {
			jr.beginObject();
			String id = null, set = null, region = "";
			int x = 0, y = 0, z = 0;
			while (jr.hasNext()) {
				String name = jr.nextName();
				switch (name) {
				case "id" -> id = jr.nextString();
				case "set" -> set = jr.nextString();
				case "x" -> x = jr.nextInt();
				case "y" -> y = jr.nextInt();
				case "z" -> z = jr.nextInt();
				case "region" -> region = jr.nextString();
				default -> jr.skipValue();
				}
			}
			jr.endObject();
			if (id == null || set == null) {
				continue;
			}
			StructRec rec = new StructRec(id, set, x, y, z, region);
			all.add(rec);
			bySet.computeIfAbsent(set, k -> new ArrayList<>()).add(rec);
			byId.computeIfAbsent(id, k -> new ArrayList<>()).add(rec);
			childIdsBySet.computeIfAbsent(set, k -> new LinkedHashSet<>()).add(id);
            if ((all.size() & 1023) == 0) reporter.report(LoadStage.STRUCTURES, all.size());
		}
		jr.endArray();
        reporter.report(LoadStage.STRUCTURES, all.size());
	}

	private static void readBiomes(JsonReader jr, WorldgenData d, LoadReporter reporter) throws IOException {
        reporter.report(LoadStage.BIOMES, reporter.biomeRows);
		jr.beginObject();
		BiomeGrid inner = null, outer = null, nether = null;
		while (jr.hasNext()) {
			String name = jr.nextName();
			BiomeGrid g = readGrid(jr, reporter);
			if (g != null) {
				switch (name) {
				case "inner" -> inner = g;
				case "outer" -> outer = g;
				case "nether" -> nether = g;
				default -> {
				}
				}
			}
		}
		jr.endObject();
		d.inner = inner;
		d.outer = outer;
		d.nether = nether;
        reporter.report(LoadStage.BIOMES, reporter.biomeRows);
	}

	private void readCatalog(JsonReader jr) throws IOException {
		if (jr.peek() != JsonToken.BEGIN_OBJECT) {
			jr.skipValue();
			return;
		}
		jr.beginObject();
		while (jr.hasNext()) {
			switch (jr.nextName()) {
			case "categories" -> readCatalogCategories(jr);
			case "leaves" -> readCatalogLeaves(jr);
			default -> jr.skipValue();
			}
		}
		jr.endObject();
	}

	private void readCatalogCategories(JsonReader jr) throws IOException {
		if (jr.peek() != JsonToken.BEGIN_ARRAY) {
			jr.skipValue();
			return;
		}
		jr.beginArray();
		while (jr.hasNext()) {
			if (jr.peek() != JsonToken.BEGIN_OBJECT) {
				jr.skipValue();
				continue;
			}
			String scope = null, label = null;
			List<String> leafIds = new ArrayList<>();
			jr.beginObject();
			while (jr.hasNext()) {
				switch (jr.nextName()) {
				case "scope" -> scope = jr.nextString();
				case "label" -> label = jr.nextString();
				case "leafIds" -> readStringArray(jr, leafIds);
				default -> jr.skipValue();
				}
			}
			jr.endObject();
			if (scope != null && label != null && !label.isBlank() && !leafIds.isEmpty()) {
				exportedCategories.add(new CatalogCategory(scope, label, List.copyOf(leafIds)));
			}
		}
		jr.endArray();
	}

	private void readCatalogLeaves(JsonReader jr) throws IOException {
		if (jr.peek() != JsonToken.BEGIN_ARRAY) {
			jr.skipValue();
			return;
		}
		jr.beginArray();
		while (jr.hasNext()) {
			if (jr.peek() != JsonToken.BEGIN_OBJECT) {
				jr.skipValue();
				continue;
			}
			String id = null, label = null;
			jr.beginObject();
			while (jr.hasNext()) {
				switch (jr.nextName()) {
				case "id" -> id = jr.nextString();
				case "label" -> label = jr.nextString();
				default -> jr.skipValue();
				}
			}
			jr.endObject();
			if (id != null && label != null && !label.isBlank()) {
				exportedLabels.put(id, label);
			}
		}
		jr.endArray();
	}

	private static BiomeGrid readGrid(JsonReader jr, LoadReporter reporter) throws IOException {
		if (jr.peek() != JsonToken.BEGIN_OBJECT) {
			jr.skipValue();
			return null;
		}
		jr.beginObject();
		int minX = 0, minZ = 0, maxX = 0, maxZ = 0, step = 64;
		List<String> ids = new ArrayList<>();
		List<int[]> rows = new ArrayList<>();
		int columns = 0;
		while (jr.hasNext()) {
			String name = jr.nextName();
			switch (name) {
			case "bounds" -> {
				jr.beginObject();
				while (jr.hasNext()) {
					String bn = jr.nextName();
					switch (bn) {
					case "minX" -> minX = jr.nextInt();
					case "minZ" -> minZ = jr.nextInt();
					case "maxX" -> maxX = jr.nextInt();
					case "maxZ" -> maxZ = jr.nextInt();
					default -> jr.skipValue();
					}
				}
				jr.endObject();
			}
			case "step" -> step = jr.nextInt();
			case "ids" -> readStringArray(jr, ids);
			case "rows" -> rows = readRows(jr, reporter);
			case "surfaces" -> jr.skipValue(); // 暂不驻留（查询不需要），保持内存最小
			default -> jr.skipValue();
			}
		}
		jr.endObject();
		if (rows.isEmpty()) {
			return null;
		}
		columns = (maxX - minX) / Math.max(1, step) + 1;
		return new BiomeGrid(minX, minZ, maxX, maxZ, step, ids, rows, columns);
	}

	private static void readStringArray(JsonReader jr, List<String> out) throws IOException {
		jr.beginArray();
		while (jr.hasNext()) {
			out.add(jr.nextString());
		}
		jr.endArray();
	}

	private static List<int[]> readRows(JsonReader jr, LoadReporter reporter) throws IOException {
		List<int[]> out = new ArrayList<>();
		jr.beginArray();
		while (jr.hasNext()) {
			if (jr.peek() != JsonToken.BEGIN_ARRAY) {
				jr.skipValue();
				continue;
			}
			jr.beginArray();
			int[] runs = new int[0];
			int n = 0;
			while (jr.hasNext()) {
				int v = jr.nextInt();
				if (n == runs.length) {
					int[] grown = new int[Math.max(8, runs.length * 2)];
					System.arraycopy(runs, 0, grown, 0, n);
					runs = grown;
				}
				runs[n++] = v;
			}
			jr.endArray();
			if (n != runs.length) {
				int[] trimmed = new int[n];
				System.arraycopy(runs, 0, trimmed, 0, n);
				runs = trimmed;
			}
			out.add(runs);
            reporter.biomeRows++;
            if ((reporter.biomeRows & 255) == 0) reporter.report(LoadStage.BIOMES, reporter.biomeRows);
		}
		jr.endArray();
		return out;
	}

	public List<StructRec> allStructures() {
		return all;
	}

	/**
	 * 以 (px,pz) 为圆心、radius 为半径的圆所在的格子里,结构在 {@link #allStructures()} 里的下标,升序。
	 * 圆内的结构一定都在里面(格子里的全给),调用方照旧按距离筛一遍,结果与全表扫描逐项相同。
	 *
	 * <p>世界索引有七十多万条结构,F4 实时扫描每 5 拍在主线程线性过一遍全表太浪费。网格第一次用到时
	 * 在后台线程里建(几十毫秒,不占主线程):还没建好、或建不出来、或范围大到格子数离谱时返回 {@code null}，
	 * 调用方照旧全表扫描。
	 */
	public int[] structureIndicesNear(double px, double pz, double radius) {
		StructureGrid grid = structureGrid;
		if (grid != null) return grid.near(px, pz, radius);
		if (structureGridStarted.compareAndSet(false, true)) {
			Thread builder = new Thread(() -> {
				try {
					structureGrid = new StructureGrid(all);
				} catch (Throwable failure) {
					// 建不出来就一直是全表扫描:不重试,也不让扫描受影响
					System.err.println("[Oleda][worldgen] 结构网格建不出来,实时扫描照旧全表: "
							+ failure.getClass().getSimpleName());
				}
			}, "Oleda-structure-grid");
			builder.setDaemon(true);
			builder.start();
		}
		return null;
	}

	/** 均匀网格:格子 → 该格里的结构在 all 里的下标(每格内部按下标升序)。 */
	private static final class StructureGrid {
		/** 格子边长。扫描半径 2048 时圆盖住 25 到 36 个格子。 */
		private static final int CELL = 1024;
		/** 圆盖住的格子数超过这个数就不查网格(调用方全表扫),免得异常大的半径把循环撑爆。 */
		private static final int MAX_CELLS = 4096;
		private final java.util.HashMap<Long, int[]> cells = new java.util.HashMap<>();

		StructureGrid(List<StructRec> all) {
			// 第一遍数每格有几条(数组里只放计数),第二遍按计数重开数组并填下标。
			long[] keys = new long[all.size()];
			for (int i = 0; i < keys.length; i++) {
				keys[i] = cellKey(Math.floorDiv(all.get(i).x(), CELL), Math.floorDiv(all.get(i).z(), CELL));
				int[] count = cells.get(keys[i]);
				if (count == null) cells.put(keys[i], count = new int[1]);
				count[0]++;
			}
			for (java.util.Map.Entry<Long, int[]> entry : cells.entrySet()) {
				int[] slots = new int[entry.getValue()[0] + 1];
				slots[0] = 1;                       // [0] 是写入游标,下标从 1 起放
				entry.setValue(slots);
			}
			for (int i = 0; i < keys.length; i++) {
				int[] cell = cells.get(keys[i]);
				cell[cell[0]++] = i;
			}
		}

		private static long cellKey(int cellX, int cellZ) {
			return ((long) cellX << 32) | (cellZ & 0xFFFFFFFFL);
		}

		/** 圆所在格子里全部结构的下标,升序;格子数超过 {@link #MAX_CELLS} 返回 null。 */
		int[] near(double px, double pz, double radius) {
			int minX = (int) Math.floor((px - radius) / CELL), maxX = (int) Math.floor((px + radius) / CELL);
			int minZ = (int) Math.floor((pz - radius) / CELL), maxZ = (int) Math.floor((pz + radius) / CELL);
			long across = (long) maxX - minX + 1, down = (long) maxZ - minZ + 1;
			if (across * down > MAX_CELLS) return null;
			int total = 0;
			for (int cx = minX; cx <= maxX; cx++) {
				for (int cz = minZ; cz <= maxZ; cz++) {
					int[] cell = cells.get(cellKey(cx, cz));
					if (cell != null) total += cell.length - 1;
				}
			}
			int[] out = new int[total];
			int at = 0;
			for (int cx = minX; cx <= maxX; cx++) {
				for (int cz = minZ; cz <= maxZ; cz++) {
					int[] cell = cells.get(cellKey(cx, cz));
					if (cell == null) continue;
					System.arraycopy(cell, 1, out, at, cell.length - 1);
					at += cell.length - 1;
				}
			}
			java.util.Arrays.sort(out);
			return out;
		}
	}

	public List<StructRec> structuresOfSet(String set) {
		return bySet.getOrDefault(set, List.of());
	}

	/** 指定结构变种（例如 minecraft:village_desert）的所有记录。 */
	public List<StructRec> structuresOfId(String id) {
		return byId.getOrDefault(id, List.of());
	}

	/** 一个结构集内实际存在的具体结构 ID，按索引出现顺序去重。 */
	public List<String> childIdsOfSet(String set) {
		LinkedHashSet<String> ids = childIdsBySet.get(set);
		return ids == null ? List.of() : List.copyOf(ids);
	}

	public List<String> allSets() {
		return new ArrayList<>(bySet.keySet());
	}

	public List<CatalogCategory> exportedStructureCategories() {
		return exportedCategories.stream().filter(category -> "结构".equals(category.scope())).toList();
	}

	public List<CatalogCategory> exportedBiomeCategories() {
		return exportedCategories.stream().filter(category -> "群系".equals(category.scope())).toList();
	}

	public Map<String, String> exportedLabels() {
		return Map.copyOf(exportedLabels);
	}

	public int countOfSet(String set) {
		List<StructRec> list = bySet.get(set);
		return list == null ? 0 : list.size();
	}

	public int totalStructures() {
		return all.size();
	}

	public List<String> allBiomeIds() {
		LinkedHashSet<String> ids = new LinkedHashSet<>();
		if (inner != null) ids.addAll(inner.ids);
		if (outer != null) ids.addAll(outer.ids);
		if (nether != null) ids.addAll(nether.ids);
		return List.copyOf(ids);
	}

	/** 群系查询：内圈/外圈按坐标路由；地狱走 nether 网格（若有）。 */
	public String biomeAt(int x, int z) {
		int ax = Math.abs(x), az = Math.abs(z);
		if (ax <= INNER_LIMIT && az <= INNER_LIMIT && inner != null) {
			return inner.biomeNameAt(x, z);
		}
		if (ax <= OUTER_LIMIT && az <= OUTER_LIMIT && outer != null) {
			return outer.biomeNameAt(x, z);
		}
		return null;
	}

	public String netherBiomeAt(int x, int z) {
		return nether == null ? null : nether.biomeNameAt(x, z);
	}

	public BiomeRec nearestBiome(String id, int x, int z, boolean inNether) {
		return nearestBiome(List.of(id), x, z, inNether);
	}

	public BiomeRec nearestBiome(List<String> ids, int x, int z, boolean inNether) {
        return nearestBiome(ids, x, z, inNether, () -> false);
    }

    public BiomeRec nearestBiome(List<String> ids, int x, int z, boolean inNether,
                                  java.util.function.BooleanSupplier cancelled) {
        List<BiomeRec> nearest = nearestBiomes(ids, x, z, inNether, 1, cancelled);
        return nearest.isEmpty() ? null : nearest.getFirst();
	}

	List<BiomeRec> nearestBiomes(List<String> ids, int x, int z, boolean inNether, int limit) {
        return nearestBiomes(ids,x,z,inNether,limit,() -> false);
    }

    private List<BiomeRec> nearestBiomes(List<String> ids, int x, int z, boolean inNether, int limit,
                                         java.util.function.BooleanSupplier cancelled) {
        if (limit <= 0) return List.of();
        if (inNether) return nether == null ? List.of() : nether.nearest(ids, x, z, false, limit, cancelled);
		List<BiomeRec> candidates = new ArrayList<>();
		if (inner != null) candidates.addAll(inner.nearest(ids, x, z, false, limit, cancelled));
		if (outer != null) candidates.addAll(outer.nearest(ids, x, z, true, limit, cancelled));
		return candidates.stream().sorted(biomeOrder(x, z)).limit(limit).toList();
	}

	private static Comparator<BiomeRec> biomeOrder(int originX, int originZ) {
		return Comparator.comparingLong((BiomeRec hit) -> squaredDistance(hit, originX, originZ))
				.thenComparingInt(BiomeRec::x)
				.thenComparingInt(BiomeRec::z)
				.thenComparing(BiomeRec::id);
	}

	private static long squaredDistance(BiomeRec biome, int x, int z) {
		long dx = (long) biome.x() - x;
		long dz = (long) biome.z() - z;
		return dx * dx + dz * dz;
	}
}

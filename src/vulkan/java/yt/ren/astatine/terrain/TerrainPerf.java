package yt.ren.astatine.terrain;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.cheatbreaker.client.CheatBreaker;
import com.cheatbreaker.client.event.BlockIntEvent;
import com.cheatbreaker.client.event.Event;
import com.cheatbreaker.client.event.EventBus;

import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.init.Blocks;

/**
 * 临时性能探针 —— chunk update 慢在哪。只读计数，不改任何调度/渲染逻辑。
 *
 * <p>三块：
 * <ul>
 *   <li>A：{@code BlockIntEvent} 派发成本。{@link net.minecraft.client.renderer.RenderBlocks}
 *       每方块一次 {@code handleEvent}，这里数总次数，并在进入世界后跑一次 100k 次微基准量单次耗时。</li>
 *   <li>B：派发速率。每帧记录 {@code budgetNanos / buildNanos / affordable / wanted / count}，
 *       以及 {@code terrainSchedule} / {@code capture} / {@code upload} 自身的纳秒开销。</li>
 *   <li>C：优先级。记录每个被派发 section 相对相机 section 的环距离，看前 N 个建的是不是最近的。</li>
 * </ul>
 *
 * <p>全部输出走 {@code [perf]} 前缀，方便从 perf.log 里 grep。
 */
public final class TerrainPerf {
	/** 整套地形性能统计的输出开关：{@code -Dastatine.trace=true} 打开。默认关，否则日志会被 [perf] 淹掉。 */
	private static final boolean ENABLED = Boolean.getBoolean("astatine.trace");
	/** 每多少帧（而不是秒）吐一行；60 ≈ 1 秒。 */
	private static final int WINDOW_FRAMES = 60;
	/** 前多少个 section 参与"建造顺序 vs 相机距离"的统计。 */
	private static final int ORDER_SAMPLES = 4096;
	/** 环距离分桶：0..9 单独一档，之后按区间。 */
	private static final int[] RING_EDGES = {0, 1, 2, 3, 4, 5, 6, 8, 10, 16, 24, 32, 64};

	private static final long START = System.nanoTime();

	// ---------------- A ----------------
	/** RenderBlocks 里累计派发次数（读 {@link RenderBlocks#blockIntEventCount} 的差值）。 */
	private static long lastBlockIntCount;
	private static long totalBlockIntCount;
	private static boolean benchDone;

	// ---------------- B：当前窗口 ----------------
	private static long winFrames;
	private static long winBudgetSum;
	private static long winBuildSum;      // TerrainRenderer.buildNanos 的指数均值快照
	private static long winFrameNanosSum; // TerrainRenderer.frameNanos 的指数均值快照
	private static long winAffordable;
	private static long winWanted;
	private static long winCount;
	private static long winScheduleNanos;
	private static long winCaptureNanos;
	private static long winJniNanos;
	private static long winCaptureCalls;
	private static long winAirNanos;
	private static long winAirJniNanos;
	private static long winAirCalls;
	private static long winSolidNanos;
	private static long winSolidJniNanos;
	private static long winSolidCalls;
	private static long winNonAirBlocks;
	private static long winUploadNanos;
	private static long winVisible;

	// ---------------- B：整段累计 ----------------
	private static long totFrames;
	private static long totCount;
	private static long totScheduleNanos;
	private static long totCaptureNanos;
	private static long totJniNanos;
	private static long totCaptureCalls;
	private static long totAirNanos;
	private static long totAirJniNanos;
	private static long totAirCalls;
	private static long totSolidNanos;
	private static long totSolidJniNanos;
	private static long totSolidCalls;
	private static long totNonAirBlocks;
	private static long totUploadNanos;
	private static long totBudgetSum;
	private static long totBuildSum;
	private static long totAffordable;
	private static long totWanted;
	private static long totFrameNanosSum;

	// ---------------- C ----------------
	private static final int[] rings = new int[RING_EDGES.length];
	private static final int[] order = new int[ORDER_SAMPLES];
	private static int orderCount;
	private static int camSx;
	private static int camSy;
	private static int camSz;
	private static boolean camKnown;
	/** 第一帧建 section 的时刻，用于算"建完 X 个用了多久"。 */
	private static long firstBuildNanos;
	private static long builtTotal;
	private static int windows;

	// ---------------- C：urgent / 空判断 ----------------
	private static long urgentDispatched;
	private static long emptyChecked;
	private static long emptyAgree;
	private static long storageNullCount;
	private static long winSkipped;
	private static long totSkipped;

	private TerrainPerf() {
	}

	public static void camera(double x, double y, double z) {
		camSx = floorDiv(floorToInt(x), 16);
		camSy = floorDiv(floorToInt(y), 16);
		camSz = floorDiv(floorToInt(z), 16);
		camKnown = true;
	}

	/** 每帧一次，在 {@code Native.terrainSchedule} 之后、构建开始之前调用。 */
	public static void frame(long budget, double buildNanosAvg, double frameNanosAvg,
							 int affordable, int wanted, int count, long scheduleNanos, int visible) {
		winFrames++;
		winBudgetSum += budget;
		winBuildSum += (long) buildNanosAvg;
		winFrameNanosSum += (long) frameNanosAvg;
		winAffordable += affordable;
		winWanted += wanted;
		winCount += count;
		winScheduleNanos += scheduleNanos;
		winVisible += visible;

		totFrames++;
		totBudgetSum += budget;
		totBuildSum += (long) buildNanosAvg;
		totAffordable += affordable;
		totWanted += wanted;
		totCount += count;
		totScheduleNanos += scheduleNanos;
		totFrameNanosSum += (long) frameNanosAvg;

		totalBlockIntCount += RenderBlocks.blockIntEventCount - lastBlockIntCount;
		lastBlockIntCount = RenderBlocks.blockIntEventCount;

		if (winFrames >= WINDOW_FRAMES) {
			flushWindow();
		}
	}

	public static void capture(long runNanos, long jniNanos, boolean air, int nonAirBlocks) {
		winCaptureNanos += runNanos;
		winJniNanos += jniNanos;
		winCaptureCalls++;
		totCaptureNanos += runNanos;
		totJniNanos += jniNanos;
		totCaptureCalls++;
		if (air) {
			winAirNanos += runNanos;
			winAirJniNanos += jniNanos;
			winAirCalls++;
			totAirNanos += runNanos;
			totAirJniNanos += jniNanos;
			totAirCalls++;
		} else {
			winSolidNanos += runNanos;
			winSolidJniNanos += jniNanos;
			winSolidCalls++;
			totSolidNanos += runNanos;
			totSolidJniNanos += jniNanos;
			totSolidCalls++;
		}
		winNonAirBlocks += nonAirBlocks;
		totNonAirBlocks += nonAirBlocks;
	}

	/** 一个 section 真正开建（successful capture）时调用。 */
	public static void built(int x, int y, int z) {
		if (firstBuildNanos == 0L) {
			firstBuildNanos = System.nanoTime();
		}
		builtTotal++;
		if (!camKnown) {
			return;
		}
		int dx = Math.abs(x - camSx);
		int dz = Math.abs(z - camSz);
		int dy = Math.abs(y - camSy);
		int ring = Math.max(Math.max(dx, dz), dy);
		int bucket = bucketOf(ring);
		rings[bucket]++;
		if (orderCount < ORDER_SAMPLES) {
			order[orderCount++] = ring;
		}
	}

	public static void upload(long nanos) {
		winUploadNanos += nanos;
		totUploadNanos += nanos;
	}

	/** native 派发的 section 里 urgent 标志为真的次数（TerrarianRenderer 的 urgent 分支入口）。 */
	public static void urgent(boolean now) {
		if (now) {
			urgentDispatched++;
		}
	}

	/** 走了快路径（O(1) 判空 + terrainSkipEmpty）的 section 数。 */
	public static void skipped() {
		winSkipped++;
		totSkipped++;
	}

	/**
	 * 验证「chunk 的 {@code ExtendedBlockStorage[y] == null}」能否代替整趟 4096 次 getBlock 判空。
	 *
	 * @param storageNull O(1) 判断：该 section 在 chunk 里的存储数组为空
	 * @param actuallyAir capture 实测扫完发现非空气方块为 0
	 */
	public static void emptyCheck(boolean storageNull, boolean actuallyAir) {
		emptyChecked++;
		if (storageNull) {
			storageNullCount++;
		}
		if (storageNull == actuallyAir) {
			emptyAgree++;
		}
	}

	private static int bucketOf(int ring) {
		for (int i = RING_EDGES.length - 1; i >= 0; i--) {
			if (ring >= RING_EDGES[i]) {
				return i;
			}
		}
		return 0;
	}

	private static void flushWindow() {
		long ms = (System.nanoTime() - START) / 1_000_000L;
		double frames = winFrames;
		if (ENABLED) System.out.println("[perf] t=" + (ms / 1000.0) + "s"
			+ " budget=" + fmt(winBudgetSum / frames / 1e6) + "ms"
			+ " frame=" + fmt(winFrameNanosSum / frames / 1e6) + "ms"
			+ " buildNanos=" + fmt(winBuildSum / frames / 1e6) + "ms"
			+ " affordable=" + fmt((double) winAffordable / frames)
			+ " wanted=" + fmt((double) winWanted / frames)
			+ " count=" + fmt((double) winCount / frames)
			+ " schedCall=" + fmt(winScheduleNanos / frames / 1e3) + "us"
			+ " upload=" + fmt(winUploadNanos / frames / 1e3) + "us"
			+ " cap=" + (winCaptureCalls == 0 ? "n/a" : fmt(winCaptureNanos / winCaptureCalls / 1e6) + "ms")
			+ " jni=" + (winCaptureCalls == 0 ? "n/a" : fmt(winJniNanos / winCaptureCalls / 1e3) + "us")
			+ " air=" + (winAirCalls == 0 ? "n/a" : fmt(winAirNanos / winAirCalls / 1e6) + "ms/" + winAirCalls)
			+ " solid=" + (winSolidCalls == 0 ? "n/a" : fmt(winSolidNanos / winSolidCalls / 1e6) + "ms/" + winSolidCalls)
			+ " nonAir=" + fmt((double) winNonAirBlocks / Math.max(1, winCaptureCalls))
			+ " visible=" + fmt((double) winVisible / frames)
			+ " skip=" + fmt((double) winSkipped / frames)
			+ " evt=" + totalBlockIntCount
			+ " fps=" + fmt(1e9 / (winFrameNanosSum / frames)));
		if (ENABLED) System.out.println("[perf]   " + TerrainRenderer.debug());

		winFrames = 0;
		winBudgetSum = 0;
		winBuildSum = 0;
		winFrameNanosSum = 0;
		winAffordable = 0;
		winWanted = 0;
		winCount = 0;
		winScheduleNanos = 0;
		winCaptureNanos = 0;
		winJniNanos = 0;
		winCaptureCalls = 0;
		winAirNanos = 0;
		winAirJniNanos = 0;
		winAirCalls = 0;
		winSolidNanos = 0;
		winSolidJniNanos = 0;
		winSolidCalls = 0;
		winNonAirBlocks = 0;
		winUploadNanos = 0;
		winVisible = 0;
		winSkipped = 0;

		// 周期性 summary 只在排障时打：默认关，否则每 10 个窗口就是三十多行 [perf]，把正常日志淹掉。
		if (ENABLED && ++windows % 10 == 0) {
			summary();
		}
	}

	/** 一次性微基准：{@code BlockIntEvent} 分配 + EventBus 派发。 */
	public static void benchEventBus(EventBus bus) {
		if (!ENABLED || benchDone) {
			return;
		}
		benchDone = true;

		Block block = Blocks.stone;
		StringBuilder chain = new StringBuilder();
		for (Class<?> c = BlockIntEvent.class; c != null && c != Event.class; c = c.getSuperclass()) {
			CopyOnWriteArrayList<Consumer> list = bus.listeners.get(c);
			chain.append(c.getSimpleName()).append('=').append(list == null ? 0 : list.size()).append(' ');
		}
		System.out.println("[perf] === EventBus bench ===");
		System.out.println("[perf] BlockIntEvent 类链监听者: " + chain);
		System.out.println("[perf] listeners 表总条目=" + bus.listeners.size()
			+ " hasListeners=" + bus.hasListeners(BlockIntEvent.class));

		final int n = 100_000;
		BlockIntEvent reuse = new BlockIntEvent(block, 0, 0, 0);

		// 预热
		for (int i = 0; i < 30_000; i++) {
			bus.handleEvent(new BlockIntEvent(block, i, i, i));
			if (bus.hasListeners(BlockIntEvent.class)) {
				reuse.setCancelled(false);
			}
		}

		// 1) 空循环基线
		long t0 = System.nanoTime();
		int sink = 0;
		for (int i = 0; i < n; i++) {
			sink += i;
		}
		long baseNanos = System.nanoTime() - t0;
		sinkField = sink;

		// 2) 只 new，不派发
		t0 = System.nanoTime();
		for (int i = 0; i < n; i++) {
			sinkField += new BlockIntEvent(block, i, i, i).intValue1;
		}
		long allocNanos = System.nanoTime() - t0;

		// 3) 只 handleEvent（复用同一个对象，无分配）
		t0 = System.nanoTime();
		for (int i = 0; i < n; i++) {
			bus.handleEvent(reuse);
		}
		long handleNanos = System.nanoTime() - t0;

		// 4) new + handleEvent（= RenderBlocks 实际做的事）
		t0 = System.nanoTime();
		for (int i = 0; i < n; i++) {
			bus.handleEvent(new BlockIntEvent(block, i, i, i));
		}
		long fullNanos = System.nanoTime() - t0;

		// 5) hasListeners 快速路径的成本（= 建议的修法）
		t0 = System.nanoTime();
		int hits = 0;
		for (int i = 0; i < n; i++) {
			if (bus.hasListeners(BlockIntEvent.class)) {
				hits++;
			}
		}
		long guardNanos = System.nanoTime() - t0;
		sinkField += hits;

		report("空循环基线           ", baseNanos, n);
		report("new BlockIntEvent    ", allocNanos - baseNanos, n);
		report("handleEvent(复用对象)", handleNanos - baseNanos, n);
		report("new + handleEvent    ", fullNanos - baseNanos, n);
		report("hasListeners(守卫)   ", guardNanos - baseNanos, n);
		benchFullNanos = Math.max(1L, (fullNanos - baseNanos) / n);
		System.out.println("[perf] === EventBus bench end ===");
	}

	private static long sinkField;

	private static void report(String label, long nanos, int n) {
		System.out.println("[perf] " + label + " " + fmt((double) nanos / n) + " ns/次  (总 "
			+ fmt(nanos / 1e6) + " ms / " + n + ")");
	}

	private static int floorToInt(double v) {
		int i = (int) v;
		return v < i ? i - 1 : i;
	}

	private static int floorDiv(int a, int b) {
		int q = a / b;
		if ((a ^ b) < 0 && q * b != a) {
			q--;
		}
		return q;
	}

	public static String fmt(double v) {
		// 两位小数、不带科学计数法
		long scaled = Math.round(v * 100.0);
		return (scaled / 100) + "." + String.format("%02d", Math.abs(scaled % 100));
	}

	/** 收尾总结：所有平均值 + 优先级分布 + 推算。 */
	public static void summary() {
		if (totFrames == 0) {
			return;
		}
		double f = totFrames;
		System.out.println("[perf] ======== SUMMARY ========");
		System.out.println("[perf] 帧数=" + totFrames + " 运行=" + fmt((System.nanoTime() - START) / 1e9) + "s");
		System.out.println("[perf] frameNanos=" + fmt(avgFrame()) + "ms budget=" + fmt(totBudgetSum / f / 1e6) + "ms"
			+ " buildNanos=" + fmt(totBuildSum / f / 1e6) + "ms");
		System.out.println("[perf] affordable=" + fmt(totAffordable / f) + " wanted=" + fmt(totWanted / f)
			+ " count=" + fmt(totCount / f) + " → 实际派发率=" + fmt(totCount / ((System.nanoTime() - START) / 1e9)) + "/s"
			+ " → 真实 capture 率=" + fmt(totCaptureCalls / ((System.nanoTime() - START) / 1e9)) + "/s");
		System.out.println("[perf] terrainSchedule=" + fmt(totScheduleNanos / f / 1e3) + "us/帧"
			+ " upload=" + fmt(totUploadNanos / f / 1e3) + "us/帧");
		System.out.println("[perf] capture(run)=" + (totCaptureCalls == 0 ? "n/a" : fmt(totCaptureNanos / totCaptureCalls / 1e6) + "ms × " + totCaptureCalls)
			+ " air=" + (totAirCalls == 0 ? "n/a" : fmt(totAirNanos / totAirCalls / 1e6) + "ms × " + totAirCalls)
			+ " solid=" + (totSolidCalls == 0 ? "n/a" : fmt(totSolidNanos / totSolidCalls / 1e6) + "ms × " + totSolidCalls));
		System.out.println("[perf] terrainBuildCaptured(JNI+mesh)="
			+ (totCaptureCalls == 0 ? "n/a" : fmt(totJniNanos / totCaptureCalls / 1e3) + "us × " + totCaptureCalls)
			+ " air=" + (totAirCalls == 0 ? "n/a" : fmt(totAirJniNanos / totAirCalls / 1e3) + "us")
			+ " solid=" + (totSolidCalls == 0 ? "n/a" : fmt(totSolidJniNanos / totSolidCalls / 1e3) + "us"));
		System.out.println("[perf] 平均非空气方块=" + fmt((double) totNonAirBlocks / Math.max(1, totCaptureCalls))
			+ "  平均 capture 里 evt/section=" + fmt((double) totalBlockIntCount / Math.max(1, totCaptureCalls)));
		System.out.println("[perf] BlockIntEvent 总派发=" + totalBlockIntCount
			+ "  累计派发耗时≈" + fmt(totalBlockIntCount * benchFullNanos / 1e9) + "s");
		System.out.println("[perf] 已建 section=" + builtTotal
			+ (firstBuildNanos == 0L ? "" : "  建完耗时=" + fmt((System.nanoTime() - firstBuildNanos) / 1e9) + "s"));
		System.out.println("[perf] 环距离分布(已建):" + ringReport());
		System.out.println("[perf] 前 " + orderCount + " 个的环距离: 中位=" + medianRing()
			+ " 均值=" + fmt(meanRing()) + " ≤2 占=" + pctOrder(2) + "% ≤4 占=" + pctOrder(4) + "%");
		System.out.println("[perf] urgent 派发次数=" + urgentDispatched + " (0 = native 的 urgent 分支从未触发)");
		System.out.println("[perf] 快路径跳过=" + totSkipped + " 次 capture（O(1) 判空 + terrainSkipEmpty），"
			+ "占比=" + fmt(100.0 * totSkipped / Math.max(1L, totSkipped + totCaptureCalls)) + "%");
		System.out.println("[perf] 真实 capture=" + totCaptureCalls + " 次（改造前同场景约 50 万次，其中 95.9% 是空气）");
		System.out.println("[perf] ======== SUMMARY END ========");
	}

	private static double avgFrame() {
		return totFrames == 0 ? 0.0 : totFrameNanosSum / (double) totFrames / 1e6;
	}

	private static long benchFullNanos = 25L;

	public static void benchFull(long ns) {
		benchFullNanos = ns;
	}

	private static String ringReport() {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < RING_EDGES.length; i++) {
			if (rings[i] == 0) {
				continue;
			}
			sb.append(' ').append(RING_EDGES[i]).append(i == RING_EDGES.length - 1 ? "+" : "").append('=').append(rings[i]);
		}
		return sb.toString();
	}

	private static int medianRing() {
		if (orderCount == 0) {
			return -1;
		}
		int[] copy = new int[orderCount];
		System.arraycopy(order, 0, copy, 0, orderCount);
		java.util.Arrays.sort(copy);
		return copy[orderCount / 2];
	}

	private static double meanRing() {
		if (orderCount == 0) {
			return -1;
		}
		long sum = 0;
		for (int i = 0; i < orderCount; i++) {
			sum += order[i];
		}
		return (double) sum / orderCount;
	}

	private static String pctOrder(int max) {
		if (orderCount == 0) {
			return "n/a";
		}
		int hits = 0;
		for (int i = 0; i < orderCount; i++) {
			if (order[i] <= max) {
				hits++;
			}
		}
		return fmt(100.0 * hits / orderCount);
	}

	/** 供外部读：累计派发次数。 */
	public static long totalBlockInt() {
		return totalBlockIntCount;
	}
}

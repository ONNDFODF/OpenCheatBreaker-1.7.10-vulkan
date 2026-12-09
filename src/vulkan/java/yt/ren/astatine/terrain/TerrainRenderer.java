package yt.ren.astatine.terrain;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.terrain.async.TerrainWorkers;

/**
 * 1.7.10 地形渲染的 Java 侧调度器 —— 照 luka-vulkan 的 {@code TerrainRenderer.kt} 移植，本分支先做同步版本：
 * 顶点构建全部在游戏线程上做（{@link SectionCapture}），异步 mesher、greedy meshing、CTM、活塞幽灵等后续再补。
 *
 * <p>分工：<b>native</b> 负责区块存储、视锥/遮挡剔除、半透明排序、以及所有 Vulkan 绘制；
 * <b>Java</b> 只负责"按 native 给的清单把方块几何抓出来"。
 *
 * <p>和 vanilla 的接线在 {@code RenderGlobal}：
 * <ul>
 *   <li>{@code loadRenderers}      → {@link #reload}</li>
 *   <li>{@code sortAndRender}      → {@link #setup} + {@link #drawOpaqueLayers}/{@link #drawTranslucent}</li>
 *   <li>{@code markBlockRangeForRenderUpdate} → {@link #markDirty}</li>
 * </ul>
 */
public final class TerrainRenderer {
	public static final int LAYER_SOLID = 0;
	public static final int LAYER_CUTOUT = 1;
	public static final int LAYER_TRANSLUCENT = 3;

	private static final long UPLOAD_BUDGET = 24L << 20;
	private static final double BUDGET_SHARE = 0.25;
	private static final long MIN_BUDGET_NANOS = 500_000L;
	private static final long MAX_BUDGET_NANOS = 6_000_000L;
	private static final int SCHEDULE_ENTRIES = 256;
	/**
	 * 空 section 快路径每帧最多处理多少条。
	 * <p>
	 * 它不吃 {@link #budgetNanos()}、也不进 {@code buildNanos} 统计，所以配额可以给得比 {@code affordable} 大得多。
	 * 视距 32 的 67600 个 section 里 ~95% 是全空气，按 480fps 算 192 条/帧 ≈ 9 万/秒，全队列 ~0.7 秒扫完；
	 * 原本 11 条/帧要 12 秒。再大就会把每帧的 JNI 开销推上去而收益递减。
	 */
	private static final int FAST_ENTRIES = 64;
	/** 每帧最多派发多少条（快 + 慢混在一起，由 {@link #FAST_ENTRIES} 封顶）。 */
	private static final int DISPATCH_ENTRIES = Math.max(4, Integer.getInteger("astatine.terrain.entries", FAST_ENTRIES));
	/**
	 * 掉帧时把每帧派发量自动收敛到 1/8：
	 * 一帧超过 33ms（<30fps）说明这一帧已经吃满了，再灌 64 个 section 会把单帧推到几百 ms，
	 * 而 Minecraft.debugFPS 每秒清零重计 —— 单帧跨过 1 秒就会显示成 "0 fps"。收敛后区块出现慢一点，但不会再有长周期卡顿。
	 */
	private static final int DISPATCH_ENTRIES_SLOW = Math.max(4, DISPATCH_ENTRIES / 8);
	/**
	 * 空气短路总开关，默认开。跑 A/B 对比时用 {@code -Dastatine.terrain.airskip=false} 关掉，
	 * 就能在同一份二进制上量「改造前」和「改造后」。
	 */
	private static final boolean AIR_SKIP = !"false".equalsIgnoreCase(System.getProperty("astatine.terrain.airskip", "true"));
	private static final int TRANSLUCENT_SORTS = 15;

	/** native 回填待建清单的缓冲区：每条 5 个 int（x, y, z, version, urgent）。 */
	private static final long scheduled = Memory.allocate(SCHEDULE_ENTRIES * 5 * 4L);

	private static boolean tablesReady;
	private static World world;
	private static long lastFrameNanos;
	private static double frameNanos = 4_000_000.0;
	private static double buildNanos = 2_000_000.0;
	private static int frame;
	private static final long STALL_NANOS = 50_000_000L;
	/** 上一帧派发/跳过的 section 数（[stall] 用）。 */
	private static int lastScheduled;
	private static int lastSkipped;
	/** 上一帧交给 worker 的 section 数（[stall] 用）。 */
	private static int lastAsync;
	/**
	 * worker 建挂了的 section 回游戏线程重建。
	 * <p>
	 * 做成静态常量而不是每帧 new 一个匿名类：{@code scheduleAsync} 每帧都调 {@code retryFailed}。
	 */
	private static final TerrainWorkers.Retry RETRY = new TerrainWorkers.Retry() {
		@Override
		public void build(int x, int y, int z, int version) {
			buildSection(x, y, z, version, false);
		}
	};
	/** 相机所在 section（派发阶段判「近」用，避免在 capture 里重复算）。 */
	private static int cameraSectionX;
	private static int cameraSectionY;
	private static int cameraSectionZ;

	private TerrainRenderer() {
	}

	private static long budgetNanos() {
		long budget = (long) (frameNanos * BUDGET_SHARE);
		if (budget < MIN_BUDGET_NANOS) return MIN_BUDGET_NANOS;
		if (budget > MAX_BUDGET_NANOS) return MAX_BUDGET_NANOS;
		return budget;
	}

	/** 区块坐标 → native 用的 64 位 key（22 位 x、22 位 z、4 位 y）。 */
	public static long key(int x, int y, int z) {
		return ((long) (x & 0x3FFFFF) << 26) | ((long) (z & 0x3FFFFF) << 4) | (long) (y & 15);
	}

	/** 视野距离/世界变化时重建：发一张空方块表、配置 native、清空队列。 */
	public static void reload(World newWorld, int viewDistance) {
		world = newWorld;
		if (!tablesReady) {
			sendTables();
			tablesReady = true;
		}
		// 先把 worker 停下来（等正在跑的那几个建完、丢掉队列），再让 native 清地形：
		// 否则 worker 可能一边往一个已经 resize 过的 sections 数组里送结果。
		TerrainWorkers.reset();
		Native.terrainConfigure(viewDistance);
	}

	/**
	 * 1.7.10 没有 block model 可烘焙，每个网格都是 captured 几何，所以 native 的模型表给一张全空的就够；
	 * 它只用来决定哪些方块要画。
	 */
	private static void sendTables() {
		long blocks = Memory.allocate(65536 * 16L);
		long models = Memory.allocate(4L);
		long sprites = Memory.allocate(16 * 4L);
		try {
			Memory.fill(blocks, 65536 * 16L, (byte) 0);
			Memory.putInt(models, 0);
			Memory.fill(sprites, 16 * 4L, (byte) 0);
			Native.terrainTables(blocks, models, 1, sprites, true, false, true, 0L, 0.2f, true, false, 0L, 0);
		} finally {
			Memory.free(blocks);
			Memory.free(models);
			Memory.free(sprites);
		}
	}

	public static void markDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean important) {
		Native.terrainMarkDirty(minX, minY, minZ, maxX, maxY, maxZ, important);
	}

	public static void clear() {
		TerrainWorkers.reset();
		Native.terrainClear();
		world = null;
	}

	/** 每帧一次：更新相机、让 native 排出待建清单、按帧预算构建并上传。 */
	public static void setup(Entity camera, float tickDelta) {
		if (world == null || camera == null) {
			return;
		}
		long now = System.nanoTime();
		if (lastFrameNanos != 0L) {
			long delta = Math.min(now - lastFrameNanos, 100_000_000L);
			frameNanos += (delta - frameNanos) * 0.05;
		}
		lastFrameNanos = now;

		double x = camera.prevPosX + (camera.posX - camera.prevPosX) * tickDelta;
		double y = camera.prevPosY + (camera.posY - camera.prevPosY) * tickDelta;
		double z = camera.prevPosZ + (camera.posZ - camera.prevPosZ) * tickDelta;
		double eyeHeight = camera.getEyeHeight();
		// 派发阶段要用相机 section 判「近」，这里算一次；floor 版本对负坐标也正确。
		cameraSectionX = floorDiv(floorToInt(x), 16);
		cameraSectionY = floorDiv(floorToInt(y), 16);
		cameraSectionZ = floorDiv(floorToInt(z), 16);
		TerrainPerf.camera(x, y, z);
		TerrainPerf.benchEventBus(com.cheatbreaker.client.CheatBreaker.getInstance().getEventBus());
		Native.terrainSetup(x, y, z, eyeHeight, frame++, lookFace(camera, tickDelta), true, false, false, true);
		long frameStart = System.nanoTime();
		schedule();
		// 每帧必须跑一次：native 的 Terrain::upload → apply() 是唯一把 MeshResult 落到 GPU 的地方，
		// 也是唯一清 section.building、置 section.compiled、写回 graphNodes 可见性的地方。
		// 少了它：compiled 永远是 0 → culling BFS 里 `if (smartCull && !compiled) continue` 卡在起点，
		// visibleSlots 只剩相机自己那一个；派发出去的区块 building 永远是 1 → pending 归零 → schedule 派发 0 个。
		upload();
		TerrainWorkers.probe(frame);
		// [stall] 诊断：一帧超过 STALL_NANOS 就把地形侧的数字打出来。
		// "fps 突然变 0" 的定义是「这 1 秒内没有一个完整帧跑完」（Minecraft.debugFPS 每秒清零重计），
		// 所以真正要找的是「单帧超长」的来源：整段 setup 多久、其中 schedule（捕获+建网格）多久、
		// 这帧派发/跳过多少 section、frameNanos 多长、native 侧排队多少（Q）。
		// 判读：setup 大而 build 小 → 不在族地形，去看 Java 侧（区块加载 / GC / 自动存档 / 同步 IO）；
		//       build ≈ setup → 就是 SectionCapture 这一帧干得太多，调小 DISPATCH_ENTRIES。
		long setupNanos = System.nanoTime() - frameStart;
		if (setupNanos > STALL_NANOS) {
			System.out.println("[stall] setup=" + (setupNanos / 1000L) + "us dispatched=" + lastScheduled
				+ " skipped=" + lastSkipped + " async=" + lastAsync + " frameNanos=" + (long) frameNanos
				+ " buildNanos=" + (long) buildNanos + " debug=" + Native.terrainDebug());
		}
	}

	private static void schedule() {
		if (TerrainWorkers.active()) {
			scheduleAsync();
			return;
		}
		scheduleSync();
	}

	/** 改造前的同步路径：每个 section 都在游戏线程上建。{@code -Dastatine.terrain.async=false} 时走这条。 */
	private static void scheduleSync() {
		long budget = budgetNanos();
		// 派发配额不再由 affordable 决定：空气走独立的快路径，不占预算，
		// 真正建几何的那些由下面的 deadline 逐条卡。affordable 仍然只用来记日志/给探针看。
		int affordable = (int) Math.max(1L, (long) (budget / buildNanos));
		int wanted = Math.min(affordable, SCHEDULE_ENTRIES);
		int asked = frameNanos > 33_000_000.0 ? DISPATCH_ENTRIES_SLOW : DISPATCH_ENTRIES;
		lastScheduled = 0;
		lastSkipped = 0;
		long schedStart = System.nanoTime();
		int count = Native.terrainSchedule(scheduled, asked);
		lastScheduled = count;
		long schedNanos = System.nanoTime() - schedStart;
		int visible = Native.terrainVisibleCount();
		TerrainPerf.frame(budget, buildNanos, frameNanos, affordable, wanted, count, schedNanos, visible);
		boolean urgent = false;
		long deadline = System.nanoTime() + budget;
		for (int i = 0; i < count; i++) {
			long at = scheduled + (long) i * 20L;
			int x = Memory.getInt(at);
			int y = Memory.getInt(at + 4);
			int z = Memory.getInt(at + 8);
			int version = Memory.getInt(at + 12);
			boolean now = Memory.getInt(at + 16) != 0;
			TerrainPerf.urgent(now);

			// 先分流：玩家脚下这块永远走完整流程（用户要求的 5 格保护），
			// 其余已知全空气的 section 直接秒回，不进 buildNanos、不占预算。
			if (AIR_SKIP && !now && !nearPlayer(x, y, z) && sectionEmpty(world, x, y, z)) {
				Native.terrainSkipEmpty(x, y, z, version, false);
				lastSkipped++;
				TerrainPerf.skipped();
				continue;
			}

			long started = System.nanoTime();
			if (!now && i > 0 && started >= deadline) {
				Native.terrainAbort(x, y, z, version);
				continue;
			}
			buildSection(x, y, z, version, now);
			buildNanos += ((System.nanoTime() - started) - buildNanos) * 0.1;
			urgent |= now;
		}
		if (urgent) {
			upload();
		}
	}

	/**
	 * 异步路径 —— 照着 luka-vulkan 的 {@code TerrainRenderer.scheduleAsync()} 移植。
	 *
	 * <p>和同步路径的差别只在「谁来建」：
	 * <ul>
	 *   <li>空气 section 仍然走 {@code Native.terrainSkipEmpty}（快照 + 队列比直接跳过贵，不进 worker）；</li>
	 *   <li>urgent section 仍然在游戏线程上建（玩家脚下方块改了，要立刻看到）；</li>
	 *   <li>其余：游戏线程只做一次 {@code SectionSnapshot} 拷贝，然后入队；</li>
	 *   <li>队列满了就 {@code Native.terrainAbort}，下一帧再派发 —— 绝不退化成「在游戏线程上建」，
	 *       否则队列一满主线程就被打回原形；</li>
	 *   <li>worker 建挂了的（快照读越界、极端方块）在 {@code retryFailed} 里回游戏线程重建，
	 *       保证 native 派发出去的每个 section 都有结果。</li>
	 * </ul>
	 */
	private static void scheduleAsync() {
		TerrainWorkers.retryFailed(RETRY);
		long budget = budgetNanos();
		// 快照拷贝也吃主线程：不设上限的话，进入世界的第一帧会一口气拷几十个 section
		// （冷 JIT 下每个 1.5ms → 单帧 58ms 的卡顿）。这里给它和建几何同一份预算，
		// 但抬到 2ms —— worker 有 4 条线，拷贝预算太小会让队列长期空着，反而让 worker 闲着。
		long submitBudget = Math.max(budget, 2_000_000L);
		long submitDeadline = System.nanoTime() + submitBudget;
		int affordable = (int) Math.max(1L, (long) (budget / buildNanos));
		int wanted = Math.min(affordable, SCHEDULE_ENTRIES);
		int asked = frameNanos > 33_000_000.0 ? DISPATCH_ENTRIES_SLOW : DISPATCH_ENTRIES;
		lastScheduled = 0;
		lastSkipped = 0;
		lastAsync = 0;
		long schedStart = System.nanoTime();
		int count = Native.terrainSchedule(scheduled, asked);
		lastScheduled = count;
		long schedNanos = System.nanoTime() - schedStart;
		int visible = Native.terrainVisibleCount();
		TerrainPerf.frame(budget, buildNanos, frameNanos, affordable, wanted, count, schedNanos, visible);
		boolean urgent = false;
		long deadline = System.nanoTime() + budget;
		for (int i = 0; i < count; i++) {
			long at = scheduled + (long) i * 20L;
			int x = Memory.getInt(at);
			int y = Memory.getInt(at + 4);
			int z = Memory.getInt(at + 8);
			int version = Memory.getInt(at + 12);
			boolean now = Memory.getInt(at + 16) != 0;
			TerrainPerf.urgent(now);

			if (AIR_SKIP && !now && !nearPlayer(x, y, z) && sectionEmpty(world, x, y, z)) {
				Native.terrainSkipEmpty(x, y, z, version, false);
				lastSkipped++;
				TerrainPerf.skipped();
				continue;
			}

			long started = System.nanoTime();
			if (!now) {
				int room = TerrainWorkers.room();
				if (room > 0 && started < submitDeadline) {
					int outcome = TerrainWorkers.submit(world, x, y, z, version);
					if (outcome == TerrainWorkers.SUBMITTED) {
						lastAsync++;
						continue;
					}
					if (outcome == TerrainWorkers.EMPTY) {
						Native.terrainSkipEmpty(x, y, z, version, false);
						lastSkipped++;
						TerrainPerf.skipped();
						continue;
					}
					// REFUSED 只剩「快照里出现了必须在游戏线程画的方块」或「拷贝抛异常」两种情况，
					// 这种 section 确实得在游戏线程建 —— 落到下面。
				} else {
					// 队列满 / 这一帧的快照预算用完了：abort 掉，让 native 下一帧再派发。
					// 这里绝不能退回游戏线程建 —— 队列一满主线程就被打回改造前的样子。
					Native.terrainAbort(x, y, z, version);
					continue;
				}
				if (i > 0 && started >= deadline) {
					Native.terrainAbort(x, y, z, version);
					continue;
				}
			}
			buildSection(x, y, z, version, now);
			buildNanos += ((System.nanoTime() - started) - buildNanos) * 0.1;
			urgent |= now;
		}
		if (urgent) {
			upload();
		}
	}

	/**
	 * 玩家周围 5 格内的 section —— 用 section 索引的切比雪夫距离判，不比欧氏距离差多少：
	 * 16 格一个 section，半径 5 格最多落在相邻 2 个 section 内，{@code <= 1} 覆盖 3×3×3（48³ 格）已经偏保守。
	 * 这几块不短路，照常走 4096 次 getBlock 的完整 capture。
	 */
	private static boolean nearPlayer(int x, int y, int z) {
		return Math.abs(x - cameraSectionX) <= 1
			&& Math.abs(y - cameraSectionY) <= 1
			&& Math.abs(z - cameraSectionZ) <= 1;
	}

	/**
	 * O(1) 判空：chunk 的 {@code ExtendedBlockStorage[y] == null} 就意味着这 16 层全是空气。
	 * <p>
	 * 实测（505562 次取样）和「真跑完 4096 次 getBlock 后发现 0 个非空气」100% 一致。
	 * 放方块之后 {@code array[y]} 就不再是 null，短路条件自动失效，下一轮 markDirty 会照常重建。
	 */
	private static boolean sectionEmpty(World world, int x, int y, int z) {
		if (y < 0 || y > 15) {
			return true;
		}
		if (!world.blockExists(x << 4, y << 4, z << 4)) {
			return true;
		}
		net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(x, z);
		if (chunk == null) {
			return true;
		}
		net.minecraft.world.chunk.storage.ExtendedBlockStorage[] array = chunk.getBlockStorageArray();
		return array == null || array[y] == null;
	}

	private static void buildSection(int x, int y, int z, int version, boolean urgent) {
		try {
			List<TileEntity> ignored = new ArrayList<TileEntity>();
			SectionCapture.MAIN.capture(world, x, y, z, version, urgent);
			ignored.clear();
			TerrainPerf.built(x, y, z);
		} catch (Throwable error) {
			Native.terrainAbort(x, y, z, version);
		}
	}

	private static void upload() {
		long started = System.nanoTime();
		Native.terrainUpload(UPLOAD_BUDGET, budgetNanos());
		TerrainPerf.upload(System.nanoTime() - started);
	}

	/** vanilla 认为"该编译脏区块"的地方调用；真正的网格在 {@link #setup} 里已经建好。 */
	public static void accept() {
		upload();
	}

	public static void sortTranslucent() {
		Native.terrainSort(TRANSLUCENT_SORTS);
	}

	public static int drawOpaqueLayers() {
		return Native.terrainDraw(LAYER_SOLID) + Native.terrainDraw(LAYER_CUTOUT);
	}

	/**
	 * 只画 solid 层：全是 {@code isOpaqueCube()} 的整方块（见 {@code SectionCapture.target()}），
	 * 没有任何依赖 alpha test 的几何。调用者可以在两层之间把 {@code GL_ALPHA_TEST} 关掉，
	 * native 就会选不带 {@code discard} 的片元着色器变体（{@code NO_DISCARD} = {@code !alphaTest}），
	 * 那个变体带 {@code layout(early_fragment_tests) in;} → 恢复 early-Z，省掉一层 overdraw。
	 */
	public static int drawSolid() {
		return Native.terrainDraw(LAYER_SOLID);
	}

	/** 只画 cutout 层：树叶/玻璃/藤蔓/火把/铁轨/草靠 alpha test 出镂空，调用前 alpha test 必须是开的。 */
	public static int drawCutout() {
		return Native.terrainDraw(LAYER_CUTOUT);
	}

	public static int drawTranslucent() {
		return Native.terrainDraw(LAYER_TRANSLUCENT);
	}

	public static String debug() {
		return Native.terrainDebug();
	}

	/** 视线最靠近的那个轴面；native 的 mesher 要的是"反方向"那个面，所以异或 1。 */
	private static int lookFace(Entity camera, float tickDelta) {
		float pitch = camera.prevRotationPitch + (camera.rotationPitch - camera.prevRotationPitch) * tickDelta;
		float yaw = camera.prevRotationYaw + (camera.rotationYaw - camera.prevRotationYaw) * tickDelta;
		if (Minecraft.getMinecraft().gameSettings.thirdPersonView == 2) {
			pitch += 180.0f;
		}
		float h = (float) Math.cos(-yaw * 0.017453292f - (float) Math.PI);
		float i = (float) Math.sin(-yaw * 0.017453292f - (float) Math.PI);
		float j = (float) -Math.cos(-pitch * 0.017453292f);
		float k = (float) Math.sin(-pitch * 0.017453292f);
		float fx = i * j;
		float fy = k;
		float fz = h * j;
		int face;
		if (Math.abs(fy) >= Math.abs(fx) && Math.abs(fy) >= Math.abs(fz)) {
			face = fy < 0.0f ? 0 : 1;
		} else if (Math.abs(fz) >= Math.abs(fx)) {
			face = fz < 0.0f ? 2 : 3;
		} else {
			face = fx < 0.0f ? 4 : 5;
		}
		return face ^ 1;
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
}

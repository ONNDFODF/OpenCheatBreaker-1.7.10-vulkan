package yt.ren.astatine.terrain;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;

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
	private static final int TRANSLUCENT_SORTS = 15;

	/** native 回填待建清单的缓冲区：每条 5 个 int（x, y, z, version, urgent）。 */
	private static final long scheduled = Memory.allocate(SCHEDULE_ENTRIES * 5 * 4L);

	private static boolean tablesReady;
	public static int reloadCount;
	private static World world;
	private static long lastFrameNanos;
	private static double frameNanos = 4_000_000.0;
	private static double buildNanos = 2_000_000.0;
	private static int frame;
	private static int debugTick;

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
		Native.terrainConfigure(viewDistance);
		System.out.println("[terrain] reloaded: viewDistance=" + viewDistance);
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
		Native.terrainClear();
		world = null;
	}

	/** 每帧一次：更新相机、让 native 排出待建清单、按帧预算构建并上传。 */
	public static void setup(Entity camera, float tickDelta) {
		if (world == null || camera == null) {
			if (debugTick++ % 600 == 0) System.out.println("[terrain] setup skipped: world=" + world + " camera=" + camera);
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
		Native.terrainSetup(x, y, z, eyeHeight, frame++, lookFace(camera, tickDelta), true, false, false, true);
		schedule();
		// 每帧必须跑一次：native 的 Terrain::upload → apply() 是唯一把 MeshResult 落到 GPU 的地方，
		// 也是唯一清 section.building、置 section.compiled、写回 graphNodes 可见性的地方。
		// 少了它：compiled 永远是 0 → culling BFS 里 `if (smartCull && !compiled) continue` 卡在起点，
		// visibleSlots 只剩相机自己那一个；派发出去的区块 building 永远是 1 → pending 归零 → schedule 派发 0 个。
		upload();
	}

	private static void schedule() {
		int affordable = (int) Math.max(1L, (long) (budgetNanos() / buildNanos));
		int wanted = Math.min(affordable, SCHEDULE_ENTRIES);
		int count = Native.terrainSchedule(scheduled, wanted);
		if (debugTick++ % 120 == 0) {
			System.out.println("[terrain] wanted=" + wanted + " scheduled=" + count + " visible=" + Native.terrainVisibleCount() + " debug=" + Native.terrainDebug());
		}
		boolean urgent = false;
		long deadline = System.nanoTime() + budgetNanos();
		for (int i = 0; i < count; i++) {
			long at = scheduled + (long) i * 20L;
			int x = Memory.getInt(at);
			int y = Memory.getInt(at + 4);
			int z = Memory.getInt(at + 8);
			int version = Memory.getInt(at + 12);
			boolean now = Memory.getInt(at + 16) != 0;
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

	private static void buildSection(int x, int y, int z, int version, boolean urgent) {
		try {
			List<TileEntity> ignored = new ArrayList<TileEntity>();
			SectionCapture.capture(world, x, y, z, version, urgent);
			ignored.clear();
		} catch (Throwable error) {
			Native.terrainAbort(x, y, z, version);
		}
	}

	private static void upload() {
		Native.terrainUpload(UPLOAD_BUDGET, budgetNanos());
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
}

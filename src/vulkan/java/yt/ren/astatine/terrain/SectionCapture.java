package yt.ren.astatine.terrain;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;
import yt.ren.astatine.terrain.async.CaptureSink;
import yt.ren.astatine.terrain.async.SectionSnapshot;

/**
 * 用一个 16³ 区块的方块跑游戏自己的方块渲染器，把顶点收进 native 的 sink ——
 * 照着 luka-vulkan 的 {@code SectionCapture} 移植到 MCP。
 *
 * <p>为什么必须这样做：1.7.10 没有 block model 可以预烘焙，方块只能靠运行它们自己的渲染代码画出来。
 *
 * <p>顶点流向：{@code RenderBlocks} → {@code Tessellator} →
 * {@code Tessellator.draw()} 看到这个实例是「捕获中」，就把 {@code rawBuffer} 交给
 * {@link #append}，由后者按当前层直接写进 native 的内存块，而不是走 GL 的客户端数组。
 *
 * <h2>为什么是实例而不是静态类（这次改造最关键的一处）</h2>
 * 上一版所有状态都是静态的 —— {@code active / currentLayer / written[] / sinks[] / capacity[]} ——
 * 加上 {@code Tessellator.instance} 是全局单例，所以第二个线程一进来这些字段就互相踩：
 * A 线程刚把 {@code currentLayer} 切到半透明，B 线程的顶点就写进了半透明的 sink；{@code written[]}
 * 被两个人一起加，最后 {@code terrainBuildCaptured} 拿到的顶点数是错的（甚至越界写到别人的层里）。
 *
 * <p>现在这些状态全部是 <b>每个实例一份</b>：
 * <ul>
 *   <li>游戏线程用 {@link #MAIN}，{@link Tessellator#instance} 靠 {@link #sink()} 找到它 ——
 *       和改造前的同步路径行为完全一样；</li>
 *   <li>每个 worker 有自己的实例（{@code new SectionCapture()}）+ 自己的 {@code Tessellator}，
 *       Tessellator 上挂着那个实例（{@code Tessellator.terrainSink}），{@code draw()} 直接找它，
 *       连线程局部变量都不用查；</li>
 *   <li>native 的两张表（地址、顶点数）和 512 字节不透明位图也是每实例一份，所以两个线程同时调
 *       {@code terrainBuildCaptured} 不会互相覆盖参数。</li>
 * </ul>
 * {@code SectionCapture.active} 这个静态字段随之消失，改成实例字段。
 */
public final class SectionCapture implements CaptureSink {
	/** LAYER_SOLID / LAYER_CUTOUT / ... / LAYER_TRANSLUCENT，与 native 的层编号一致。 */
	public static final int LAYERS = 4;
	/** 1.7.10 一个顶点在 Tessellator 里占 8 个 int = 32 字节。 */
	private static final long VERTEX_BYTES = 32L;
	/** 每层初始容量（256 KB = 8192 个顶点）。不够会翻倍，翻倍后不再缩回去。 */
	private static final long INITIAL_CAPACITY = 1L << 18;

	/** 游戏线程的那一份 —— 也就是改造前那套静态状态，现在只是变成了一个对象。 */
	public static final SectionCapture MAIN = new SectionCapture();

	private final long[] capacity = new long[LAYERS];
	private final long[] sinks = new long[LAYERS];
	private final long[] written = new long[LAYERS];

	/** 传给 native 的两张表：每层的地址、每层的顶点数。 */
	private final long addresses;
	private final long counts;
	/** 512 字节的不透明方块位图（16³ / 8）。 */
	private final long opaque;

	/** 捕获中：{@code Tessellator.draw()} 看到这个标志就把顶点交给 {@link #append}。 */
	public boolean active;

	/** 诊断：capture 入口发现 active 已经是 true 的次数（= 上一次捕获没复位）。 */
	public int leaked;

	/** 上一次 {@link #run} 扫到的非空气方块数（探针用，判"空 section"）。 */
	private int lastNonAir;

	private int currentLayer = TerrainRenderer.LAYER_SOLID;

	public SectionCapture() {
		for (int layer = 0; layer < LAYERS; layer++) {
			capacity[layer] = INITIAL_CAPACITY;
			sinks[layer] = Memory.allocate(capacity[layer]);
		}
		addresses = Memory.allocate(LAYERS * 8L);
		counts = Memory.allocate(LAYERS * 4L);
		opaque = Memory.allocate(512L);
	}

	/** {@code Tessellator.draw()} 用：游戏线程此刻正在捕获就返回 {@link #MAIN}，否则 null（走 GL）。 */
	public static CaptureSink sink() {
		return MAIN.active ? MAIN : null;
	}

	/** 由 {@code Tessellator.draw()} 调用：把这一批顶点追加到当前层。 */
	@Override
	public void append(int[] vertices, int ints) {
		if (ints == 0) {
			return;
		}
		int layer = currentLayer;
		long bytes = (long) ints * 4L;
		long needed = written[layer] + bytes;
		if (needed > capacity[layer]) {
			long size = capacity[layer];
			while (needed > size) {
				size *= 2;
			}
			long larger = Memory.allocate(size);
			Memory.copy(sinks[layer], larger, written[layer]);
			Memory.free(sinks[layer]);
			sinks[layer] = larger;
			capacity[layer] = size;
		}
		Memory.copy(vertices, 0, sinks[layer] + written[layer], ints);
		written[layer] = needed;
	}

	/**
	 * 游戏线程：建一个区块（直接读实时世界），把各层顶点交给 native，返回需要单独绘制的方块实体。
	 */
	public List<TileEntity> capture(World world, int x, int y, int z, int version, boolean urgent) {
		// 上一次捕获若在中途抛异常，active 可能留在 true；这时世界里任何 Tessellator 输出
		// （云、粒子、HUD 文字、font renderer 的 display list）都会被 append() 吞进区块 sink，
		// 表现就是"云闪 / 歌词时有时无"。这里兜一次并记账。
		if (active) {
			leaked++;
			if (leaked <= 3) System.out.println("[terrain] SectionCapture.active leaked, resetting before " + x + "," + y + "," + z);
			active = false;
		}
		List<TileEntity> entities = new ArrayList<TileEntity>();
		long runStart = System.nanoTime();
		int opaqueCount = run(world, Tessellator.instance, x, y, z, entities);
		long runNanos = System.nanoTime() - runStart;
		long sequence = urgent ? Native.terrainDirtySequence() : 0L;
		long jniStart = System.nanoTime();
		deliver(x, y, z, version, urgent, sequence, opaqueCount);
		// run() 只算扫方块的成本；terrainBuildCaptured 里的 meshCaptured 单独记，用来判断快路径值不值。
		TerrainPerf.capture(runNanos, System.nanoTime() - jniStart, lastNonAir == 0, lastNonAir);
		return entities;
	}

	/**
	 * worker：拿 {@link SectionSnapshot} 当世界、拿 worker 自己的 {@link Tessellator} 建一个区块，
	 * 然后把顶点交给 native（{@code terrainBuildCaptured} 本身线程安全：它只用 thread_local 的 scratch，
	 * staging 分配和结果队列各自有锁）。返回不透明方块数。
	 */
	public int captureSnapshot(SectionSnapshot snapshot, Tessellator tessellator, int x, int y, int z, int version) {
		active = false;
		int opaqueCount = run(snapshot, tessellator, x, y, z, null);
		deliver(x, y, z, version, false, 0L, opaqueCount);
		return opaqueCount;
	}

	/** 把每层的地址/顶点数写进给 native 的两张表，然后调 {@code terrainBuildCaptured}。 */
	private void deliver(int x, int y, int z, int version, boolean urgent, long sequence, int opaqueCount) {
		for (int layer = 0; layer < LAYERS; layer++) {
			Memory.putLong(addresses + (long) layer * 8L, sinks[layer]);
			Memory.putInt(counts + (long) layer * 4L, (int) (written[layer] / VERTEX_BYTES));
		}
		Native.terrainBuildCaptured(x, y, z, version, urgent, sequence, addresses, counts, opaque, opaqueCount);
	}

	/** 上一次 {@link #run} 扫到的非空气方块数（只有游戏线程那份有意义）。 */
	public int lastNonAir() {
		return lastNonAir;
	}

	/**
	 * 把 16³ 区块的方块跑一遍渲染器，顶点进 sinks；返回不透明方块数。
	 *
	 * @param source 实时世界（游戏线程）或 {@link SectionSnapshot}（worker）
	 * @param tessellator 这个实例专用的 Tessellator（已经把 {@code terrainSink} 指向自己）
	 * @param entities 非 null 时收集需要单独绘制的方块实体（只有游戏线程路径需要）
	 */
	private int run(IBlockAccess source, Tessellator tessellator, int x, int y, int z, List<TileEntity> entities) {
		for (int layer = 0; layer < LAYERS; layer++) {
			written[layer] = 0L;
		}
		Memory.fill(opaque, 512L, (byte) 0);

		int minX = x << 4;
		int minY = y << 4;
		int minZ = z << 4;
		int opaqueCount = 0;
		int nonAir = 0;

		RenderBlocks renderer = new RenderBlocks(source);
		// 这个 RenderBlocks 是本次构建专用的实例，它内部所有 Tessellator.instance 都被换成了这个字段，
		// 所以 worker 上不会碰到全局单例（见 RenderBlocks.tessellator）
		renderer.tessellator = tessellator;
		currentLayer = TerrainRenderer.LAYER_SOLID;
		active = true;
		tessellator.startDrawingQuads();
		tessellator.setTranslation(-minX, -minY, -minZ);
		try {
			// 1.7.10 只有两个渲染 pass：不透明/剪裁（0）与半透明（1）
			for (int pass = 0; pass < 2; pass++) {
				boolean more = false;
				for (int by = minY; by < minY + 16; by++) {
					for (int bz = minZ; bz < minZ + 16; bz++) {
						for (int bx = minX; bx < minX + 16; bx++) {
							Block block = source.getBlock(bx, by, bz);
							if (block.getMaterial() == Material.air) {
								continue;
							}
							if (pass == 0) {
								int index = ((by - minY) << 8) | ((bz - minZ) << 4) | (bx - minX);
								nonAir++;
								if (block.isOpaqueCube()) {
									long at = opaque + (index >>> 6) * 8L;
									Memory.putLong(at, Memory.getLong(at) | (1L << (index & 63)));
									opaqueCount++;
								}
								if (entities != null && block.hasTileEntity()) {
									TileEntity entity = source.getTileEntity(bx, by, bz);
									if (entity != null
										&& TileEntityRendererDispatcher.instance.hasSpecialRenderer(entity)) {
										entities.add(entity);
									}
								}
							}
							// 1.7.10 用 getRenderBlockPass()：0 = 不透明/剪裁，1 = 半透明
							int renderPass = block.getRenderBlockPass();
							if (renderPass != pass) {
								if (renderPass == 1 - pass) {
									more = true;
								}
								continue;
							}
							select(tessellator, target(block, pass), minX, minY, minZ);
							renderer.renderBlockByRenderType(block, bx, by, bz);
						}
					}
				}
				if (!more) {
					break;
				}
			}
		} finally {
			// 最后一批顶点也要进 sink（所以 active 这时还得是 true）；但无论 draw() 抛不抛异常，
			// active 都必须复位 —— 否则云/HUD 的 Tessellator 输出会一直往区块 sink 里灌。
			lastNonAir = nonAir;
			try {
				tessellator.draw();
			} catch (Throwable error) {
				leaked++;
			} finally {
				active = false;
				tessellator.setTranslation(0.0, 0.0, 0.0);
			}
		}
		return opaqueCount;
	}

	/** pass 0 是不透明立方体或 alpha 剪裁，pass 1 是半透明；1.7.10 没有更细的层。 */
	private static int target(Block block, int pass) {
		if (pass == 1) {
			return TerrainRenderer.LAYER_TRANSLUCENT;
		}
		if (block.isOpaqueCube() && block.getRenderType() == 0) {
			return TerrainRenderer.LAYER_SOLID;
		}
		return TerrainRenderer.LAYER_CUTOUT;
	}

	/** 换层前必须先 flush 当前层，否则两层顶点会混进同一个 sink。 */
	private void select(Tessellator tessellator, int layer, int minX, int minY, int minZ) {
		if (layer == currentLayer) {
			return;
		}
		tessellator.draw();
		currentLayer = layer;
		tessellator.startDrawingQuads();
		tessellator.setTranslation(-minX, -minY, -minZ);
	}
}

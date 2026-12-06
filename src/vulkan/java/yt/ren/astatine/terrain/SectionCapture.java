package yt.ren.astatine.terrain;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;

/**
 * 用一个 16³ 区块的方块跑游戏自己的方块渲染器，把顶点收进 native 的 sink ——
 * 照着 luka-vulkan 的 {@code SectionCapture.kt} 移植到 MCP。
 *
 * <p>为什么必须这样做：1.7.10 没有 block model 可以预烘焙，方块只能靠运行它们自己的渲染代码画出来，
 * 而那些代码会写共享的 block 状态（{@code Block.setBlockBoundsBasedOnState} 之类），
 * 所以只能留在游戏线程上跑。
 *
 * <p>顶点流向：{@code RenderBlocks} → {@code Tessellator.instance} →
 * 因为 {@link #active} 为真，{@code Tessellator.draw()} 会把 {@code rawBuffer} 交给 {@link #append}，
 * 由后者按当前层直接写进 native 的内存块，而不是走 GL 的客户端数组。
 */
public final class SectionCapture {
	/** LAYER_SOLID / LAYER_CUTOUT / ... / LAYER_TRANSLUCENT，与 native 的层编号一致。 */
	public static final int LAYERS = 4;
	/** 1.7.10 一个顶点在 Tessellator 里占 8 个 int = 32 字节。 */
	private static final long VERTEX_BYTES = 32L;

	private static final long[] capacity = new long[LAYERS];
	private static final long[] sinks = new long[LAYERS];
	private static final long[] written = new long[LAYERS];

	/** 传给 native 的两张表：每层的地址、每层的顶点数。 */
	private static final long addresses;
	private static final long counts;
	/** 512 字节的不透明方块位图（16³ / 8）。 */
	private static final long opaque;

	/** 捕获中：Tessellator.draw() 看到这个标志就把顶点交给 {@link #append}。 */
	public static boolean active;

	/** 诊断：capture 入口发现 active 已经是 true 的次数（= 上一次捕获没复位）。 */
	public static int leaked;

	/** 诊断：上一次 {@link #run} 扫到的非空气方块数（探针用，判"空 section"）。 */
	private static int lastNonAir;

	private static int currentLayer = TerrainRenderer.LAYER_SOLID;

	static {
		for (int layer = 0; layer < LAYERS; layer++) {
			capacity[layer] = 1L << 20;
			sinks[layer] = Memory.allocate(capacity[layer]);
		}
		addresses = Memory.allocate(LAYERS * 8L);
		counts = Memory.allocate(LAYERS * 4L);
		opaque = Memory.allocate(512L);
	}

	private SectionCapture() {
	}

	/** 由 {@code Tessellator.draw()} 调用：把这一批顶点追加到当前层。 */
	public static void append(int[] vertices, int ints) {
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

	/** 建一个区块：跑方块渲染器，把各层顶点交给 native，返回需要单独绘制的方块实体。 */
	public static List<TileEntity> capture(World world, int x, int y, int z, int version, boolean urgent) {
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
		int opaqueCount = run(world, x, y, z, entities);
		long runNanos = System.nanoTime() - runStart;
		long sequence = urgent ? Native.terrainDirtySequence() : 0L;
		for (int layer = 0; layer < LAYERS; layer++) {
			Memory.putLong(addresses + (long) layer * 8L, sinks[layer]);
			Memory.putInt(counts + (long) layer * 4L, (int) (written[layer] / VERTEX_BYTES));
		}
		long jniStart = System.nanoTime();
		Native.terrainBuildCaptured(x, y, z, version, urgent, sequence, addresses, counts, opaque, opaqueCount);
		// run() 只算扫方块的成本；terrainBuildCaptured 里的 meshCaptured 单独记，用来判断快路径值不值。
		TerrainPerf.capture(runNanos, System.nanoTime() - jniStart, lastNonAir == 0, lastNonAir);
		return entities;
	}

	/** 把 16³ 区块的方块跑一遍渲染器，顶点进 sinks；返回不透明方块数。 */
	private static int run(World world, int x, int y, int z, List<TileEntity> entities) {
		for (int layer = 0; layer < LAYERS; layer++) {
			written[layer] = 0L;
		}
		Memory.fill(opaque, 512L, (byte) 0);

		int minX = x << 4;
		int minY = y << 4;
		int minZ = z << 4;
		int opaqueCount = 0;
		int nonAir = 0;

		RenderBlocks renderer = new RenderBlocks(world);
		Tessellator tessellator = Tessellator.instance;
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
							Block block = world.getBlock(bx, by, bz);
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
								int metadata = world.getBlockMetadata(bx, by, bz);
								if (block.hasTileEntity()) {
									TileEntity entity = world.getTileEntity(bx, by, bz);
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
	private static void select(Tessellator tessellator, int layer, int minX, int minY, int minZ) {
		if (layer == currentLayer) {
			return;
		}
		tessellator.draw();
		currentLayer = layer;
		tessellator.startDrawingQuads();
		tessellator.setTranslation(-minX, -minY, -minZ);
	}
}

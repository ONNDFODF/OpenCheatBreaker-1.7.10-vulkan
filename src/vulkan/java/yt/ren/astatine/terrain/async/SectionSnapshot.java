package yt.ren.astatine.terrain.async;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.BlockPistonExtension;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * 一个 16³ section 的区块数据快照 —— 照着 luka-vulkan 的 {@code SectionSnapshot} 移植到 MCP。
 *
 * <p>在<b>游戏线程</b>上把 meshing 会读到的全部世界状态拷出来：方块、metadata、原始天空/方块光照、
 * 生物群系（{@code Block.colorMultiplier} 要用）、方块实体（花盆要读自己的 TE），
 * 范围是 section 本身 + {@link #BORDER} 格边界。之后 {@link TerrainWorker} 把它当成
 * {@link IBlockAccess} 用，语义和游戏线程直接读世界一致（同样的 y 夹取、同样的邻接光照规则）。
 *
 * <h2>为什么直接读 chunk storage 而不是 4096 次 world.getBlock()</h2>
 * {@code Chunk.getBlockStorageArray()[y>>4]} 里就是 {@code blockLSBArray}（低 8 位 id）、
 * {@code blockMSBArray}（可选的高 4 位）、{@code blockMetadataArray}、{@code skylightArray}、
 * {@code blocklightArray} —— 4096 次「数组 + nibble 读」只要几十微秒，
 * 而 4096 次 {@code world.getBlock()} 每次都要 hash 查 chunk，实测慢一个数量级。
 * 20³ 的拷贝里最多跨 3×3 个 chunk 列，这 9 个 storage 数组在 fill 开头各查一次就够。
 *
 * <p>读越界（某个方块的渲染代码读了副本范围之外的东西）抛 {@link Outside}：
 * 这个 section 退回游戏线程重建，保证几何永远是对的。
 */
public final class SectionSnapshot implements IBlockAccess {
	/** {@link #fill} 的结果：可以交给 worker。 */
	public static final int READY = 0;
	/** {@link #fill} 的结果：整个 section 全是空气，调用方直接 {@code Native.terrainSkipEmpty}。 */
	public static final int EMPTY = 1;
	/** {@link #fill} 的结果：里面有必须在游戏线程上画的方块（活塞头），调用方自己建。 */
	public static final int UNSAFE = 2;

	/** 边界宽度。渲染一个方块最多读到相邻 1 格（AO、栅栏/墙/铁轨/水流的连通判断），2 格是保守值。 */
	public static final int BORDER = 2;
	private static final int SIZE = 16 + BORDER * 2;
	private static final int VOLUME = SIZE * SIZE * SIZE;
	private static final int HEIGHT = 256;
	/** 3×3 个 chunk 列。 */
	private static final int GRID = 4;

	/** 读到了副本范围之外；不带栈，属于预期内的稀有情况。 */
	public static final class Outside extends RuntimeException {
		static final Outside INSTANCE = new Outside();

		private Outside() {
			super("outside the section snapshot", null, false, false);
		}
	}

	private final Block[] blocks = new Block[VOLUME];
	private final byte[] metadata = new byte[VOLUME];
	private final byte[] skyLight = new byte[VOLUME];
	private final byte[] blockLight = new byte[VOLUME];
	private final BiomeGenBase[] biomes = new BiomeGenBase[SIZE * SIZE];
	private final Map<Long, TileEntity> entities = new HashMap<Long, TileEntity>(4);
	private int originX;
	private int originY;
	private int originZ;
	private boolean noSky;

	/**
	 * 游戏线程调用：把 section (x, y, z) 需要的东西拷进来，返回 {@link #READY} / {@link #EMPTY} / {@link #UNSAFE}。
	 *
	 * @param rendered 收到的方块实体（调用方要不要用是它的事；保留这个出参是为了和同步路径的行为一致）
	 */
	public int fill(World world, int x, int y, int z, List<TileEntity> rendered) {
		int minX = x << 4;
		int minY = y << 4;
		int minZ = z << 4;
		originX = minX - BORDER;
		originY = minY - BORDER;
		originZ = minZ - BORDER;
		noSky = world.provider.hasNoSky;
		entities.clear();

		int cx0 = originX >> 4;
		int cz0 = originZ >> 4;
		int cx1 = (originX + SIZE - 1) >> 4;
		int cz1 = (originZ + SIZE - 1) >> 4;
		Chunk[] chunks = new Chunk[GRID * GRID];
		ExtendedBlockStorage[][] storages = new ExtendedBlockStorage[GRID * GRID][];
		WorldChunkManager manager = world.getWorldChunkManager();
		for (int cx = cx0; cx <= cx1; cx++) {
			for (int cz = cz0; cz <= cz1; cz++) {
				int slot = ((cx - cx0) << 2) | (cz - cz0);
				// blockExists 不会生成区块（getChunkFromChunkCoords 会），和 TerrainRenderer.sectionEmpty 一个判据
				if (!world.blockExists(cx << 4, 0, cz << 4)) continue;
				Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
				if (chunk == null) continue;
				chunks[slot] = chunk;
				storages[slot] = chunk.getBlockStorageArray();
			}
		}

		int nonAir = 0;
		boolean unsafe = false;
		int at = 0;
		for (int dy = 0; dy < SIZE; dy++) {
			int wy = originY + dy;
			boolean insideY = dy >= BORDER && dy < BORDER + 16;
			for (int dz = 0; dz < SIZE; dz++) {
				int wz = originZ + dz;
				boolean insideZ = dz >= BORDER && dz < BORDER + 16;
				for (int dx = 0; dx < SIZE; dx++, at++) {
					int wx = originX + dx;
					Block block = Blocks.air;
					int meta = 0;
					int sky = 0;
					int light = 0;
					int slot = (((wx >> 4) - cx0) << 2) | ((wz >> 4) - cz0);
					ExtendedBlockStorage[] arrays = storages[slot];
					if (arrays != null && wy >= 0 && wy < HEIGHT) {
						ExtendedBlockStorage storage = arrays[wy >> 4];
						if (storage != null) {
							int index = ((wy & 15) << 8) | ((wz & 15) << 4) | (wx & 15);
							int id = storage.blockLSBArray[index] & 255;
							if (storage.blockMSBArray != null) {
								id |= storage.blockMSBArray.get(wx & 15, wy & 15, wz & 15) << 8;
							}
							Block found = Block.getBlockById(id);
							if (found != null) block = found;
							meta = storage.blockMetadataArray.get(wx & 15, wy & 15, wz & 15);
							if (storage.skylightArray != null) {
								sky = storage.skylightArray.get(wx & 15, wy & 15, wz & 15);
							}
							if (storage.blocklightArray != null) {
								light = storage.blocklightArray.get(wx & 15, wy & 15, wz & 15);
							}
						}
					}
					blocks[at] = block;
					metadata[at] = (byte) meta;
					skyLight[at] = (byte) sky;
					blockLight[at] = (byte) light;

					if (insideY && insideZ && dx >= BORDER && dx < BORDER + 16 && block.getMaterial() != Material.air) {
						nonAir++;
						// 活塞头在画的时候会换共享的 sprite 字段，留在游戏线程（luka 的 PistonHeadBlock 同理）
						if (block instanceof BlockPistonExtension) unsafe = true;
						if (block.hasTileEntity()) {
							// 和同步路径同一个调用：它可能会顺手把方块实体建出来
							TileEntity entity = world.getTileEntity(wx, wy, wz);
							if (entity != null) {
								entities.put(key(wx, wy, wz), entity);
								if (rendered != null) rendered.add(entity);
							}
						}
					}
				}
			}
		}

		for (int dz = 0; dz < SIZE; dz++) {
			int wz = originZ + dz;
			for (int dx = 0; dx < SIZE; dx++) {
				int wx = originX + dx;
				int slot = (((wx >> 4) - cx0) << 2) | ((wz >> 4) - cz0);
				Chunk chunk = chunks[slot];
				biomes[dz * SIZE + dx] = chunk != null
					? chunk.getBiomeGenForWorldCoords(wx & 15, wz & 15, manager)
					: manager.getBiomeGenAt(wx, wz);
			}
		}

		if (nonAir == 0) return EMPTY;
		return unsafe ? UNSAFE : READY;
	}

	private static long key(int x, int y, int z) {
		return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
	}

	private int index(int x, int y, int z) {
		int dx = x - originX;
		int dy = y - originY;
		int dz = z - originZ;
		if (dx < 0 || dx >= SIZE || dy < 0 || dy >= SIZE || dz < 0 || dz >= SIZE) throw Outside.INSTANCE;
		return (dy * SIZE + dz) * SIZE + dx;
	}

	@Override
	public Block getBlock(int x, int y, int z) {
		if (y < 0 || y >= HEIGHT) return Blocks.air;
		return blocks[index(x, y, z)];
	}

	@Override
	public TileEntity getTileEntity(int x, int y, int z) {
		long key = key(x, y, z);
		TileEntity entity = entities.get(key);
		if (entity != null || entities.containsKey(key)) return entity;
		// 没拷到：方块本来就没有 TE 就没事，有的话只有游戏线程答得上来
		if (y < 0 || y >= HEIGHT || !getBlock(x, y, z).hasTileEntity()) return null;
		throw Outside.INSTANCE;
	}

	/**
	 * {@code World.getSavedLightValue}：y 夹到 [0,255]，再读那个位置的 nibble。
	 */
	private int light(int x, int y, int z, boolean sky) {
		if (y < 0) y = 0;
		if (y >= HEIGHT) y = HEIGHT - 1;
		int i = index(x, y, z);
		return sky ? skyLight[i] & 255 : blockLight[i] & 255;
	}

	/**
	 * {@code World.getSkyBlockTypeBrightness}：y 的处理、无天空维度、邻接光照规则全部照抄。
	 */
	private int brightness(int x, int y, int z, boolean sky) {
		if (sky && noSky) return 0;
		if (y < 0) y = 0;
		if (y >= HEIGHT) return sky ? 15 : 0;
		if (getBlock(x, y, z).getUseNeighborBrightness()) {
			int best = light(x, y + 1, z, sky);
			best = Math.max(best, light(x + 1, y, z, sky));
			best = Math.max(best, light(x - 1, y, z, sky));
			best = Math.max(best, light(x, y, z + 1, sky));
			best = Math.max(best, light(x, y, z - 1, sky));
			return best;
		}
		return light(x, y, z, sky);
	}

	@Override
	public int getLightBrightnessForSkyBlocks(int x, int y, int z, int emitted) {
		int sky = brightness(x, y, z, true);
		int block = brightness(x, y, z, false);
		if (block < emitted) block = emitted;
		return sky << 20 | block << 4;
	}

	@Override
	public int getBlockMetadata(int x, int y, int z) {
		if (y < 0 || y >= HEIGHT) return 0;
		return metadata[index(x, y, z)];
	}

	@Override
	public boolean isAirBlock(int x, int y, int z) {
		return getBlock(x, y, z).getMaterial() == Material.air;
	}

	@Override
	public BiomeGenBase getBiomeGenForCoords(int x, int z) {
		int dx = x - originX;
		int dz = z - originZ;
		if (dx < 0 || dx >= SIZE || dz < 0 || dz >= SIZE) throw Outside.INSTANCE;
		return biomes[dz * SIZE + dx];
	}

	@Override
	public int getHeight() {
		return HEIGHT;
	}

	@Override
	public boolean extendedLevelsInChunkCache() {
		return false;
	}

	@Override
	public int isBlockProvidingPowerTo(int x, int y, int z, int side) {
		Block block = getBlock(x, y, z);
		return block.isProvidingStrongPower(this, x, y, z, side);
	}
}

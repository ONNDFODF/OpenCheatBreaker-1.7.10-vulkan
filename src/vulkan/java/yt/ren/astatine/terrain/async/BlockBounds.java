package yt.ren.astatine.terrain.async;

import net.minecraft.block.Block;

/**
 * 方块 bounds 按线程隔离 —— 照着 luka-vulkan 的 {@code BlockBounds} 移植，但把 luka 的
 * {@code AsyncBoundsPlugin}（ASM 改写 GETFIELD/PUTFIELD）换成了直接改源码。
 *
 * <h2>为什么必须隔离</h2>
 * 1.7.10 里一个方块的形状就存在 {@code Block} 实例的六个 public 字段里
 * （{@code minX minY minZ maxX maxY maxZ}），而画一个方块是「先按位置把形状写进这六个字段，再读回来」：
 * <pre>
 *   RenderBlocks.renderBlockByRenderType → block.setBlockBoundsBasedOnState(...)  // 写
 *                                        → setRenderBoundsFromBlock(block)       // 读
 * </pre>
 * 游戏线程同时在用同一批字段做碰撞/射线检测，所以两个线程同时画「同一个方块类的不同位置」会互相踩。
 * 比如楼梯：worker 刚把 {@code maxY=0.5} 写进去，游戏线程紧接着为另一个坐标的楼梯写成 {@code maxY=1.0}，
 * worker 读回来就是错的 —— 表现是随机的缺面/多余面。
 *
 * <h2>做法</h2>
 * 每个 {@code Block} 实例自带半保留 {@code double[SLOTS*7]}：6 个 bounds + 1 个「这套副本有效」标记。
 * <ul>
 *   <li>游戏线程：读写真正的字段（{@code rawGet/rawSet}），和改造前完全一致；</li>
 *   <li>worker 线程：读写自己 slot 里的副本，第一次碰这个方块时从真字段拷一份。</li>
 * </ul>
 *
 * <p>为什么「随便什么时候拷都是对的」：每一条会画方块的路径都会先
 * {@code setBlockBoundsBasedOnState}（也就是先写）再读，所以位置相关的形状一定会被 worker 自己覆盖；
 * 而形状固定的方块（石头、木板……）字段构造后就不再变。
 *
 * <p>另外游戏线程每次写共享字段时会把所有 slot 的「有效」标记清掉，worker 下次用到这个方块会重新拷一份
 * —— 这样即使物品栏渲染（{@code renderBlockAsItem} 会把 bounds 改成物品形状）动过共享字段，
 * worker 拿到的也和游戏线程自己读到的是同一份值，不会出现「副本比真值还旧」的状态。
 */
public final class BlockBounds {
	/** 能持有自己 bounds 副本的 worker 数；worker n 用 slot n。 */
	public static final int SLOTS = 4;

	/** 6 个 bounds + 1 个标记。 */
	private static final int STRIDE = 7;

	private BlockBounds() {
	}

	private static double get(Block block, int index) {
		Thread thread = Thread.currentThread();
		if (thread instanceof MeshThread) {
			double[] slots = block.astatine$slots();
			int base = ((MeshThread) thread).astatine$slot() * STRIDE;
			if (slots[base + 6] == 0.0) fill(block, slots, base);
			return slots[base + index];
		}
		return block.astatine$rawGet(index);
	}

	private static void set(Block block, int index, double value) {
		Thread thread = Thread.currentThread();
		if (thread instanceof MeshThread) {
			double[] slots = block.astatine$slots();
			int base = ((MeshThread) thread).astatine$slot() * STRIDE;
			if (slots[base + 6] == 0.0) fill(block, slots, base);
			slots[base + index] = value;
			return;
		}
		block.astatine$rawSet(index, value);
		// 共享字段变了：所有 worker 的副本失效，下次用到时重拷（见类注释最后一段）
		double[] slots = block.astatine$slots();
		for (int slot = 0; slot < SLOTS; slot++) {
			slots[slot * STRIDE + 6] = 0.0;
		}
	}

	private static void fill(Block block, double[] slots, int base) {
		for (int i = 0; i < 6; i++) {
			slots[base + i] = block.astatine$rawGet(i);
		}
		slots[base + 6] = 1.0;
	}

	// 由 Block 的 getter/setter 调用：getN 对应第 N 个字段（0 minX … 5 maxZ）。
	public static double get0(Block block) { return get(block, 0); }
	public static double get1(Block block) { return get(block, 1); }
	public static double get2(Block block) { return get(block, 2); }
	public static double get3(Block block) { return get(block, 3); }
	public static double get4(Block block) { return get(block, 4); }
	public static double get5(Block block) { return get(block, 5); }
	public static void set0(Block block, double value) { set(block, 0, value); }
	public static void set1(Block block, double value) { set(block, 1, value); }
	public static void set2(Block block, double value) { set(block, 2, value); }
	public static void set3(Block block, double value) { set(block, 3, value); }
	public static void set4(Block block, double value) { set(block, 4, value); }
	public static void set5(Block block, double value) { set(block, 5, value); }
}

package yt.ren.astatine.terrain.async;

/**
 * 标记一个 meshing worker 线程 —— 照着 luka-vulkan 的 {@code MeshThread} 移植。
 *
 * <p>{@link BlockBounds} 每次读写方块 bounds 都要问一句「我现在是不是在 worker 上」，
 * 从游戏最早创建方块那一刻就开始了，所以这个接口刻意不引用任何渲染类。
 */
public interface MeshThread {
	/** 这个 worker 在 {@link BlockBounds} 里的槽位号（0..SLOTS-1），它独占自己那套 bounds 副本。 */
	int astatine$slot();
}

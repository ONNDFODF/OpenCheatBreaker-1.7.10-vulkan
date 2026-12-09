package yt.ren.astatine.terrain.async;

/**
 * worker 的 {@code Tessellator.draw()} 把顶点交给谁 —— 照着 luka-vulkan 的 {@code CaptureSink} 移植。
 *
 * <p>{@code Tessellator} 自己持有一个 {@link CaptureSink} 字段（每个 worker 一个 Tessellator、一个 sink），
 * 所以分流不再看静态的 {@code SectionCapture.active}：worker 的 Tessellator 永远只往自己的工作区写，
 * 游戏线程的 {@code Tessellator.instance} 字段为 null，走原来的 GL 路径 / 游戏线程的捕获。
 */
public interface CaptureSink {
	/** @param vertices {@code Tessellator.rawBuffer} @param ints 已写入的 int 个数（8 int = 1 顶点 = 32 字节） */
	void append(int[] vertices, int ints);
}

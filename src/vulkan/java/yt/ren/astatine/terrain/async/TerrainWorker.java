package yt.ren.astatine.terrain.async;

import net.minecraft.client.renderer.Tessellator;
import yt.ren.astatine.terrain.SectionCapture;

/**
 * 一个 meshing worker —— 照着 luka-vulkan 的 {@code TerrainWorker} 移植。
 *
 * <p>它独占三样东西，所以多个 worker 并行跑不会互相踩：
 * <ul>
 *   <li>自己的 {@link SectionCapture}（顶点 sink、每层的 written/capacity、给 native 的两张表）；</li>
 *   <li>自己的 {@link Tessellator}（1.7.10 的构造函数是 public，不用 luka 的 {@code TesselatorInvoker}），
 *       并在构造时把 {@code terrainSink} 指向上面那个 SectionCapture，
 *       于是 {@code Tessellator.draw()} 直接把顶点交给 worker 自己的 sink；</li>
 *   <li>自己的 {@link MeshThread} 槽位号，{@code Block.setBlockBoundsBasedOnState} 写的就是这个槽位的副本。</li>
 * </ul>
 *
 * <p>{@code RenderBlocks} 在每次构建时新建（{@code SectionCapture.run} 里），它持有的世界引用是
 * {@link SectionSnapshot}，所以看不到实时世界。
 */
public final class TerrainWorker extends Thread implements MeshThread {
	/** 这个 worker 在 {@link BlockBounds} 里的槽位。 */
	final int slot;
	/** 这个 worker 专用的 Tessellator（顶点缓冲 1<<18 个 int = 32768 个顶点，不够会自动翻倍）。 */
	final Tessellator tessellator;
	/** 这个 worker 专用的捕获状态。 */
	final SectionCapture capture;

	TerrainWorker(int slot) {
		super("Astatine terrain " + slot);
		this.slot = slot;
		setDaemon(true);
		setPriority(Thread.NORM_PRIORITY - 1);
		this.capture = new SectionCapture();
		this.tessellator = new Tessellator(1 << 18);
		this.tessellator.terrainSink = this.capture;
	}

	@Override
	public int astatine$slot() {
		return slot;
	}

	@Override
	public void run() {
		TerrainWorkers.loop(this);
	}

	/** 建一个 section：跑方块渲染器，顶点由 {@link SectionCapture} 收进 native。 */
	void mesh(TerrainWorkers.Job job) {
		capture.captureSnapshot(job.snapshot, tessellator, job.x, job.y, job.z, job.version);
	}
}

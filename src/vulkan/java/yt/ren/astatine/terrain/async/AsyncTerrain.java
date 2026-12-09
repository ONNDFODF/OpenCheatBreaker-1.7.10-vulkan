package yt.ren.astatine.terrain.async;

/**
 * 地形异步 meshing 的总开关 —— 照着 luka-vulkan 的 {@code AsyncSwitch} 移植。
 *
 * <p>只在启动时读一次系统属性、不引用任何游戏类，所以 {@code Block} 的静态初始化早期就能查它。
 *
 * <p>关闭方式：{@code -Dastatine.terrain.async=false}。关掉之后
 * {@link yt.ren.astatine.terrain.TerrainRenderer#schedule()} 走原来的同步路径，
 * 所有 section 仍在游戏线程上 {@code SectionCapture.capture}，行为和改造前一模一样。
 */
public final class AsyncTerrain {
	/** 默认开；{@code -Dastatine.terrain.async=false} 关掉。 */
	public static final boolean ENABLED =
		!"false".equalsIgnoreCase(System.getProperty("astatine.terrain.async", "true"));

	/** 探针输出（{@code [terrain-async]} 那行），跟 TerrainPerf 一起由 {@code -Dastatine.trace=true} 打开。 */
	public static final boolean TRACE = Boolean.getBoolean("astatine.trace");

	/** worker 线程数上限；{@link BlockBounds#SLOTS} 是硬上限（每个 slot 一套 bounds 副本）。 */
	public static final int MAX_WORKERS = BlockBounds.SLOTS;

	/**
	 * worker 数：默认 {@code min(4, 核数 - 1)}，可以用 {@code -Dastatine.terrain.workers=N} 指定。
	 * <p>
	 * 不减太多：meshing 是纯 CPU 的，但真正抢的是游戏线程之外的核；留一个核给游戏线程/驱动。
	 */
	public static final int WORKERS = workers();

	private AsyncTerrain() {
	}

	private static int workers() {
		int configured = Integer.getInteger("astatine.terrain.workers", 0);
		if (configured > 0) return Math.min(configured, MAX_WORKERS);
		int cores = Runtime.getRuntime().availableProcessors();
		return Math.max(1, Math.min(MAX_WORKERS, cores - 1));
	}
}

package yt.ren.astatine.terrain.async;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import net.minecraft.world.World;

/**
 * 地形 section 的 meshing 线程池 —— 照着 luka-vulkan 的 {@code TerrainWorkers} 移植。
 *
 * <p>游戏线程把 section 需要的东西拷成 {@link SectionSnapshot} 然后入队；一个 {@link TerrainWorker}
 * 在 worker 线程上把它跑成顶点，交给 native 的 mesher（native 那边本来就接受任意线程送来的结果：
 * {@code meshCaptured} 只用 {@code thread_local} 的 scratch，staging 分配和结果队列各自有锁）。
 *
 * <p>留在游戏线程上的：
 * <ul>
 *   <li>native 标记为 urgent 的 section（玩家脚下方块改了）；</li>
 *   <li>快照里出现必须在游戏线程画的方块（活塞头）；</li>
 *   <li>提交失败/队列满/worker 建挂了的 section —— 这些在游戏线程重建，
 *       所以 native 那边「派发出去的每个 section 都会有结果」这个前提永远成立。</li>
 * </ul>
 *
 * <p>构建期间持读锁；游戏线程在图集重织、以及地形清空/重建时拿写锁（顺带丢掉队列）。
 */
public final class TerrainWorkers {
	/** {@link #submit} 的结果：已经交给 worker。 */
	public static final int SUBMITTED = 0;
	/** {@link #submit} 的结果：全空气，调用方直接 {@code Native.terrainSkipEmpty}。 */
	public static final int EMPTY = 1;
	/** {@link #submit} 的结果：别交给 worker，调用方自己建（不安全/队列满/开关关）。 */
	public static final int REFUSED = 2;

	/** 一个待建任务。 */
	static final class Job {
		final int x;
		final int y;
		final int z;
		final int version;
		final int epoch;
		final SectionSnapshot snapshot;

		Job(int x, int y, int z, int version, int epoch, SectionSnapshot snapshot) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.version = version;
			this.epoch = epoch;
			this.snapshot = snapshot;
		}
	}

	/** worker 建挂了的 section 在游戏线程重建。 */
	public interface Retry {
		void build(int x, int y, int z, int version);
	}

	private static final LinkedBlockingQueue<Job> QUEUE = new LinkedBlockingQueue<Job>();
	private static final ConcurrentLinkedQueue<Job> FAILED = new ConcurrentLinkedQueue<Job>();
	private static final ConcurrentLinkedQueue<SectionSnapshot> SPARE = new ConcurrentLinkedQueue<SectionSnapshot>();
	private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock();

	private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
	private static final AtomicLong QUEUED = new AtomicLong();
	private static final AtomicLong DONE = new AtomicLong();
	private static final AtomicLong FALLBACK = new AtomicLong();
	private static final AtomicLong REJECTED = new AtomicLong();
	private static final AtomicLong EMPTIES = new AtomicLong();
	private static final AtomicLong UNSAFE = new AtomicLong();
	private static final AtomicLong BROKEN = new AtomicLong();
	private static final AtomicLong ASYNC_NANOS = new AtomicLong();
	private static final AtomicLong ASYNC_MAX = new AtomicLong();

	private static volatile int epoch;
	private static volatile boolean errorLogged;
	private static TerrainWorker[] workers;
	private static volatile boolean usable;
	private static boolean decided;
	private static int probes;

	private TerrainWorkers() {
	}

	/** 能不能把 section 丢给 worker：开关打开、且没开 shader pack（shader 那条路会动全局状态）。 */
	public static boolean active() {
		if (!decided) {
			decided = true;
			usable = AsyncTerrain.ENABLED && !net.optifine.Config.isShaders();
			if (AsyncTerrain.ENABLED && !usable) {
				System.out.println("[terrain-async] off: a shader pack is loaded (ShadersTess 会动全局状态)");
			}
			if (usable) start();
		}
		return usable;
	}

	private static void start() {
		int count = AsyncTerrain.WORKERS;
		TerrainWorker[] started = new TerrainWorker[count];
		for (int i = 0; i < count; i++) {
			started[i] = new TerrainWorker(i);
		}
		workers = started;
		for (TerrainWorker worker : started) {
			worker.start();
		}
		System.out.println("[terrain-async] started " + count + " mesh worker(s), queue capacity " + (count * 3));
	}

	/** 现在还能塞几个 section 进队列。 */
	public static int room() {
		TerrainWorker[] started = workers;
		if (started == null) return 0;
		return Math.max(0, started.length * 3 - IN_FLIGHT.get());
	}

	/**
	 * 游戏线程：把 section 拷成快照交给 worker。
	 *
	 * @return {@link #SUBMITTED} / {@link #EMPTY} / {@link #REFUSED}
	 */
	public static int submit(World world, int x, int y, int z, int version) {
		if (room() <= 0) {
			REJECTED.incrementAndGet();
			return REFUSED;
		}
		SectionSnapshot snapshot = SPARE.poll();
		if (snapshot == null) snapshot = new SectionSnapshot();
		int outcome;
		try {
			outcome = snapshot.fill(world, x, y, z, null);
		} catch (Throwable error) {
			// 拷贝阶段抛了（世界正好在拆 chunk 之类的）：退回游戏线程，别把异常吞掉
			SPARE.offer(snapshot);
			BROKEN.incrementAndGet();
			logOnce("copying a section failed", error);
			return REFUSED;
		}
		if (outcome == SectionSnapshot.EMPTY) {
			SPARE.offer(snapshot);
			EMPTIES.incrementAndGet();
			return EMPTY;
		}
		if (outcome != SectionSnapshot.READY) {
			SPARE.offer(snapshot);
			UNSAFE.incrementAndGet();
			return REFUSED;
		}
		QUEUED.incrementAndGet();
		IN_FLIGHT.incrementAndGet();
		QUEUE.offer(new Job(x, y, z, version, epoch, snapshot));
		return SUBMITTED;
	}

	/** worker 线程的主循环。 */
	static void loop(TerrainWorker worker) {
		while (true) {
			Job job;
			try {
				job = QUEUE.take();
			} catch (InterruptedException interrupted) {
				continue;
			}
			boolean failed = false;
			LOCK.readLock().lock();
			try {
				if (job.epoch != epoch) continue;   // 地形已经清空：没人在等这个 section
				long started = System.nanoTime();
				try {
					worker.mesh(job);
					long took = System.nanoTime() - started;
					ASYNC_NANOS.addAndGet(took);
					long max = ASYNC_MAX.get();
					if (took > max) ASYNC_MAX.compareAndSet(max, took);
					DONE.incrementAndGet();
				} catch (Throwable error) {
					logOnce("building a section on a worker failed; it and any later failure are built on the game thread", error);
					failed = true;
				}
			} finally {
				LOCK.readLock().unlock();
				// 失败的快照要等游戏线程重建完才回收（retryFailed 里还回去）
				if (failed) FAILED.offer(job);
				else SPARE.offer(job.snapshot);
				IN_FLIGHT.decrementAndGet();
			}
		}
	}

	/** 游戏线程每帧一次：把 worker 建挂了的 section 重建掉，顺手放开图集重织期间拿的写锁。 */
	public static void retryFailed(Retry retry) {
		releaseStitchLock();
		Job job;
		while ((job = FAILED.poll()) != null) {
			FALLBACK.incrementAndGet();
			if (job.epoch == epoch) retry.build(job.x, job.y, job.z, job.version);
			SPARE.offer(job.snapshot);
		}
	}

	/** 地形要清空/重建了：等正在跑的构建结束，然后丢掉整个队列。 */
	public static void reset() {
		if (workers == null) return;
		LOCK.writeLock().lock();
		try {
			epoch++;
			Job job;
			while ((job = QUEUE.poll()) != null) {
				IN_FLIGHT.decrementAndGet();
				SPARE.offer(job.snapshot);
			}
			while ((job = FAILED.poll()) != null) {
				SPARE.offer(job.snapshot);
			}
		} finally {
			LOCK.writeLock().unlock();
		}
	}

	/** 图集要重织了：worker 在读 sprite，等它们停下来。 */
	public static void pauseForStitch() {
		if (workers == null || LOCK.isWriteLockedByCurrentThread()) return;
		try {
			if (!LOCK.writeLock().tryLock(2, TimeUnit.SECONDS)) {
				System.out.println("[terrain-async] workers still busy at an atlas stitch (2s)");
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	/** 写锁由游戏线程每帧在 {@link #retryFailed} 里放开，所以图集重织那头不用管方法出口。 */
	private static void releaseStitchLock() {
		while (LOCK.isWriteLockedByCurrentThread()) LOCK.writeLock().unlock();
	}

	private static void logOnce(String message, Throwable error) {
		if (errorLogged) return;
		errorLogged = true;
		System.out.println("[terrain-async] " + message);
		error.printStackTrace(System.out);
	}

	/** 探针：{@code [terrain-async] room=… queued=… done=… fallback=… workers=…}，每 120 帧一条。 */
	public static void probe(int frame) {
		if (!AsyncTerrain.TRACE || frame % 120 != 0) return;
		TerrainWorker[] started = workers;
		int count = started == null ? 0 : started.length;
		long done = DONE.get();
		long nanos = ASYNC_NANOS.get();
		probes++;
		System.out.println("[terrain-async] room=" + room() + " queued=" + QUEUED.get() + " done=" + done
			+ " fallback=" + FALLBACK.get() + " workers=" + count
			+ " inflight=" + IN_FLIGHT.get() + " rejected=" + REJECTED.get() + " empty=" + EMPTIES.get()
			+ " unsafe=" + UNSAFE.get() + " broken=" + BROKEN.get()
			+ " avgUs=" + (done == 0 ? 0 : nanos / done / 1000L) + " maxUs=" + (ASYNC_MAX.get() / 1000L)
			+ " probes=" + probes);
	}
}

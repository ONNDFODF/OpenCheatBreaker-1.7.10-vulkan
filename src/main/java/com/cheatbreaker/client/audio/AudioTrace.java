package com.cheatbreaker.client.audio;

import java.io.FileOutputStream;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 音频变调链路的耗时探针，只在 {@code -Dastatine.trace=true} 时工作，默认完全关闭（只多几次静态 boolean 判断）。
 *
 * <p>除了分位统计，还回答"声音卡住"这类问题需要的两个量：
 *
 * <ul>
 *   <li>{@code gap} —— 两次 {@code play()} 之间的间隔。{@code CommandThread} 是串行的，一次 {@code Clip.open}
 *       拖多久，后面所有音效就排队多久，{@code gap} 会直接把这段等待暴露出来。
 *   <li>{@code onePass} —— {@code attachBuffer} 有没有一步装到位（只 open 一次）。失败就说明又走了"先装原速、
 *       再装变调"的两遍路，那就是一次白送的 {@code Clip.open}。
 * </ul>
 *
 * <p>{@code -Dastatine.trace.verbose=true} 时逐条打印每次 {@code attach} / {@code play}，用于对着某一次卡顿看现场；
 * 不加这个属性只出分位报告，避免日志本身变成新的 I/O 负担。
 */
final class AudioTrace {
	private static final boolean ON = Boolean.getBoolean("astatine.trace");
	private static final boolean VERBOSE = Boolean.getBoolean("astatine.trace.verbose");
	private static final int CAPACITY = 256;
	private static final PrintStream SINK = openSink();

	/** 每份样本：重采样耗时、重新 attach 耗时、play() 整体耗时、距上次 play() 的间隔。 */
	private static final long[] RESAMPLE_NS = new long[CAPACITY];
	private static final long[] ATTACH_NS = new long[CAPACITY];
	private static final long[] PLAY_NS = new long[CAPACITY];
	private static final long[] GAP_NS = new long[CAPACITY];
	private static int count;
	/** 命中的解释器线程名，用来确认跑在哪条线程上。 */
	private static final Set<String> THREADS = new LinkedHashSet<>();
	/** 累计计数（不受报告清空影响）。 */
	private static long total;
	private static long resampled;
	/**
	 * {@code super.attachBuffer} 的累计调用次数 —— 也就是 {@code Mixer.getLine + Clip.close/open} 的次数。
	 */
	private static long attachCalls;
	/** attachBuffer 一步装到位（省掉第二次 open）的次数，以及它本来会多付一次 open 的机会数。 */
	private static long onePass;
	private static long onePassChances;

	/** 上一次 play() 的开始时刻，按线程分开记（CommandThread 和 StreamThread 互不干扰）。 */
	private static final ThreadLocal<long[]> LAST_PLAY = ThreadLocal.withInitial(() -> new long[1]);
	/** 最近一次 {@link PitchResampler#at} 是否命中缓存，供 {@link #attachLog} 用。 */
	private static final ThreadLocal<Boolean> LAST_HIT = ThreadLocal.withInitial(() -> Boolean.FALSE);

	static {
		if (ON) {
			Runtime.getRuntime().addShutdownHook(new Thread(AudioTrace::report, "AudioTrace-report"));
			emit("enabled (capacity=" + CAPACITY + (VERBOSE ? ", verbose" : "") + ")");
		}
	}

	private AudioTrace() {
	}

	static boolean on() {
		return ON;
	}

	/** 进 {@code play()} 时调一次，返回距本线程上一次 {@code play()} 开始的纳秒数（第一次返回 0）。 */
	static long enterPlay() {
		if (!ON) {
			return 0L;
		}
		long now = System.nanoTime();
		long[] box = LAST_PLAY.get();
		long gap = box[0] == 0L ? 0L : now - box[0];
		box[0] = now;
		return gap;
	}

	/** 记一次 {@link PitchResampler#at} 的命中情况。 */
	static void noteCacheHit(boolean hit) {
		if (!ON) {
			return;
		}
		LAST_HIT.set(hit);
	}

	/** 记一次 attachBuffer 预判的结果。 */
	static void onePassHit(boolean hit) {
		if (!ON) {
			return;
		}
		synchronized (AudioTrace.class) {
			onePassChances++;
			if (hit) {
				onePass++;
			}
		}
	}

	/** 记一次真实的 {@code Mixer.getLine + Clip.close/open}。 */
	static void attachCall() {
		if (!ON) {
			return;
		}
		synchronized (AudioTrace.class) {
			attachCalls++;
		}
	}

	/** 逐条打印一次 attach（只在 {@code -Dastatine.trace.verbose} 下）。 */
	static void attachLog(Object channel, float pitch, long openNs) {
		if (!VERBOSE) {
			return;
		}
		emit(String.format(Locale.ROOT, "attach ch=%x pitch=%.3f cached=%s open=%.0fus",
				System.identityHashCode(channel), pitch, LAST_HIT.get(), openNs / 1000.0));
	}

	/** 逐条打印一次 play（只在 {@code -Dastatine.trace.verbose} 下）。 */
	static void playLog(Object channel, float pitch, float attached, long gapNs, boolean didResample) {
		if (!VERBOSE) {
			return;
		}
		emit(String.format(Locale.ROOT, "play   ch=%x pitch=%.3f attached=%.3f did=%s gap=%.1fms",
				System.identityHashCode(channel), pitch, attached, didResample, gapNs / 1_000_000.0));
	}

	/**
	 * 记一次 {@code play()} 的实际开销。
	 *
	 * @param resampleNs 重采样本身的耗时，没做重采样传 0
	 * @param attachNs   重新 {@code attachBuffer} 的耗时，没做传 0
	 * @param playNs     {@code play()} 从头到尾的耗时
	 * @param gapNs      距本线程上一次 {@code play()} 开始的间隔
	 * @param didResample 这一次是否真的做了重采样
	 */
	static void record(long resampleNs, long attachNs, long playNs, long gapNs, boolean didResample) {
		if (!ON) {
			return;
		}
		synchronized (AudioTrace.class) {
			total++;
			if (didResample) {
				resampled++;
			}
			if (THREADS.size() < 4) {
				THREADS.add(Thread.currentThread().getName());
			}
			if (count == CAPACITY) {
				reportLocked();
			}
			RESAMPLE_NS[count] = resampleNs;
			ATTACH_NS[count] = attachNs;
			PLAY_NS[count] = playNs;
			GAP_NS[count] = gapNs;
			count++;
		}
	}

	/** 收尾：把没打满的那份也打出来。 */
	static void report() {
		if (!ON) {
			return;
		}
		synchronized (AudioTrace.class) {
			reportLocked();
			emit(String.format(Locale.ROOT,
					"total play() calls=%d, resampled=%d, clip.open calls=%d (%.2f per play), one-pass %d/%d, threads=%s",
					total, resampled, attachCalls, total == 0 ? 0.0 : attachCalls / (double) total,
					onePass, onePassChances, THREADS));
		}
	}

	private static void reportLocked() {
		if (count == 0) {
			return;
		}
		int n = count;
		emit("---- " + n + " samples ----");
		print("resample", Arrays.copyOf(RESAMPLE_NS, n));
		print("attach  ", Arrays.copyOf(ATTACH_NS, n));
		print("play()  ", Arrays.copyOf(PLAY_NS, n));
		print("gap     ", Arrays.copyOf(GAP_NS, n));
		emit(String.format(Locale.ROOT, "cumulative: play()=%d, resampled=%d, threads=%s, %s",
				total, resampled, THREADS, PitchResampler.cacheSummary()));
		count = 0;
	}

	private static void print(String label, long[] samples) {
		Arrays.sort(samples);
		long sum = 0;
		int nonZero = 0;
		for (long v : samples) {
			sum += v;
			if (v > 0) {
				nonZero++;
			}
		}
		double avg = sum / (double) samples.length / 1000.0;
		double p50 = samples[samples.length / 2] / 1000.0;
		double p99 = samples[(int) Math.min(samples.length - 1, Math.round(samples.length * 0.99))] / 1000.0;
		double max = samples[samples.length - 1] / 1000.0;
		emit(String.format(Locale.ROOT, "%s avg=%9.1fus p50=%9.1fus p99=%9.1fus max=%9.1fus hit=%d/%d",
				label, avg, p50, p99, max, nonZero, samples.length));
	}

	/** 同时进 stdout 和文件：stdout 方便直接看，文件方便被 Gradle 的输出冲掉后还能捞回来。 */
	private static void emit(String message) {
		String line = "[audio-trace] " + message;
		System.out.println(line);
		if (SINK != null && SINK != System.out) {
			SINK.println(line);
		}
	}

	private static PrintStream openSink() {
		if (!ON) {
			return null;
		}
		try {
			String path = System.getProperty("astatine.trace.file", "audio-trace.log");
			return new PrintStream(new FileOutputStream(path, true), true, "UTF-8");
		} catch (Throwable ignored) {
			return System.out;
		}
	}
}

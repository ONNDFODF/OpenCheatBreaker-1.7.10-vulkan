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
 * <p>要回答的问题：
 *
 * <ul>
 *   <li>{@code applyPitch()} 到底在哪个线程上跑（游戏线程 / Paulscode 的 CommandThread / 其它）
 *   <li>一次 {@code play()} 里重采样占多少、重新 {@code attachBuffer}（{@code Clip.open}）占多少
 *   <li>挖方块 20 下这种量级下总共触发多少次、分布长什么样
 * </ul>
 *
 * <p>样本攒够 {@link #CAPACITY} 条就打一份分位报告并清空，JVM 退出时再补最后一份。
 *
 * <p>除了 {@code System.out}，报告还会追加到 {@code -Dastatine.trace.file}（默认工作目录下的
 * {@code audio-trace.log}）—— 从 Gradle 的 {@code runGame} 启动时 stdout 会被构建输出冲掉，文件更保险。
 */
final class AudioTrace {
	private static final boolean ON = Boolean.getBoolean("astatine.trace");
	private static final int CAPACITY = 256;
	private static final PrintStream SINK = openSink();

	/** 每份样本：重采样耗时、重新 attach 耗时、play() 整体耗时。 */
	private static final long[] RESAMPLE_NS = new long[CAPACITY];
	private static final long[] ATTACH_NS = new long[CAPACITY];
	private static final long[] PLAY_NS = new long[CAPACITY];
	private static int count;
	/** 命中的解释器线程名，用来确认跑在哪条线程上。 */
	private static final Set<String> THREADS = new LinkedHashSet<>();
	/** 累计计数（不受报告清空影响）。 */
	private static long total;
	private static long resampled;
	/**
	 * {@code super.attachBuffer} 的累计调用次数 —— 也就是 {@code Mixer.getLine + Clip.close/open} 的次数。
	 * 每次播放只该有一次（除了 channel 的第一次，那时还没测出设备有没有 SAMPLE_RATE），
	 * 用它来证明 {@link PatchedChannelJavaSound#attachBuffer} 的一步到位真的省掉了第二次 open。
	 */
	private static long attachCalls;
	/** attachBuffer 一步装到位（省掉第二次 open）的次数，以及它本来会多付一次 open 的机会数。 */
	private static long onePass;
	private static long onePassChances;

	static {
		if (ON) {
			Runtime.getRuntime().addShutdownHook(new Thread(AudioTrace::report, "AudioTrace-report"));
			emit("enabled (capacity=" + CAPACITY + ")");
		}
	}

	private AudioTrace() {
	}

	static boolean on() {
		return ON;
	}

	/**
	 * 记一次 {@code play()} 的实际开销。
	 *
	 * @param resampleNs 重采样本身的耗时，没做重采样传 0
	 * @param attachNs   重新 {@code attachBuffer} 的耗时，没做传 0
	 * @param playNs     {@code play()} 从头到尾的耗时
	 * @param didResample 这一次是否真的做了重采样
	 */
	static void record(long resampleNs, long attachNs, long playNs, boolean didResample) {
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
			emit(String.format(Locale.ROOT, "total play() calls=%d, resampled=%d, clip.open calls=%d (%.2f per play), one-pass %d/%d, threads=%s",
					total, resampled, attachCalls, total == 0 ? 0.0 : attachCalls / (double) total, onePass, onePassChances, THREADS));
		}
	}

	/** 记一次 attachBuffer 预判成功（只 open 一次就装上变调后的缓冲）。 */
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

	private static void reportLocked() {
		if (count == 0) {
			return;
		}
		int n = count;
		emit("---- " + n + " samples ----");
		print("resample", Arrays.copyOf(RESAMPLE_NS, n));
		print("attach  ", Arrays.copyOf(ATTACH_NS, n));
		print("play()  ", Arrays.copyOf(PLAY_NS, n));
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


package com.cheatbreaker.client.audio;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.sound.sampled.AudioFormat;

import paulscode.sound.SoundBuffer;

/**
 * 按 pitch 对一次性音效做线性插值重采样。
 *
 * <p>为什么需要它：Paulscode 的 {@code LibraryJavaSound} 把 pitch 交给
 * {@code javax.sound.sampled.FloatControl.Type.SAMPLE_RATE} 实现（见 {@code ChannelJavaSound.setPitch}）：
 *
 * <pre>
 * public void setPitch(float value) {
 *     if (sampleRateControl == null) return;   // ← 设备没这条 control 就直接放弃，不报错
 *     ...
 * }
 * </pre>
 *
 * <p>而 line 有没有这条 control 取决于音频设备/驱动：走 Realtek 扬声器时通常有，走 GPU 的 HDMI/DP
 * 音频端点（A 卡笔记本常见默认输出）时常常没有 —— 于是所有一次性音效都按原速播放。
 * 挖方块请求的是 {@code stepSound.getFrequency() * 0.8F}，按 1.0 播出来就是"升调"。
 * 音乐听不出问题，因为 {@code CodecJOrbis} 与 {@code CodecWav} 里 pitch 出现 0 次，音乐本来就不参与变调。
 *
 * <p>只处理 16 位 PCM（1.7.10 的音效全是这个）；其它格式原样返回，宁可不变调也不要播坏。
 *
 * <p><b>结果按 {@code (原始 SoundBuffer, pitch)} 缓存</b>。Paulscode 的 {@code Library.bufferMap} 让同一个
 * ogg 的所有 {@code Source} 共享同一个 {@code SoundBuffer} 实例，而一次性音效的 pitch 来自
 * {@code SoundPoolEntry}（写死的常量），所以同一对 (buffer, pitch) 在整局游戏里会被反复要求 —— 挖 100 下
 * 就是同一份数据算 100 遍。缓存后除了第一次，后面全是查表。
 *
 * <p>缓存用 identity 比较 {@code SoundBuffer}（该类没覆写 equals，默认就是 identity，这里显式写死，
 * 免得哪天它改了 equals 让缓存串味），并用访问序 LRU 封顶，避免反复进世界/换资源包时把解码后的
 * 大对象一直攥在堆里。
 */
final class PitchResampler {
	private static final boolean ENABLED = !"off".equalsIgnoreCase(System.getProperty("cb.audio.pitch", "on"));
	/** 重采样后允许的最大字节数：超过就放弃（一个音效最多 8 MB，够 0.5 倍速翻倍后的余量）。 */
	private static final int MAX_BYTES = 8 << 20;
	/** 缓存条目数上限。一次只能播几十个音效，32 条足够覆盖常驻的那些。 */
	private static final int CACHE_ENTRIES = 32;
	/** 单条缓存允许的最大字节数（2 MB）；更大的（超长音效）只算不存，别把堆撑爆。 */
	private static final int CACHE_ENTRY_BYTES = 2 << 20;

	private static final Map<Key, SoundBuffer> CACHE = Collections.synchronizedMap(
			new LinkedHashMap<Key, SoundBuffer>(CACHE_ENTRIES * 2, 0.75f, true) {
				@Override
				protected boolean removeEldestEntry(Map.Entry<Key, SoundBuffer> eldest) {
					return size() > CACHE_ENTRIES;
				}
			});

	/** 统计（只读，给 {@link AudioTrace} 报命中率用）。 */
	private static long requests;
	private static long hits;

	private PitchResampler() {
	}

	static boolean enabled() {
		return ENABLED;
	}

	/**
	 * 返回按 {@code pitch} 重采样后的缓冲；条件不满足时返回 {@code null}，调用方保持原样播放。
	 *
	 * <p>{@code pitch > 1} 变高变短（跳步读），{@code pitch < 1} 变低变长（插值补点）。
	 *
	 * <p>返回的 {@code SoundBuffer} 可能来自缓存、会被多个 channel 同时用来 {@code Clip.open} ——
	 * {@code Clip.open} 自己会把数据复制进 native 缓冲，所以共享是安全的，调用方不要去改 {@code audioData}。
	 */
	static SoundBuffer at(SoundBuffer source, float pitch) {
		if (!ENABLED || !resamplable(source, pitch)) return null;

		Key key = new Key(source, pitch);
		synchronized (CACHE) {
			requests++;
			SoundBuffer cached = CACHE.get(key);
			if (cached != null) {
				hits++;
				AudioTrace.noteCacheHit(true);
				return cached;
			}
		}
		AudioTrace.noteCacheHit(false);

		SoundBuffer computed = compute(source, pitch);
		if (computed != null && computed.audioData.length <= CACHE_ENTRY_BYTES) {
			CACHE.put(key, computed);
		}
		return computed;
	}

	/** 打印并重置缓存命中率统计。 */
	static String cacheSummary() {
		synchronized (CACHE) {
			String summary = String.format("resampler cache: entries=%d, requests=%d, hits=%d", CACHE.size(), requests, hits);
			requests = 0;
			hits = 0;
			return summary;
		}
	}

	private static boolean resamplable(SoundBuffer source, float pitch) {
		if (source == null || source.audioData == null || source.audioFormat == null) return false;
		if (!(pitch > 0.01f) || !(pitch < 100.0f) || Math.abs(pitch - 1.0f) < 0.01f) return false;
		AudioFormat format = source.audioFormat;
		if (format.getSampleSizeInBits() != 16 || format.isBigEndian()) return false;
		int channels = format.getChannels();
		return channels >= 1 && channels <= 2;
	}

	private static SoundBuffer compute(SoundBuffer source, float pitch) {
		AudioFormat format = source.audioFormat;
		int channels = format.getChannels();
		byte[] input = source.audioData;
		int frameBytes = 2 * channels;
		int frames = input.length / frameBytes;
		if (frames < 2) return null;

		int outFrames = Math.max(2, Math.round(frames / pitch));
		long bytes = (long) outFrames * frameBytes;
		if (bytes <= 0 || bytes > MAX_BYTES) return null;

		byte[] output = new byte[(int) bytes];
		for (int i = 0; i < outFrames; i++) {
			double position = i * (double) pitch;
			int index = (int) position;
			double fraction = position - index;
			if (index >= frames - 1) {
				// 尾巴上 position 会越过最后一个样本（pitch<1 时最后一帧尤其明显）。
				// 夹到帧末并令 fraction=1，等价于"保持最后一个样本"；
				// 直接夹 index 而不动 fraction 会让 fraction 大于 1 —— 那是外推，会削波。
				index = frames - 2;
				fraction = 1.0;
			}
			int from = index * frameBytes;
			int to = from + frameBytes;
			int at = i * frameBytes;
			for (int channel = 0; channel < channels; channel++) {
				short a = readShort(input, from + channel * 2);
				short b = readShort(input, to + channel * 2);
				int value = (int) Math.round(a + (b - a) * fraction);
				if (value > 32767) value = 32767;
				if (value < -32768) value = -32768;
				output[at + channel * 2] = (byte) (value & 0xFF);
				output[at + channel * 2 + 1] = (byte) ((value >> 8) & 0xFF);
			}
		}
		return new SoundBuffer(output, format);
	}

	private static short readShort(byte[] data, int at) {
		return (short) ((data[at] & 0xFF) | (data[at + 1] << 8));
	}

	/** 缓存键：(原始缓冲 identity, pitch 位模式)。 */
	private static final class Key {
		private final SoundBuffer buffer;
		private final float pitch;
		private final int hash;

		Key(SoundBuffer buffer, float pitch) {
			this.buffer = buffer;
			this.pitch = pitch;
			this.hash = System.identityHashCode(buffer) * 31 + Float.floatToIntBits(pitch);
		}

		@Override
		public boolean equals(Object other) {
			if (this == other) return true;
			if (!(other instanceof Key)) return false;
			Key that = (Key) other;
			return this.buffer == that.buffer && Float.floatToIntBits(this.pitch) == Float.floatToIntBits(that.pitch);
		}

		@Override
		public int hashCode() {
			return this.hash;
		}
	}
}

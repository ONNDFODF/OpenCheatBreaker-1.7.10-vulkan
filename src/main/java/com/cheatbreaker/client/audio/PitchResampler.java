package com.cheatbreaker.client.audio;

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
 */
final class PitchResampler {
	private static final boolean ENABLED = !"off".equalsIgnoreCase(System.getProperty("cb.audio.pitch", "on"));
	/** 重采样后允许的最大字节数：超过就放弃（一个音效最多 8 MB，够 0.5 倍速翻倍后的余量）。 */
	private static final int MAX_BYTES = 8 << 20;

	private PitchResampler() {
	}

	static boolean enabled() {
		return ENABLED;
	}

	/**
	 * 返回按 {@code pitch} 重采样后的缓冲；条件不满足时返回 {@code null}，调用方保持原样播放。
	 *
	 * <p>{@code pitch > 1} 变高变短（跳步读），{@code pitch < 1} 变低变长（插值补点）。
	 */
	static SoundBuffer at(SoundBuffer source, float pitch) {
		if (!ENABLED || source == null || source.audioData == null || source.audioFormat == null) return null;
		if (!(pitch > 0.01f) || !(pitch < 100.0f) || Math.abs(pitch - 1.0f) < 0.01f) return null;
		AudioFormat format = source.audioFormat;
		if (format.getSampleSizeInBits() != 16 || format.isBigEndian()) return null;
		int channels = format.getChannels();
		if (channels < 1 || channels > 2) return null;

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
			if (index >= frames - 1) index = frames - 2;
			double fraction = position - index;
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
}

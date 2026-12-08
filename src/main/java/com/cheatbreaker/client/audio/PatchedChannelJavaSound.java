package com.cheatbreaker.client.audio;

import javax.sound.sampled.FloatControl;
import javax.sound.sampled.Mixer;

import paulscode.sound.SoundBuffer;
import paulscode.sound.libraries.ChannelJavaSound;

/**
 * {@code ChannelJavaSound} 的替代品，只补一件事：设备没有 {@code SAMPLE_RATE} 控制时，自己按 pitch 重采样。
 *
 * <p>原类的 {@code setPitch} 是
 *
 * <pre>
 * if (sampleRateControl == null) return;   // 静默放弃
 * </pre>
 *
 * <p>{@code sampleRateControl} 是 private 且只在 {@code resetControls()} 里从 line 上找 {@code FloatControl.Type.SAMPLE_RATE}；
 * 拿不到就永远是 null。走 GPU HDMI/DP 音频的机器常常拿不到，于是挖方块（请求 0.8）按 1.0 播 —— 听起来升调，而音乐
 * 不受影响（{@code CodecJOrbis}/{@code CodecWav} 里 pitch 出现 0 次，音乐本来就不变调）。
 *
 * <p>这里不动原 jar，只继承：{@code clip} 和 {@code sourceDataLine} 都是 public，可以直接问它们有没有那条 control。
 */
public class PatchedChannelJavaSound extends ChannelJavaSound {
	/** 只报一次：这条信息是远程判断"到底有没有 control"的唯一依据。 */
	private static boolean reported;
	/** 只在第一次 play 之前重采样：那时 buffer 还没被 line 用起来，重新 attach 是安全的。 */
	private static boolean firstPlayLogged;

	private SoundBuffer original;
	private float pitch = 1.0f;
	/** 已经交给父类的缓冲对应的 pitch；相同就不必重建。 */
	private float attachedPitch = 1.0f;
	private boolean played;

	public PatchedChannelJavaSound(int channelType, Mixer mixer) {
		super(channelType, mixer);
	}

	@Override
	public boolean attachBuffer(SoundBuffer buffer) {
		this.original = buffer;
		this.attachedPitch = 1.0f;
		return super.attachBuffer(buffer);
	}

	@Override
	public void setPitch(float value) {
		this.pitch = value > 0.01f && value < 100.0f ? value : 1.0f;
		// 有 control 的设备仍然走原路（那条路是经过验证的），没有的话父类会静默 return，由下面的 play 兜底
		super.setPitch(this.pitch);
	}

	@Override
	public void play() {
		if (!played) {
			played = true;
			tryRebuild();
		}
		super.play();
	}

	private void tryRebuild() {
		if (original == null || original.audioData == null) return;
		if (Math.abs(pitch - attachedPitch) < 0.01f) return;
		FloatControl control = sampleRateControl();
		if (!reported) {
			reported = true;
			System.out.println("[audio] line exposes FloatControl.SAMPLE_RATE: " + (control != null)
				+ (control != null ? " (the device applies pitch itself)" :
				   " (pitch is resampled by us; without this every one-shot effect plays at its natural pitch)"));
		}
		if (control != null) return; // 设备自己会变调，别叠加两次
		if (!PitchResampler.enabled()) return;
		try {
			SoundBuffer resampled = PitchResampler.at(original, pitch);
			if (resampled != null && super.attachBuffer(resampled)) {
				attachedPitch = pitch;
				if (!firstPlayLogged && Math.abs(pitch - 1.0f) > 0.01f) {
					firstPlayLogged = true;
					System.out.println("[audio] resampled a one-shot effect to pitch " + pitch);
				}
			}
		} catch (Throwable ignored) {
			// 重采样失败就按原速播，不要因为变调把声音搞没
		}
	}

	private FloatControl sampleRateControl() {
		try {
			if (clip != null) return (FloatControl) clip.getControl(FloatControl.Type.SAMPLE_RATE);
			if (sourceDataLine != null) {
				return (FloatControl) sourceDataLine.getControl(FloatControl.Type.SAMPLE_RATE);
			}
		} catch (Throwable ignored) {
			// 设备不认这条 control 时会抛 IllegalArgumentException —— 正是我们要处理的"没有"
		}
		return null;
	}
}

package com.cheatbreaker.client.audio;

import javax.sound.sampled.FloatControl;
import javax.sound.sampled.Mixer;

import paulscode.sound.SoundBuffer;
import paulscode.sound.Source;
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
 * <p>{@code sampleRateControl} 是 private，只在 {@code resetControls()} 里从 line 上找
 * {@code FloatControl.Type.SAMPLE_RATE}；拿不到就永远是 null。走 GPU HDMI/DP 音频的机器常常拿不到，于是挖方块
 * （请求 0.8）按 1.0 播 —— 听起来升调，而音乐不受影响（{@code CodecJOrbis}/{@code CodecWav} 里 pitch 出现 0 次，
 * 音乐本来就不参与变调）。
 *
 * <p><b>一个 channel 会被反复用来播不同的音效</b>，所以判据必须是"<b>当前这个 (buffer, pitch) 组合处理过没有</b>"，
 * 不能用"这个 channel 处理过一次了没有" —— 后者只有每个 channel 的第一个音是对的，之后全部退回原速，
 * 表现就是"刚进世界前几个音正常、后面又升调"。
 *
 * <p>重复 {@code attachBuffer} 是安全的：父类的实现会先 {@code stop()} → {@code flush()} → {@code close()}
 * 旧 clip，再按新 buffer 建一个（已核字节码）。{@code Channel} 也没有 {@code resume}/{@code restart} 这类
 * 绕过 attach/play 的入口。
 *
 * <p><b>能一次 attach 到位的就别 attach 两次。</b>父类那次 {@code attachBuffer} 要
 * {@code Mixer.getLine} + {@code Clip.close} + {@code Clip.open(整段 PCM)}，实测 P50 就有 ~10 ms
 * （{@code -Dastatine.trace} 探针数据），比线性插值本身（0.2~1.2 ms）贵一个数量级；所以
 * {@link #attachBuffer} 在已知"本设备需要自己变调"时会直接装上重采样后的缓冲，让 {@code play()} 里
 * 那次兜底的 {@code applyPitch()} 无事可做。
 */
public class PatchedChannelJavaSound extends ChannelJavaSound {
	/** 库交进来的原始缓冲（未变调）。 */
	private SoundBuffer original;
	/** 调用方要求的 pitch。 */
	private float pitch = 1.0f;
	/** 父类当前缓冲对应的 pitch；1.0 表示就是原始缓冲。 */
	private float attachedPitch = 1.0f;
	/**
	 * 这个 line 是不是"没有 SAMPLE_RATE、必须自己变调"。
	 *
	 * <p>{@code null} = 还没测过：line 是 {@code attachBuffer} 之后才有的，第一次判断不了，
	 * 所以要跑完一次父类 attach 才能读出结论。结论跟着设备走，之后一直复用。
	 */
	private Boolean resampleByHand;
	/** 最近一次 {@code applyPitch()} 里重采样本身花掉的纳秒数，只给 {@link AudioTrace} 用。 */
	private long lastResampleNs;

	public PatchedChannelJavaSound(int channelType, Mixer mixer) {
		super(channelType, mixer);
	}

	@Override
	public boolean attachBuffer(SoundBuffer buffer) {
		// 换了 buffer：之前"已经处理过"的结论作废。channel 是被复用的，这一步必须做。
		this.original = buffer;
		this.attachedPitch = 1.0f;

		if (this.resampleByHand == null) {
			// 第一次：line 还没建，判断不了有没有 SAMPLE_RATE，只能按原样装一次，装完记下结论。
			boolean attached = attachRaw(buffer, PitchResampler.enabled() ? this.pitch : 1.0f);
			if (attached) {
				this.resampleByHand = PitchResampler.enabled() && sampleRateControl() == null;
			}

			return attached;
		}

		if (this.resampleByHand) {
			// 结论已知 + 需要自己变调：直接一步装到位。
			// 读得到最终 pitch 是因为 paulscode 的顺序是 Library.play(Source) 先写 channel.attachedSource
			// 再调 Source.play(Channel) → attachBuffer，而 SoundManager.playSound 的 setPitch 又排在 play 之前。
			float wanted = pendingPitch();
			if (wanted != 0.0f) {
				SoundBuffer pitched = PitchResampler.at(buffer, wanted);
				if (pitched != null && attachRaw(pitched, wanted)) {
					this.attachedPitch = wanted;
					AudioTrace.onePassHit(true);
					return true;
				}
				AudioTrace.onePassHit(false);
			}
		}
		return attachRaw(buffer, this.pitch);
	}

	@Override
	public void newMixer(Mixer mixer) {
		super.newMixer(mixer);
		// 换了设备，"有没有 SAMPLE_RATE"要重新测。
		this.resampleByHand = null;
		this.attachedPitch = 1.0f;
	}

	@Override
	public void setPitch(float value) {
		this.pitch = value > 0.01f && value < 100.0f ? value : 1.0f;
		// 有 control 的设备仍然走原路（那条经过验证）；没有的话父类会静默 return，由 play() 兜底
		super.setPitch(this.pitch);
	}

	@Override
	public void play() {
		long gapNs = AudioTrace.enterPlay();
		long traceStart = AudioTrace.on() ? System.nanoTime() : 0L;
		boolean didResample = applyPitch();
		long traceEnd = AudioTrace.on() ? System.nanoTime() : 0L;
		super.play();
		if (traceStart != 0L) {
			long playNs = traceEnd - traceStart;
			AudioTrace.record(this.lastResampleNs, playNs - this.lastResampleNs, playNs, gapNs, didResample);
			AudioTrace.playLog(this, this.pitch, this.attachedPitch, gapNs, didResample);
		}
	}

	/**
	 * 让父类手里的缓冲和 {@code pitch} 对上。每次 {@code play()} 都跑，所以复用的 channel 不会漏 ——
	 * {@code attachBuffer} 已经一步装到位时这里会直接命中，等于一个 float 比较。
	 *
	 * @return 这一次是否真的做了重采样（只给探针用）
	 */
	private boolean applyPitch() {
		if (AudioTrace.on()) {
			this.lastResampleNs = 0L;
		}
		if (original == null || original.audioData == null) return false;
		if (Math.abs(pitch - attachedPitch) < 0.01f) return false; // 已经是对的了
		if (sampleRateControl() != null) {
			attachedPitch = pitch; // 设备自己有 SAMPLE_RATE，父类已经变调了，别叠加两次
			return false;
		}
		if (!PitchResampler.enabled()) return false;
		boolean didResample = false;
		try {
			// pitch 回到 1.0 时交回原始缓冲，别让上一次的重采样留着
			SoundBuffer want;
			if (Math.abs(pitch - 1.0f) < 0.01f) {
				want = original;
			} else {
				long t0 = AudioTrace.on() ? System.nanoTime() : 0L;
				want = PitchResampler.at(original, pitch);
				if (t0 != 0L) {
					this.lastResampleNs = System.nanoTime() - t0;
					didResample = want != null;
				}
			}
			if (want == null) return didResample;
			if (attachRaw(want, pitch)) {
				attachedPitch = pitch;
			}
		} catch (Throwable ignored) {
			// 重采样/重新 attach 失败就按原速播，不要因为变调把声音搞没
		}
		return didResample;
	}

	/**
	 * 这次播放真正要用的 pitch，返回 0 表示"不需要自己变调，别管"。
	 *
	 * <p>优先读 {@code attachedSource.getPitch()}（新音效的最终值）。{@code attachedSource} 还没绑定时不做预判 ——
	 * 此时手里的 {@link #pitch} 是上一个音效留下的，猜错了就要多付一次 {@code Clip.open}。
	 */
	private float pendingPitch() {
		Source source = this.attachedSource;
		if (source == null) return 0.0f;
		float wanted;
		try {
			wanted = source.getPitch();
		} catch (Throwable ignored) {
			return 0.0f;
		}
		if (!(wanted > 0.01f) || !(wanted < 100.0f)) return 0.0f;
		if (Math.abs(wanted - 1.0f) < 0.01f) return 0.0f; // 原速，不用管
		return wanted;
	}

	/** 真正去动 Java Sound line 的那一步（{@code Mixer.getLine} + {@code Clip.close/open}），顺带给探针计数。 */
	private boolean attachRaw(SoundBuffer buffer, float logPitch) {
		if (!AudioTrace.on()) {
			return super.attachBuffer(buffer);
		}
		long started = System.nanoTime();
		AudioTrace.attachCall();
		boolean ok = super.attachBuffer(buffer);
		AudioTrace.attachLog(this, logPitch, System.nanoTime() - started);
		return ok;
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

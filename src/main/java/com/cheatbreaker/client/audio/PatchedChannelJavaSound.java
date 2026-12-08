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
 */
public class PatchedChannelJavaSound extends ChannelJavaSound {
	/** 诊断：前 40 条全打，之后每 100 条打一条，{@code -Dcb.audio.debug=false} 可关。 */
	private static final boolean DEBUG = !"false".equalsIgnoreCase(System.getProperty("cb.audio.debug", "true"));
	private static final int DEBUG_LIMIT = 40;
	private static final int DEBUG_EVERY = 100;
	private static int debugLines;
	private static int playTotal;
	private static int playRewritten;
	private static boolean controlReported;

	/** 库交进来的原始缓冲（未变调）。 */
	private SoundBuffer original;
	/** 调用方要求的 pitch。 */
	private float pitch = 1.0f;
	/** 父类当前缓冲对应的 pitch；1.0 表示就是原始缓冲。 */
	private float attachedPitch = 1.0f;

	public PatchedChannelJavaSound(int channelType, Mixer mixer) {
		super(channelType, mixer);
	}

	@Override
	public boolean attachBuffer(SoundBuffer buffer) {
		// 换了 buffer：之前"已经处理过"的结论作废。channel 是被复用的，这一步必须做。
		this.original = buffer;
		this.attachedPitch = 1.0f;
		boolean attachedOk = super.attachBuffer(buffer);
		debug("attach", buffer, attachedOk, null);
		return attachedOk;
	}

	@Override
	public void setPitch(float value) {
		this.pitch = value > 0.01f && value < 100.0f ? value : 1.0f;
		// 有 control 的设备仍然走原路（那条经过验证）；没有的话父类会静默 return，由 play() 兜底
		super.setPitch(this.pitch);
	}

	@Override
	public void play() {
		applyPitch();
		super.play();
	}

	/**
	 * 让父类手里的缓冲和 {@code pitch} 对上。每次 {@code play()} 都跑，所以复用的 channel 不会漏。
	 */
	private void applyPitch() {
		if (original == null || original.audioData == null) return;
		if (Math.abs(pitch - attachedPitch) < 0.01f) return; // 已经是对的了
		FloatControl control = sampleRateControl();
		if (!controlReported) {
			controlReported = true;
			System.out.println("[audio] line exposes FloatControl.SAMPLE_RATE: " + (control != null)
				+ (control != null ? " (the device applies pitch itself)" :
				   " (pitch is resampled by us; without this every one-shot effect plays at its natural pitch)"));
		}
		if (control != null) {
			attachedPitch = pitch; // 设备自己变调，别叠加两次
			return;
		}
		if (!PitchResampler.enabled()) return;
		try {
			// pitch 回到 1.0 时交回原始缓冲，别让上一次的重采样留着
			SoundBuffer want = Math.abs(pitch - 1.0f) < 0.01f ? original : PitchResampler.at(original, pitch);
			if (want == null) return;
			boolean attachedOk = super.attachBuffer(want);
			if (attachedOk) {
				attachedPitch = pitch;
			}
			debug("play", want, attachedOk, control);
		} catch (Throwable ignored) {
			// 重采样/重新 attach 失败就按原速播，不要因为变调把声音搞没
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

	private void debug(String what, SoundBuffer buffer, boolean ok, FloatControl control) {
		if (!DEBUG) return;
		boolean counted = "play".equals(what);
		if (counted) {
			playTotal++;
			if (ok) playRewritten++;
			// 前 40 条全打（起动阶段能看清 attach/play 的配对），之后每 100 条打一条：
			// 用户报的是"玩一会儿之后才不对"，只抓开头等于没抓到。
			boolean sample = debugLines < DEBUG_LIMIT || (playTotal % DEBUG_EVERY) == 0;
			if (!sample) return;
		} else if (debugLines >= DEBUG_LIMIT) {
			return;
		}
		debugLines++;
		System.out.println("[audio] " + what
			+ " ch=" + System.identityHashCode(this)
			+ " buffer=" + (buffer == null ? 0 : System.identityHashCode(buffer))
			+ " len=" + (buffer == null || buffer.audioData == null ? 0 : buffer.audioData.length)
			+ " rate=" + (buffer == null || buffer.audioFormat == null ? 0 : (int) buffer.audioFormat.getSampleRate())
			+ " pitch=" + pitch
			+ " applied=" + attachedPitch
			+ " control=" + (control == null ? "no" : "yes")
			+ " ok=" + ok
			+ (counted ? " total=" + playTotal + " rewritten=" + playRewritten : ""));
	}
}

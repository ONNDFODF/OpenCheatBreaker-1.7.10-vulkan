package yt.ren.astatine.compat;

import yt.ren.astatine.Native;

/**
 * 低延迟模式 —— 移植自 luka-vulkan {@code LowLatencyMixin}（上游注在 {@code Minecraft.runGame} 的 HEAD）。
 *
 * <p>做的事：每一趟游戏循环开始时，先等「上一帧的渲染线程命令跑完 + GPU 把这帧画完」，
 * 于是这一帧开始读输入时前面没有任何排队的帧，和 NVIDIA Reflex 一个思路。
 *
 * <p>native 侧本来就有这套（{@code Renderer::latencyWait}：{@code waitIdle()} + 等上一帧的 fence，
 * JNI 也在），本分支只是缺一个调用点。
 *
 * <p><b>这是权衡不是白给</b>：帧队列从「最多 2-3 帧在飞」压到 1 帧，延迟降一个档；
 * 代价是游戏线程/渲染线程/GPU 从流水线变成串行 —— GPU-bound 时几乎不掉帧，
 * CPU 远快于 GPU 时（本分支 500-1000fps 的场景）可能掉 30% 以上。所以默认关，
 * 由 {@code LowLatencyMod}（MODS 面板）控制；{@code -Dastatine.low.latency=true}
 * 或上游的 {@code -Dluka.lowLatency=true} 可以强制打开（排查用）。
 */
public final class LowLatency {
	/** 属性兜底：命令行强制打开（mod 的保存状态仍然有效，但这一项优先）。 */
	private static final boolean FORCED_ON =
		Boolean.getBoolean("astatine.low.latency") || Boolean.getBoolean("luka.lowLatency");

	/** MODS 面板里那个开关的镜像，由 {@code LowLatencyMod} 在 enable/disable 时更新（不每帧查 mod）。 */
	private static volatile boolean enabled;
	/** 只在状态变化时打一行日志，方便从 runGame 的日志里确认到底有没有生效。 */
	private static boolean announced;

	private LowLatency() {
	}

	/** 供 {@code LowLatencyMod} 调用。 */
	public static void setEnabled(boolean on) {
		enabled = on;
		System.out.println("[lowlatency] " + (on ? "on" : "off") + " (mod)");
	}

	public static boolean isEnabled() {
		return FORCED_ON || enabled;
	}

	/**
	 * {@code Minecraft.runGameLoop} 的第一行：每帧一次，在 {@code timer.updateTimer()} 和
	 * {@code runTick()}（读鼠标/键盘）之前。
	 */
	public static void waitForPreviousFrame() {
		if (!FORCED_ON && !enabled) {
			return;
		}
		if (!announced) {
			announced = true;
			System.out.println("[lowlatency] waiting for the previous frame each pass"
				+ (FORCED_ON ? " (forced by property)" : " (mod)"));
		}
		Native.latencyWait();
	}
}

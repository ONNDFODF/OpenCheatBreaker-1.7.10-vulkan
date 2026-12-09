package com.cheatbreaker.client.util;

import com.cheatbreaker.client.mod.impl.OptimizationsMod;
import net.minecraft.client.Minecraft;

/**
 * HUD 数据采样节拍器，对应 Optimizations 的 "HUD Update Tick"。
 *
 * <p>用法：调用方拿一个**采样窗口号**，窗口号变了才重新读数据，其余帧继续用上一次的结果。
 *
 * <pre>
 * long window = HudThrottle.window(this.mc);
 * if (window != this.textWindow || this.cachedText == null) {
 *     this.cachedText = this.getDynamicText();
 *     this.textWindow = window;
 * }
 * </pre>
 *
 * <p>为什么不用"这一帧该不该采样"的布尔值：那需要一个全局的"上次采样"状态，而同一个 tick 里有十几个 HUD
 * 组件各自调用，先调的那个把状态推进了，后面的就全都采不到新值。窗口号是纯函数，每个调用方各自比较，
 * 互不影响。
 *
 * <p>HUD 仍然每帧照常绘制 —— 只有"读状态 / 建列表 / 拼字符串"按窗口做一次。这台客户端是立即模式画的，
 * 跳帧就等于不画，所以不能真的跳过绘制。
 *
 * <p>实测（1280x720，农场场景）：整块 HUD 约 38us/帧（HUD 组件包 24us、快捷栏 10us、血量饥饿 2us）。
 * 其中真正会随每帧变化的只有"内容会变的文字"（FPS/坐标/耐久%），它们每帧拼出新字符串 → 字体缓存每条都要
 * 新建一个 display list + 上传一次 mesh（实测 90 秒 20 万个 list id，建完就删）。按 tick 采样能把这类
 * 重建从每秒几百次压到每秒几次。
 */
public final class HudThrottle {

    private HudThrottle() {
    }

    /**
     * 当前采样窗口号：每 {@code HUD Update Tick} 个世界 tick 变一次。
     *
     * <p>1（默认）= 每个 tick 一个新窗口，也就是 HUD 文字每 tick 最多重算一次（20 次/秒）—— 比"每帧"少两三个
     * 数量级，而屏幕上看起来完全一样，因为底层数值本来就是按 tick 变的。
     */
    public static long window(Minecraft mc) {
        int period = OptimizationsMod.HUD_UPDATE_TICKS;
        if (period < 1) period = 1;
        if (mc == null || mc.theWorld == null) return 0L;
        return mc.theWorld.getTotalWorldTime() / period;
    }

    /** 便捷版：窗口号变了就是 true。 */
    public static boolean due(Minecraft mc, long previousWindow) {
        return window(mc) != previousWindow;
    }
}

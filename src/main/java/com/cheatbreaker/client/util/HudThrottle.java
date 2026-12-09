package com.cheatbreaker.client.util;

import com.cheatbreaker.client.mod.impl.OptimizationsMod;
import net.minecraft.client.Minecraft;

/**
 * HUD 数据采样的节拍器，对应 Optimizations 的 "HUD Update Tick"。
 *
 * <p>语义：**HUD 仍然每帧照常绘制**，只有"读状态 / 建列表 / 拼字符串"这类**采样**动作按 N tick 做一次，
 * 中间帧沿用上一次采样的结果。所以不会出现"跳过一帧 HUD 就没了"的闪烁 —— 这台客户端是立即模式画的，
 * 跳帧就等于不画。世界 tick 计数决定采样时机，所以同一个 tick 内所有调用点答案一致，不会出现半个 HUD 新、
 * 半个 HUD 旧。
 *
 * <p>实测（1280x720，农场场景）：整个 HUD 约 38us/帧，其中 HUD 组件包 24us、快捷栏 10us、血量/饥饿图标 2us，
 * 采样本身只有一两 us —— 也就是说这个开关省的是"数据重建"，不是"绘制"。想省绘制只能上离屏纹理。
 */
public final class HudThrottle {

    private HudThrottle() {
    }

    /** 这一帧该不该重新采样 HUD 数据。N = 1（默认）时永真，等于完全关掉。 */
    public static boolean due(Minecraft mc) {
        int period = OptimizationsMod.HUD_UPDATE_TICKS;
        if (period <= 1) return true;
        if (mc == null || mc.theWorld == null) return true;
        return mc.theWorld.getTotalWorldTime() % period == 0L;
    }
}

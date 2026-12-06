package com.cheatbreaker.client.mod.impl;

import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import yt.ren.astatine.compat.LowLatency;

/**
 * 低延迟模式开关（MODS 面板里的一项）—— 对应 luka-vulkan 的 {@code luka.lowLatency}。
 *
 * <p>打开后每帧开始先等上一帧画完，输入不再排在 1-2 帧后面；代价是帧率（见
 * {@link LowLatency} 的类注释）。默认关，状态跟其它 mod 一样存进 profile 的
 * {@code "Low Latency": { "info": { "state": true/false } }}。
 */
public class LowLatencyMod extends AbstractMod {
    public LowLatencyMod() throws java.io.IOException {
        super("Low Latency");
        this.setEnabledByDefault(false);
        this.setCategories(ModCategory.MISC);
        this.setDescription("Waits for the previous frame before reading input: lower input latency, may cost frame rate.");
        this.setAuthors("luka");
        this.setKeywords("Latency", "Reflex", "Input");
        this.setLabel("Low Latency", 1.0F);
    }

    @Override
    public void onEnable() throws java.io.IOException {
        super.onEnable();
        LowLatency.setEnabled(true);
    }

    @Override
    public void onDisable() {
        super.onDisable();
        LowLatency.setEnabled(false);
    }
}

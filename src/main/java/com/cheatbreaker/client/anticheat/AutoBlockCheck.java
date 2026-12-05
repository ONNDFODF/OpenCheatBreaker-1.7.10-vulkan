package com.cheatbreaker.client.anticheat;

import net.minecraft.entity.player.EntityPlayer;

/**
 * AutoBlock：举着剑还在挥砍，并且这一状态持续了 10 tick 以上。
 *
 * <p>原版用剑格挡（右键）时挥砍动画会被吃掉，而开 AutoBlock 的客户端能一边保持格挡一边
 * 连续挥砍 —— 这两个状态在同一个 tick 里同时为真就是可疑的。
 *
 * <p>从 Meowtils 2.1.0 的 {@code wtf.tatp.meowtils.util.anticheat.checks.AutoBlockCheck} 移植：
 * 那边读 1.8.9 混淆字段 {@code EntityPlayer#ar}（isSwingInProgress）和 {@code bW()}（isBlocking），
 * 这里换成 1.7.10 的同名成员。
 */
public class AutoBlockCheck {
    /** 连续这么多 tick 才判失败，短促的格挡挥砍是正常操作。 */
    public static final int MAX_TICKS = 10;

    private int ticks;

    public void check(EntityPlayer player) {
        this.update(player.isSwingInProgress, player.isBlocking());
    }

    /** 抽出纯逻辑，单测直接喂两个 boolean。 */
    void update(boolean swinging, boolean blocking) {
        if (swinging && blocking) {
            this.ticks++;
        } else {
            this.ticks = 0;
        }
    }

    public boolean failed() {
        return this.ticks > MAX_TICKS;
    }

    public int getTicks() {
        return this.ticks;
    }

    public void reset() {
        this.ticks = 0;
    }
}

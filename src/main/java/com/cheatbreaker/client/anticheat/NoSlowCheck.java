package com.cheatbreaker.client.anticheat;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;

/**
 * NoSlow：一边用物品一边冲刺，而且水平速度没有掉到原版该有的水平。
 *
 * <p>原版使用物品（吃东西、喝药、举盾）会把速度压到两成，并且直接取消冲刺；开 NoSlow 的
 * 客户端能保持冲刺速度。判定用「冲刺 + 正在使用物品 + 没骑乘」当前提，再看水平速度
 * 有没有超过 0.05（速度效果每级再放宽 20%）。
 *
 * <p>从 Meowtils 2.1.0 的 {@code util.anticheat.checks.NoSlowCheck} 移植，阈值和 tick 数一致。
 */
public class NoSlowCheck {
    /** 原版使用物品时的水平速度上限。 */
    public static final double BASE_SPEED = 0.05D;
    /** 连续这么多 tick 超速才判失败。 */
    public static final int MAX_TICKS = 20;

    private int ticks;

    public void check(EntityPlayer player) {
        this.update(
            player.isSprinting(),
            player.isUsingItem(),
            player.isRiding(),
            player.motionX,
            player.motionZ,
            speedAmplifier(player)
        );
    }

    void update(boolean sprinting, boolean usingItem, boolean riding, double motionX, double motionZ, int speedAmplifier) {
        if (!sprinting || !usingItem || riding) {
            this.ticks = 0;
            return;
        }

        double speed = Math.sqrt(motionX * motionX + motionZ * motionZ);
        if (speed > speedThreshold(speedAmplifier)) {
            this.ticks++;
        } else {
            this.ticks = 0;
        }
    }

    /** 速度效果每级把阈值放宽 20%；没有效果返回基础值。 */
    public static double speedThreshold(int speedAmplifier) {
        return speedAmplifier < 0 ? BASE_SPEED : BASE_SPEED * (1.0D + 0.2D * (speedAmplifier + 1));
    }

    private static int speedAmplifier(EntityPlayer player) {
        if (!player.isPotionActive(Potion.moveSpeed)) {
            return -1;
        }

        PotionEffect effect = player.getActivePotionEffect(Potion.moveSpeed);
        return effect == null ? -1 : effect.getAmplifier();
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

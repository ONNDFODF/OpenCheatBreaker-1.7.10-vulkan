package com.cheatbreaker.client.anticheat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;

/**
 * LegitScaffold：搭桥时「快速蹲起 + 同一 tick 前后挥手 + 每次蹲的时长一模一样」。
 *
 * <p>手搭桥的人蹲的时间长短不一；LegitScaffold 这类自动搭桥会把蹲下压到 1~2 tick，
 * 并且在放下方块的同一时刻挥手，连续三次都这么整齐就判失败。判过之后 60 tick 内不重复报。
 *
 * <p>从 Meowtils 2.1.0 的 {@code util.anticheat.checks.LegitScaffoldCheck} 移植，
 * 那边的 map 是 static（整个会话共享），这里改成实例字段 —— 每个玩家一个实例，语义一样。
 */
public class LegitScaffoldCheck {
    /** 报过一次之后这么久以内不再报警。 */
    public static final long COOLDOWN_TICKS = 60L;
    /** 记录最近几次蹲下的时长。 */
    private static final int SAMPLE_SIZE = 5;

    private final Map<UUID, Long> lastCrouchStart = new HashMap<>();
    private final Map<UUID, Long> lastCrouchEnd = new HashMap<>();
    private final Map<UUID, Boolean> wasSneaking = new HashMap<>();
    private final Map<UUID, Long> lastSwingTick = new HashMap<>();
    private final Map<UUID, List<Integer>> crouchDurations = new HashMap<>();
    private final Map<UUID, Long> lastFlagTick = new HashMap<>();
    private final Map<UUID, Boolean> flagged = new HashMap<>();

    public void check(EntityPlayer player, long tick) {
        if (player == null) {
            return;
        }

        UUID id = player.getUniqueID();
        this.trackCrouch(id, tick, player.isSneaking());
        this.trackSwing(id, tick, player.swingProgressInt);
        if (isScaffold(player)) {
            this.evaluate(id, tick);
        }
    }

    /** 低头 60 度以上、站在地上、手里拿着方块。 */
    static boolean isScaffold(boolean hasBlock, float rotationPitch, boolean onGround) {
        return rotationPitch >= 60.0F && onGround && hasBlock;
    }

    private static boolean isScaffold(EntityPlayer player) {
        ItemStack held = player.getHeldItem();
        return isScaffold(held != null && held.getItem() instanceof ItemBlock, player.rotationPitch, player.onGround);
    }

    private void trackCrouch(UUID id, long tick, boolean sneaking) {
        boolean previous = Boolean.TRUE.equals(this.wasSneaking.get(id));
        if (sneaking && !previous) {
            this.lastCrouchStart.put(id, tick);
        } else if (!sneaking && previous) {
            Long start = this.lastCrouchStart.get(id);
            int duration = (int)(tick - (start == null ? tick - 1L : start));
            this.lastCrouchEnd.put(id, tick);

            List<Integer> durations = this.crouchDurations.get(id);
            if (durations == null) {
                durations = new ArrayList<>();
                this.crouchDurations.put(id, durations);
            }

            durations.add(0, duration);
            if (durations.size() > SAMPLE_SIZE) {
                durations.remove(SAMPLE_SIZE);
            }
        }

        this.wasSneaking.put(id, sneaking);
    }

    private void trackSwing(UUID id, long tick, int swingProgressInt) {
        if (swingProgressInt == 1) {
            this.lastSwingTick.put(id, tick);
        }
    }

    private void evaluate(UUID id, long tick) {
        Long startObj = this.lastCrouchStart.get(id);
        Long endObj = this.lastCrouchEnd.get(id);
        if (startObj == null || endObj == null) {
            this.flagged.put(id, false);
            return;
        }

        int crouchDuration = (int)(endObj - startObj);
        Long swingObj = this.lastSwingTick.get(id);
        long swing = swingObj == null ? Long.MIN_VALUE : swingObj;
        List<Integer> durations = this.crouchDurations.containsKey(id) ? this.crouchDurations.get(id) : Collections.<Integer>emptyList();

        if (isScaffoldSequence(crouchDuration, swing, endObj, tick, durations)) {
            Long lastFlag = this.lastFlagTick.get(id);
            if (tick - (lastFlag == null ? 0L : lastFlag) >= COOLDOWN_TICKS) {
                this.flagged.put(id, true);
                this.lastFlagTick.put(id, tick);
                return;
            }
        }

        this.flagged.put(id, false);
    }

    /** 判定主体：蹲 1~2 tick、挥手落在蹲下结束前后 3 tick 内且不超过 10 tick、最近三次蹲都 ≤3 tick。 */
    static boolean isScaffoldSequence(int crouchDuration, long swingTick, long crouchEndTick, long tick, List<Integer> durations) {
        boolean quickCrouch = crouchDuration >= 1 && crouchDuration <= 2;
        boolean swingTiming = swingTick >= crouchEndTick && swingTick <= crouchEndTick + 3L && tick - swingTick <= 10L;
        boolean consistent = durations.size() >= 3
            && durations.get(0) <= 3
            && durations.get(1) <= 3
            && durations.get(2) <= 3;
        return quickCrouch && swingTiming && consistent;
    }

    public boolean failed(UUID id) {
        return Boolean.TRUE.equals(this.flagged.get(id));
    }

    public void reset(UUID id) {
        this.flagged.remove(id);
        this.lastCrouchStart.remove(id);
        this.lastCrouchEnd.remove(id);
        this.wasSneaking.remove(id);
        this.lastSwingTick.remove(id);
        this.crouchDurations.remove(id);
        this.lastFlagTick.remove(id);
    }
}

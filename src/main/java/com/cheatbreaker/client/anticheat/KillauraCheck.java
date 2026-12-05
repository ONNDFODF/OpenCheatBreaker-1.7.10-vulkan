package com.cheatbreaker.client.anticheat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBucketMilk;
import net.minecraft.item.ItemFood;
import net.minecraft.item.ItemPotion;
import net.minecraft.item.ItemStack;

/**
 * KillAura：正在吃东西/喝药却还能挥砍。
 *
 * <p>原版使用消耗品时 {@code swingProgressInt} 不会动，所以「用消耗品超过 6 tick」+
 * 「刚放下消耗品 33 tick 以内」+「正在挥砍」三条同时成立，就是客户端只在本地播放了挥砍。
 * 每个玩家有自己的违规分，攒到 8 才判失败 —— 单 tick 的抖动不算。
 *
 * <p>从 Meowtils 2.1.0 的 {@code util.anticheat.checks.KillauraCheck} 移植。
 */
public class KillauraCheck {
    /** 放下消耗品之后这么久以内还算「刚吃完」。 */
    public static final int EAT_TIMEOUT = 33;
    /** 消耗品要用了这么多 tick 以上才算真的在用。 */
    public static final int MIN_USE_TIME = 6;
    /** 每个玩家攒够这么多违规分才判失败。 */
    public static final int FLAG_LEVEL = 8;

    private final Map<UUID, Integer> useItemTicks = new HashMap<>();
    private final Map<UUID, Integer> lastEatTicks = new HashMap<>();
    private final Map<UUID, Integer> violations = new HashMap<>();
    private boolean failed;

    public void check(EntityPlayer player, EntityPlayer self, long tick) {
        if (player == self || player.isRiding()) {
            return;
        }

        UUID id = player.getUniqueID();
        ItemStack held = player.getHeldItem();
        boolean consumable = held != null && isConsumable(held.getItem());
        int useTime = get(this.useItemTicks, id);

        if (player.isUsingItem() && consumable) {
            useTime++;
            this.useItemTicks.put(id, useTime);
        } else {
            if (useTime > 0) {
                this.lastEatTicks.put(id, (int)tick);
            }

            this.useItemTicks.put(id, 0);
        }

        int sinceLastEat = (int)(tick - get(this.lastEatTicks, id));
        if (evaluate(player.swingProgressInt > 0, useTime, sinceLastEat, consumable)) {
            int level = get(this.violations, id) + 1;
            this.violations.put(id, level);
            if (level >= FLAG_LEVEL) {
                this.failed = true;
            }
        } else {
            int level = get(this.violations, id);
            if (level > 0) {
                this.violations.put(id, level - 1);
            }
        }
    }

    /** 判定主体，抽出来方便单测。 */
    static boolean evaluate(boolean attacking, int useTime, int sinceLastEat, boolean consumable) {
        return attacking && useTime > MIN_USE_TIME && sinceLastEat < EAT_TIMEOUT && consumable;
    }

    /** 吃东西 / 喝药 / 喝奶。 */
    static boolean isConsumable(Item item) {
        return item instanceof ItemFood || item instanceof ItemPotion || item instanceof ItemBucketMilk;
    }

    public boolean failed() {
        return this.failed;
    }

    public int getViolationLevel(UUID id) {
        return get(this.violations, id);
    }

    public void reset() {
        this.failed = false;
        this.useItemTicks.clear();
        this.lastEatTicks.clear();
        this.violations.clear();
    }

    private static int get(Map<UUID, Integer> map, UUID id) {
        Integer value = map.get(id);
        return value == null ? 0 : value;
    }
}

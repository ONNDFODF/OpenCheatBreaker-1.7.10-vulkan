package com.cheatbreaker.client.render;

import com.cheatbreaker.client.CheatBreaker;
import com.cheatbreaker.client.mod.impl.NametagMod;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.Entity;

/**
 * 重叠实体的 nametag 去重。
 *
 * <p>一排人叠在同一个格子里时（大厅、刷怪点、假人堆），每个实体都会画一遍背景板 + 两遍名字 +
 * 两遍 CB 标志，屏幕上却是同一块像素：纯浪费。这里按 0.5 方块的格子做粗粒度去重——同一格
 * 同一帧只让第一个实体画，同格的其余实体直接跳过。0.5 格是刻意的：离得比半格还近的两个名字
 * 本来就读不出来，谁画都一样。
 *
 * <p>同一实体的额外行（Nametag Overrides 的多行名字）仍然照画：格子记的是实体 id，不是布尔值。
 *
 * <p>格子表每帧清空，帧号取 {@link EntityRenderer#frameCount}，所以不会跨帧误伤。
 */
public final class NametagCuller {
    /** 一格 0.5 方块；乘 2 后取整即可。 */
    private static final double CELL_SCALE = 2.0D;
    /** 每个轴 21 位，坐标 ±100 万方块内都不会撞。 */
    private static final long AXIS_MASK = 0x1FFFFFL;

    private static final Long2IntOpenHashMap CELLS = new Long2IntOpenHashMap();
    private static int frame = Integer.MIN_VALUE;

    private NametagCuller() {
    }

    /**
     * 询问这个实体的名字这一帧还能不能画。
     *
     * @return {@code false} 表示同一格子里已经有别的实体画过了，可以整段跳过
     */
    public static boolean allow(Entity entity) {
        if (entity == null) {
            return true;
        }

        NametagMod nametagMod = nametagMod();
        if (nametagMod != null && !nametagMod.cullOverlappingNametags.getBooleanValue()) {
            return true;
        }

        EntityRenderer entityRenderer = Minecraft.getMinecraft().entityRenderer;
        int currentFrame = entityRenderer == null ? 0 : entityRenderer.frameCount;
        if (currentFrame != frame) {
            frame = currentFrame;
            CELLS.clear();
        }

        long cell = cell(entity);
        int owner = CELLS.get(cell);
        if (owner == 0) {
            CELLS.put(cell, entity.getEntityId());
            return true;
        }

        // 同一实体的第 2、3 行名字照常画，只有别的实体才被挡。
        return owner == entity.getEntityId();
    }

    private static long cell(Entity entity) {
        long x = Math.round(entity.posX * CELL_SCALE) & AXIS_MASK;
        long y = Math.round(entity.posY * CELL_SCALE) & AXIS_MASK;
        long z = Math.round(entity.posZ * CELL_SCALE) & AXIS_MASK;
        return (x << 42) | (y << 21) | z;
    }

    private static NametagMod nametagMod() {
        CheatBreaker cheatBreaker = CheatBreaker.getInstance();
        return cheatBreaker == null || cheatBreaker.getModManager() == null ? null : cheatBreaker.getModManager().nametagMod;
    }
}

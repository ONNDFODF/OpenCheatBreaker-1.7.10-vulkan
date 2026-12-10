package com.cheatbreaker.client.mod.impl;

import com.cheatbreaker.client.event.ClientTickEvent;
import com.cheatbreaker.client.mod.AbstractNamedMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.cheatbreaker.client.mod.setting.Setting;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.tileentity.RenderEndPortal;
import net.minecraft.client.renderer.tileentity.TileEntityBeaconRenderer;
import yt.ren.astatine.render.RenderScale;

/**
 * Vulkan 后端的性能开关（渲染器侧的优化项）。
 *
 * <p>这些开关本来只有系统属性（{@code -Dcb.renderScale}、{@code -Dcb.terrain.earlyz}），
 * 但系统属性是启动时读的，玩家在游戏里没法调。这个 mod 把它们接到 CB 的设置界面，
 * 并在每个 client tick 把设置值写回渲染器（值没变时写入是零成本的，见各 setter）。
 *
 * <p>默认值全部等于"不改变现有行为"：
 * <ul>
 *   <li>Render Scale 100% → {@link RenderScale} 的 begin() 直接 return，等于没接这根线；</li>
 *   <li>Terrain Early-Z 开 → solid 层关 alpha test 换 early-Z（默认值与原系统属性一致，改动见 RenderGlobal）。</li>
 * </ul>
 */
public class OptimizationsMod extends AbstractNamedMod {

    /**
     * HUD 数据采样节拍（1 = 每 tick，等于关）。见 {@code com.cheatbreaker.client.util.HudThrottle}：
     * HUD 仍每帧照常绘制，只有"读状态 / 建列表 / 拼字符串"按这个周期做一次，中间帧用上一次的结果。
     *
     * <p>实测（1280x720 农场场景）整块 HUD 约 38us/帧：HUD 组件包 24us、快捷栏 10us、血量饥饿图标 2us，
     * 采样本身只有一两 us。所以这个开关省的是数据重建，不是绘制。
     */
    public static int HUD_UPDATE_TICKS = 1;

    public Setting renderScaleToggle;
    public Setting renderScale;
    public Setting pixelated;
    public Setting terrainEarlyZ;
    public Setting staticBeaconBeam;
    public Setting staticEndPortal;
    public Setting tileDistance;
    public Setting hudUpdateTicks;

    public OptimizationsMod() {
        super("Optimizations");
        this.setCategories(ModCategory.MISC);
        this.renderScaleToggle = new Setting(this, "Render Scale")
            .setDescription("Draws the 3D world at a lower resolution and stretches it up. HUD, text and the first-person hand stay at full resolution. Only helps when the GPU is the bottleneck - on a fast card it costs frames instead.")
            .changeValue(Boolean.getBoolean("cb.renderScale.enabled"));
        this.renderScale = new Setting(this, "Render Scale Amount")
            .setDescription("Percentage used when Render Scale is on. 75% is barely visible, 50% is clearly softer but much cheaper, 25% is blurry.")
            .changeValue((float) Math.max(25, Math.min(100, Integer.getInteger("cb.renderScale", 75))))
            .setRange(25.0F, 100.0F)
            .setUnit("%");
        this.pixelated = new Setting(this, "Pixelated Upscale")
            .setDescription("How the low-resolution world is stretched back up. Off = bilinear (smooth, default). On = nearest (crisp pixels, visible steps). Only matters when Render Scale is on.")
            .changeValue(Boolean.getBoolean("cb.renderScale.nearest"));
        this.terrainEarlyZ = new Setting(this, "Terrain Early-Z")
            .setDescription("Draws the solid terrain layer without the alpha test so the GPU can reject hidden pixels before shading. Turn off if a resource pack shows transparent blocks wrong.")
            .changeValue(RenderGlobal.TERRAIN_EARLY_Z);
        this.staticBeaconBeam = new Setting(this, "Static Beacon Beam")
            .setDescription("Cross-quad beacon beam with a 48 block limit instead of the rotating two-layer one. Cosmetic difference: one texture layer less.")
            .changeValue(TileEntityBeaconRenderer.BAKEPLUS_STATIC_BEAM);
        this.staticEndPortal = new Setting(this, "Static End Portal")
            .setDescription("Two quads instead of the multi-layer end portal. Cosmetic difference: fewer swirl layers.")
            .changeValue(RenderEndPortal.BAKEPLUS_STATIC_PORTAL);
        this.tileDistance = new Setting(this, "Block Entity Distance")
            .setDescription("Stops drawing signs past 24 blocks and chests / ender chests / skulls past 48. Their contents and ticking are untouched.")
            .changeValue(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.TILE_DISTANCE);
        this.hudUpdateTicks = new Setting(this, "HUD Update Tick")
            .setDescription("HUD components resample their values once every N ticks. The HUD still draws every frame and keeps showing the last sampled value in between. 1 = sample every tick (off).")
            .changeValue(1)
            .setRange(1, 20)
            .setUnit("t");
        this.addEventHandler(ClientTickEvent.class, event -> this.apply());

        this.apply();
    }

    /** 把设置写回渲染器。每个 tick 调一次，值没变时各 setter 是空操作。 */
    public void apply() {
        RenderScale.set(this.renderScaleToggle.getBooleanValue() ? Math.round(this.renderScale.getFloatValue()) : 100,
            this.pixelated.getBooleanValue());
        RenderGlobal.TERRAIN_EARLY_Z = this.terrainEarlyZ.getBooleanValue();
        TileEntityBeaconRenderer.BAKEPLUS_STATIC_BEAM = this.staticBeaconBeam.getBooleanValue();
        RenderEndPortal.BAKEPLUS_STATIC_PORTAL = this.staticEndPortal.getBooleanValue();
        net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.TILE_DISTANCE = this.tileDistance.getBooleanValue();
        HUD_UPDATE_TICKS = Math.max(1, Math.min(20, this.hudUpdateTicks.getIntValue()));
    }
}

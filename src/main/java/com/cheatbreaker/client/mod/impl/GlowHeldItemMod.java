package com.cheatbreaker.client.mod.impl;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.cheatbreaker.client.mod.setting.Setting;
import com.cheatbreaker.client.render.DeepGlow;
import com.cheatbreaker.client.render.EdgeGlow;
import com.cheatbreaker.client.render.GlCaps;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.util.ResourceLocation;
import net.optifine.Config;
import org.lwjgl.opengl.GL11;

/**
 * Glow Held Item: the same Deep Glow effect LyricsHud uses for its 3D text, applied to the
 * first person hand and the item in it.
 *
 * <p>Pipeline, identical to LyricsHud:
 * <ol>
 *   <li>{@link DeepGlow#begin()} binds a 1/4 resolution mask framebuffer;</li>
 *   <li>{@code ItemRenderer.renderItemInFirstPerson} runs a second time, writing the hand and
 *       the weapon silhouette into that mask;</li>
 *   <li>{@link DeepGlow#end(float, float, float, float, float)} downsamples / upsamples the mask
 *       and adds the halo back onto the main framebuffer;</li>
 *   <li>the real pass then draws the item on top, so the rim light sits behind the model.</li>
 * </ol>
 *
 * <p>Failure handling mirrors LyricsHud: a disabled module, zero strength, a re-entrant call or
 * an offscreen pass all return {@code false} before touching GL state, and any throwable disables
 * the glow permanently instead of breaking the first person renderer.</p>
 */
public class GlowHeldItemMod extends AbstractMod {
    /** GL_FRAMEBUFFER_BINDING: not exposed by 1.7.10's OpenGlHelper. */
    private static final int FRAMEBUFFER_BINDING = 0x8CA6;

    /** Master switch. */
    public Setting glow;
    /** Brightness, multiplied into the Deep Glow exposure. */
    public Setting glowStrength;
    /** Halo radius, 0..1, same meaning as LyricsHud's Glow Radius. */
    public Setting glowRadius;
    /** Halo tint, ARGB; only RGB is used. */
    public Setting glowColor;
    /** Also glow the bare arm when nothing is held. */
    public Setting emptyHand;
    /** Only glow while using an item (blocking, eating), for a cleaner PvP view. */
    public Setting onlyWhileUsing;
    /** Mask resolution: High = 1/2, Medium = 1/3, Low = 1/4 of the window. */
    public Setting quality;
    /** Rim hugs the outline, Bloom is the wide LyricsHud style halo. */
    public Setting style;

    private final DeepGlow deepGlow = new DeepGlow();
    private final EdgeGlow edgeGlow = new EdgeGlow();
    /** True while the current frame is using the Rim (EdgeGlow) backend. */
    private boolean rimPass;
    /** True while the Shell (in place redraw) pass is running. */
    private boolean shellPass;
    /** GL state saved around the Shell pass. */
    private GlCaps.Saved shellCaps;
    /** Set while the inner mask pass runs, so the hook does not recurse. */
    private boolean maskPass;
    /** SCISSOR_TEST state before the mask pass, restored after the composite. */
    private boolean scissorWasEnabled;

    public GlowHeldItemMod() throws java.io.IOException {
        super("Glow Held Item");
        this.glow = new Setting(this, "Glow")
            .setDescription("Deep Glow halo around the first person hand and held item.")
            .changeValue(true);
        this.glowStrength = new Setting(this, "Glow Strength")
            .setDescription("Glow brightness.")
            .changeValue(0.5F)
            .setRange(0.0F, 3.0F);
        this.glowRadius = new Setting(this, "Glow Radius")
            .setDescription("Halo spread: higher is wider and softer.")
            .changeValue(0.2F)
            .setRange(0.0F, 1.0F);
        this.glowColor = new Setting(this, "Glow Color")
            .setDescription("Halo tint. White keeps the item's own colors.")
            .changeValue(-1)
            .setRange(Integer.MIN_VALUE, Integer.MAX_VALUE);
        this.emptyHand = new Setting(this, "Empty Hand")
            .setDescription("Also glow the bare arm when nothing is held.")
            .changeValue(true);
        this.onlyWhileUsing = new Setting(this, "Only While Using")
            .setDescription("Only glow while blocking or eating, for a cleaner PvP view.")
            .changeValue(false);
        this.quality = new Setting(this, "Quality")
            .setDescription("Mask resolution. High keeps a thin blade crisp, Low is the softest.")
            .changeValue("High")
            .setStringValues("High", "Medium", "Low");
        this.style = new Setting(this, "Style")
            .setDescription("Shell redraws the hand a few times in place (cheapest), Rim is a shader stroke, Bloom is the wide soft halo.")
            .changeValue("Shell")
            .setStringValues("Shell", "Rim", "Bloom");
        this.setIcon(new ResourceLocation("client/icons/mods/ench_sword.png"), 32, 32);
        this.setAuthors("OpenCheatBreaker");
        this.setDescription("Deep Glow rim light on your first person hand and whatever you are holding.");
        this.setCategories(ModCategory.MISC);
        this.setEnabledByDefault(true);
        this.setApplyDefaultColorOnEnable(false);
    }

    /**
     * Called from {@code ItemRenderer.renderItemInFirstPerson} before the real pass. Returns
     * {@code true} when the mask framebuffer is bound and the caller must render one extra pass
     * and then call {@link #endGlowMask()}.
     */
    public boolean beginGlowMask() {
        if (this.maskPass) {
            return false;
        }

        if ("Shell".equals(this.style.getStringValue())) {
            return false;
        }

        Minecraft mc = Minecraft.getMinecraft();
        if (!this.isEnabled() || !this.glow.getBooleanValue() || this.glowStrength.getFloatValue() <= 0.01F) {
            return false;
        }

        if (mc.thePlayer == null) {
            return false;
        }

        if (this.isRimStyle() ? !this.edgeGlow.available() : !this.deepGlow.available()) {
            return false;
        }

        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        if (held != null && held.getItem() == Items.filled_map) {
            // The map renderer draws a fullscreen quad; glowing that would bloom the whole screen.
            return false;
        }

        if (!this.emptyHand.getBooleanValue() && held == null) {
            return false;
        }

        if (this.onlyWhileUsing.getBooleanValue() && !mc.thePlayer.isUsingItem()) {
            return false;
        }

        // Only on the main framebuffer: DeepGlow restores mc.getFramebuffer(), which is wrong
        // inside shader / gbuffer style offscreen passes.
        if (mc.getFramebuffer() == null) {
            return false;
        }

        // Querying the binding is a pipeline sync; only shader packs render into an offscreen target.
        if (Config.isShaders() && GLCompat.glGetInteger(FRAMEBUFFER_BINDING) != mc.getFramebuffer().framebufferObject) {
            return false;
        }

        // glClear honours the scissor box, so a scissor left on by anything earlier would keep
        // last frame's mask alive and show up as a ghost trailing the sword.
        this.scissorWasEnabled = GLCompat.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (this.scissorWasEnabled) {
            GLCompat.glDisable(GL11.GL_SCISSOR_TEST);
        }

        boolean rim = this.isRimStyle();
        try {
            boolean started = rim ? this.edgeGlow.begin(this.maskDownscale()) : this.deepGlow.begin(this.maskDownscale());
            if (!started) {
                this.restoreScissor();
                return false;
            }
        } catch (Throwable throwable) {
            this.restoreScissor();
            if (rim) {
                this.edgeGlow.disable(throwable);
            } else {
                this.deepGlow.disable(throwable);
            }
            return false;
        }

        this.rimPass = rim;
        this.maskPass = true;
        return true;
    }

    /** Blurs the mask into a halo and adds it back onto the main framebuffer. */
    public void endGlowMask() {
        if (!this.maskPass) {
            return;
        }

        this.maskPass = false;
        int color = this.glowColor.getColorValue();
        float r = (color >> 16 & 0xFF) / 255.0F;
        float g = (color >> 8 & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        boolean rim = this.rimPass;
        try {
            if (rim) {
                // Radius drives the stroke width in mask texels; higher also hardens the band.
                float band = 0.75F + this.glowRadius.getFloatValue() * 8.0F;
                float softness = 2.5F + this.glowRadius.getFloatValue() * 2.0F;
                this.edgeGlow.end(r, g, b, this.glowStrength.getFloatValue() * 2.5F, band, softness);
            } else {
                this.deepGlow.end(r, g, b, this.glowStrength.getFloatValue() * 4.0F, this.glowRadius.getFloatValue());
            }
        } catch (Throwable throwable) {
            if (rim) {
                this.edgeGlow.disable(throwable);
            } else {
                this.deepGlow.disable(throwable);
            }
        } finally {
            this.rimPass = false;
            this.restoreScissor();
        }
    }

    private void restoreScissor() {
        if (this.scissorWasEnabled) {
            this.scissorWasEnabled = false;
            GLCompat.glEnable(GL11.GL_SCISSOR_TEST);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Shell style: no framebuffer, no shader, redraw the hand in place   */
    /* ------------------------------------------------------------------ */

    /**
     * Binds the additive state and returns true when the caller must run {@link #renderShells}
     * before the real pass. Everything stays inside the item's own transform, so the glow and the
     * hand can never drift apart and there is no extra framebuffer or fullscreen fill.
     */
    public boolean beginShell() {
        if (this.shellPass || !"Shell".equals(this.style.getStringValue())) {
            return false;
        }

        if (!this.isEnabled() || !this.glow.getBooleanValue() || this.glowStrength.getFloatValue() <= 0.01F) {
            return false;
        }

        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) {
            return false;
        }

        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        if (held != null && held.getItem() == Items.filled_map) {
            return false;
        }

        if (!this.emptyHand.getBooleanValue() && held == null) {
            return false;
        }

        if (this.onlyWhileUsing.getBooleanValue() && !mc.thePlayer.isUsingItem()) {
            return false;
        }

        this.shellCaps = GlCaps.save();
        GLCompat.glDisable(GL11.GL_LIGHTING);
        GLCompat.glDisable(GL11.GL_ALPHA_TEST);
        GLCompat.glEnable(GL11.GL_BLEND);
        // SRC_ALPHA * ONE, not ONE * ONE: the item quad has fully transparent texels and additive
        // blending would add their colour too, turning the whole quad into a white slab.
        GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        GLCompat.glDepthMask(false);
        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        this.shellPass = true;
        return true;
    }

    /** True when the held item renders as a full 3D block model instead of a flat sprite. */
    private boolean isHoldingBlockItem() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) {
            return false;
        }

        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        if (held == null || Block.getBlockFromItem(held.getItem()) == null) {
            return false;
        }

        return RenderBlocks.renderItemIn3d(Block.getBlockFromItem(held.getItem()).getRenderType());
    }

    /** Eight offset redraws. Additive blending turns the overlaps into a rim around the hand. */
    public void renderShells(ItemRenderer itemRenderer, float partialTicks) {
        // View space: at the first person item depth one unit is roughly one screen height, so the
        // offset below maps to a few pixels. Four copies on the outer ring and four on a half
        // radius ring give a smooth rim without a shader.
        float distance = 0.0080F + this.glowRadius.getFloatValue() * 0.0280F;
        if (this.isHoldingBlockItem()) {
            // A 3D block covers a much wider area, so the ring has to grow with it.
            distance *= 1.35F;
        }
        for (int i = 0; i < 8; i++) {
            float d = (i & 1) == 0 ? distance : distance * 0.55F;
            double angle = (Math.PI * 2.0D) * (i / 8.0D);
            GLCompat.glPushMatrix();
            GLCompat.glTranslatef((float)(Math.cos(angle) * d), (float)(Math.sin(angle) * d), 0.0F);
            try {
                itemRenderer.renderItemInFirstPerson(partialTicks);
            } finally {
                GLCompat.glPopMatrix();
            }
        }
    }

    public void endShell() {
        if (!this.shellPass) {
            return;
        }

        this.shellPass = false;
        GLCompat.glDepthMask(true);
        if (this.shellCaps != null) {
            GlCaps.restore(this.shellCaps);
            this.shellCaps = null;
        }
    }

    private boolean isRimStyle() {
        return !"Bloom".equals(this.style.getStringValue());
    }

    private int maskDownscale() {
        String value = this.quality.getStringValue();
        if ("Low".equals(value)) {
            return 4;
        }

        return "Medium".equals(value) ? 3 : 2;
    }

    /** Debug helper: true while the mask pass is running. */
    public boolean isRenderingGlowMask() {
        return this.maskPass;
    }
}
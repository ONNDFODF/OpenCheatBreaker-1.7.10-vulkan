package com.cheatbreaker.client.mod.impl;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.event.ClientTickEvent;
import com.cheatbreaker.client.event.IResourcePackEvent;
import com.cheatbreaker.client.event.SimpleEvent49;
import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.cheatbreaker.client.mod.setting.Setting;
import com.google.common.base.Throwables;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Shader;
import net.minecraft.client.shader.ShaderGroup;
import net.minecraft.client.shader.ShaderUniform;
import net.minecraft.util.ResourceLocation;
import net.optifine.Config;
import org.lwjgl.opengl.GL11;

public class MotionBlurMod extends AbstractMod {
    public Setting blurType;
    public long lastUpdateMillis;
    public Setting applyInMenus;
    public Setting amount;
    public Setting color;

    public MotionBlurMod() throws java.io.IOException {
        super("Motion Blur");
        this.setEnabledByDefault(false);
        if (Config.openGlVendor.contains("NVIDIA")) {
            this.blurType = new Setting(this, "Blur Type").changeValue("Accumulation").setStringValues("Phosphor", "Aggressive", "Accumulation");
        } else {
            this.blurType = new Setting(this, "Blur Type").changeValue("Aggressive").setStringValues("Phosphor", "Aggressive");
        }

        this.applyInMenus = new Setting(this, "Apply In Menus").changeValue(true).setCondition(() -> this.blurType.getValue().equals("Accumulation"));
        this.amount = new Setting(this, "Amount").setDescription("Change the amount of blur intensity.").changeValue(55.0F).setRange(0.0F, 100.0F).setUnit("%");
        this.color = new Setting(this, "Color")
            .setDescription("Change the color of the motion blur.")
            .changeValue(-1)
            .setRange(Integer.MIN_VALUE, Integer.MAX_VALUE)
            .setCondition(() -> this.blurType.getValue().equals("Phosphor"));
        this.setIcon(new ResourceLocation("client/icons/mods/swordblur.png"), 40, 40);
        this.setDescription("Blurs your surroundings while moving.");
        this.setAuthors("Fyu (Original Concept)", "Moonsworth LLC (Aggressive Phosphor), Gabriel Bolonkowski (Accumulation)");
        this.setCategories(ModCategory.MISC);
        this.addEventHandler(ClientTickEvent.class, this::onClientTickEvent);
        this.addEventHandler(IResourcePackEvent.class, this::onIResourcePackEvent);
        this.addEventHandler(SimpleEvent49.class, this::onSimpleEvent49);
    }

    /**
     * 鐪熸浼氱敤鐨勬ā绯婄被鍨嬨€?     *
     * <p>{@code Accumulation} 璧扮殑鏄?{@code glAccum}锛圙L 鐨勭疮绉紦鍐诧級銆俈ulkan 鍚庣娌℃湁杩欐潯璺緞
     * 锛圙LCompat.glAccum 鏄┖瀹炵幇锛夛紝閫夊畠绛変簬浠€涔堥兘涓嶄細鍙戠敓銆傝繖閲屾妸瀹冩槧灏勬垚 {@code Phosphor}锛?     * 鍚屾牱鏄?涓婁竴甯у彔鍒拌繖涓€甯?鐨勬嫋褰憋紝璧扮殑鏄?shader 鐗堟湰锛岃€?shader 鐜板湪鑳界紪璇戜簡銆?     */
    public String effectiveBlurType() {
        String value = String.valueOf(this.blurType.getValue());
        return "Accumulation".equals(value) ? "Phosphor" : value;
    }

    public float getFloatValue() {
        if (Minecraft.getMinecraft().theWorld == null) {
            return 0.0F;
        }

        float f = this.getFloatValue2() * 10.0F;
        if (Minecraft.getMinecraft().currentScreen == null) {
            this.lastUpdateMillis = System.currentTimeMillis();
            f = Math.min(f, 996.0F);
        } else {
            f = Math.min(f, 990.0F);
        }

        long l = System.currentTimeMillis() - this.lastUpdateMillis;
        return l > 10000L ? 0.0F : Math.max(f / 1000.0F, 0.0F);
    }

    public float getFloatValue2() {
        float f = this.amount.getFloatValue() * 0.9F;
        int debugFPS = Minecraft.debugFPS;
        return debugFPS > 200 ? f : (debugFPS > 120 ? 0.5F * f : 0.0F);
    }

    public void onSimpleEvent49(SimpleEvent49 simpleEvent49) {
        if (this.effectiveBlurType().equals("Accumulation")) {
            if (this.applyInMenus.getBooleanValue() || this.mc.currentScreen == null) {
                float floatValue = this.getFloatValue();
                GLCompat.glAccum(259, floatValue);
                GLCompat.glAccum(256, 1.0F - floatValue);
                GLCompat.glAccum(258, 1.0F);
            }
        }
    }

    /**
     * This frame actually has a visible effect?
     *
     * Why this exists: while `theShaderGroup` is non-null, EntityRenderer renders the whole world pass into a
     * full-screen FBO and then runs the post shader -- even when the mix factor is 0, so it is pure waste.
     * getFloatValue() already returns 0 below 120 fps or after 10s without a refresh (see getFloatValue2()),
     * and in that case the shader group should be released. Gate on the effective value, not on the `amount`
     * setting: setting > 0 with effective == 0 is the normal case on a machine that cannot reach 120 fps.
     */
    public boolean isActive() {
        return this.enabled && this.getFloatValue() > 0.0F
            && (this.applyInMenus.getBooleanValue() || this.mc.currentScreen == null);
    }

    public void onClientTickEvent(ClientTickEvent clientTickEvent) {
        if (this.effectiveBlurType().equals("Accumulation")) {
            // effectiveBlurType() maps Accumulation to Phosphor, so this branch is never taken
            return;
        }

        // no visible effect -> release everything: the world pass goes straight into the main picture again
        if (!this.isActive()) {
            if (this.mc.entityRenderer.isShaderActive()) {
                this.mc.entityRenderer.deactivateShader();
                this.postfxLogged = false;
                System.out.println("[postfx] motion blur: inactive, shader group released");
            }
            return;
        }

        if (this.mc.currentScreen == null && !this.mc.entityRenderer.isShaderActive()) {
            this.updateShaderUniforms();
            if (!this.postfxLogged) {
                this.postfxLogged = true;
                System.out.println("[postfx] motion blur: active, world pass goes through an FBO + post shader");
            }
        }
    }

    /** [postfx] state-change log guard. */
    private boolean postfxLogged;
    public void onIResourcePackEvent(IResourcePackEvent resourcePackEvent) {
        this.mc.entityRenderer.deactivateShader();
    }

    public void updateShaderUniforms() {
        this.mc.entityRenderer.reloadMotionBlurShader();
        ShaderGroup shaderGroup = Minecraft.getMinecraft().entityRenderer.getShaderGroup();

        try {
            if (this.mc.entityRenderer.isShaderActive() && this.mc.thePlayer != null) {
                for (Shader shader : shaderGroup.getListShaders()) {
                    ShaderUniform shaderUniform = shader.getShaderManager().getShaderUniform("Phosphor");
                    if (shaderUniform != null) {
                        float f = 1.0F - this.amount.getFloatValue() / 100.0F * 0.9F;
                        if (this.effectiveBlurType().equals("Phosphor")) {
                            f = 0.7F + this.amount.getFloatValue() * 0.95F / 1000.0F * 3.0F - 0.01F;
                        }

                        int n = this.effectiveBlurType().equals("Phosphor") ? this.color.getColorValue() : -1;
                        float f2 = (n >> 16 & 0xFF) / 255.0F;
                        float f3 = (n >> 8 & 0xFF) / 255.0F;
                        float f4 = (n & 0xFF) / 255.0F;
                        shaderUniform.set(f * f2, f * f3, f * f4);
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            Throwables.propagate(e);
        }
    }
}

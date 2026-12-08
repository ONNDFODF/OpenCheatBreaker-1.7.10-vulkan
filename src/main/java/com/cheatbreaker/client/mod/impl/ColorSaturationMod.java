package com.cheatbreaker.client.mod.impl;

import com.cheatbreaker.client.event.ClientTickEvent;
import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.google.common.base.Throwables;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Shader;
import net.minecraft.client.shader.ShaderGroup;

public class ColorSaturationMod extends AbstractMod {
    public void onClientTickEvent(ClientTickEvent clientTickEvent) {
        // Nothing to do per tick. This mod used to call updateShaderUniforms() here, which reloaded the shader
        // group (a new ShaderGroup plus two full-screen FBOs) 20 times a second for a feature whose uniform loop
        // is empty. See updateShaderUniforms().
    }

    public ColorSaturationMod() throws java.io.IOException {
        super("Color Saturation");
        this.setCategories(ModCategory.MISC);
        this.setEnabledByDefault(false);
        this.setLabel("Color Saturation", 1.1F);
        this.setDescription("Allows you to adjust the hue, saturation, brightness, and contrast of your screen.");
        this.addEventHandler(ClientTickEvent.class, this::onClientTickEvent);
    }

    /**
     * Nothing to set: this mod never implemented a uniform (the original body was `for (Shader s : list) { ; }`).
     * Calling EntityRenderer.reloadMotionBlurShader() here used to rebuild the shader group and its two
     * full-screen framebuffers, which is why it is gone: keep the method so callers stay source-compatible.
     */
    public void updateShaderUniforms() {
    }}

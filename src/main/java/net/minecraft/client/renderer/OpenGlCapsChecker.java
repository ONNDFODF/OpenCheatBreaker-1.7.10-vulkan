package net.minecraft.client.renderer;

import yt.ren.astatine.render.GLCapabilities;


public class OpenGlCapsChecker {
    public static boolean checkARBOcclusion() {
        return GLCapabilities.getCapabilities().GL_ARB_occlusion_query;
    }
}

package com.cheatbreaker.client.render;

import yt.ren.astatine.compat.GLCompat;

import net.minecraft.client.renderer.OpenGlHelper;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

/**
 * 移植自 DangoMusic {@code legacy/src/main/kotlin/me/sorihiko/dango/utils/render/GlCaps.kt}。
 *
 * <p>保存 / 恢复几个常用的 GL 开关（雾、光照、透明测试、剔除、深度、裁剪、混合、两层贴图）。
 * 直接改 GL 状态时 MC 的状态缓存不知道，事后它以为状态没变就不会再去设，所以直接改 GL
 * 的地方，画完都用这个原样恢复。
 */
public final class GlCaps {

    private static final int[] CAPS = new int[]{
        GL11.GL_FOG,
        GL11.GL_LIGHTING,
        GL11.GL_ALPHA_TEST,
        GL11.GL_CULL_FACE,
        GL11.GL_DEPTH_TEST,
        GL11.GL_SCISSOR_TEST,
        GL11.GL_BLEND
    };

    private GlCaps() {
    }

    public static final class Saved {
        private final boolean[] flags;
        private final boolean tex0;
        private final boolean tex1;
        private final int activeTex;

        private Saved(boolean[] flags, boolean tex0, boolean tex1, int activeTex) {
            this.flags = flags;
            this.tex0 = tex0;
            this.tex1 = tex1;
            this.activeTex = activeTex;
        }
    }

    public static Saved save() {
        boolean[] flags = new boolean[CAPS.length];

        for (int i = 0; i < CAPS.length; i++) {
            flags[i] = GLCompat.glIsEnabled(CAPS[i]);
        }

        int active = GLCompat.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GLCompat.glActiveTexture(OpenGlHelper.defaultTexUnit);
        boolean t0 = GLCompat.glIsEnabled(GL11.GL_TEXTURE_2D);
        GLCompat.glActiveTexture(OpenGlHelper.lightmapTexUnit);
        boolean t1 = GLCompat.glIsEnabled(GL11.GL_TEXTURE_2D);
        GLCompat.glActiveTexture(active);
        return new Saved(flags, t0, t1, active);
    }

    public static void restore(Saved saved) {
        for (int i = 0; i < CAPS.length; i++) {
            set(CAPS[i], saved.flags[i]);
        }

        GLCompat.glActiveTexture(OpenGlHelper.defaultTexUnit);
        set(GL11.GL_TEXTURE_2D, saved.tex0);
        GLCompat.glActiveTexture(OpenGlHelper.lightmapTexUnit);
        set(GL11.GL_TEXTURE_2D, saved.tex1);
        GLCompat.glActiveTexture(saved.activeTex);
    }

    private static void set(int cap, boolean on) {
        if (on) {
            GLCompat.glEnable(cap);
        } else {
            GLCompat.glDisable(cap);
        }
    }
}

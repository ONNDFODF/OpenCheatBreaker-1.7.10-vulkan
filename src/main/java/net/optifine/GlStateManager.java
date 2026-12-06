package net.optifine;

import yt.ren.astatine.compat.GLCompat;

import java.nio.Buffer;
import java.nio.IntBuffer;
import net.minecraft.client.renderer.OpenGlHelper;
import org.lwjgl.opengl.GL11;

public class GlStateManager {
    public static int activeTextureUnit = 0;
    public static int GL_FRAMEBUFFER = OpenGlHelper.framebuffer;
    public static int GL_RENDERBUFFER = OpenGlHelper.renderbuffer;
    public static int GL_COLOR_ATTACHMENT0 = OpenGlHelper.colorAttachment;
    public static int GL_DEPTH_ATTACHMENT = OpenGlHelper.depthAttachment;

    public static int getActiveTextureUnit() {
        return activeTextureUnit;
    }

    public static void bindTexture(int n) {
        GLCompat.glBindTexture(3553, n);
    }

    public static void deleteTexture(int n) {
        if (n != 0) {
            GLCompat.glDeleteTextures(n);
        }
    }

    public static void deleteTextures(IntBuffer intBuffer) {
        ((Buffer)intBuffer).rewind();

        while (intBuffer.position() < intBuffer.limit()) {
            int n = intBuffer.get();
            deleteTexture(n);
        }

        ((Buffer)intBuffer).rewind();
    }

    public static void setActiveTexture(int n) {
        OpenGlHelper.setActiveTexture(n);
    }

    public static void colorMask(boolean flag, boolean flag2, boolean flag3, boolean flag4) {
        GLCompat.glColorMask(flag, flag2, flag3, flag4);
    }

    public static void enableCull() {
        GLCompat.glEnable(2884);
    }

    public static void disableCull() {
        GLCompat.glDisable(2884);
    }

    public static void enableDepth() {
        GLCompat.glEnable(2929);
    }

    public static void disableDepth() {
        GLCompat.glDisable(2929);
    }

    public static void enableTexture2D() {
        GLCompat.glEnable(3553);
    }

    public static void disableTexture2D() {
        GLCompat.glDisable(3553);
    }

    public static void enableAlpha() {
        GLCompat.glEnable(3008);
    }

    public static void disableAlpha() {
        GLCompat.glDisable(3008);
    }

    public static void enableBlend() {
        GLCompat.glEnable(3042);
    }

    public static void disableBlend() {
        GLCompat.glDisable(3042);
    }

    public static void depthFunc(int n) {
        GLCompat.glDepthFunc(n);
    }

    public static void depthMask(boolean flag) {
        GLCompat.glDepthMask(flag);
    }

    public static void enableLighting() {
        GLCompat.glEnable(2896);
    }

    public static void disableLighting() {
        GLCompat.glDisable(2896);
    }

    public static void color(float f, float f2, float f3, float f4) {
        GLCompat.glColor4f(f, f2, f3, f4);
    }

    public static void color(float f, float f2, float f3) {
        color(f, f2, f3, 1.0F);
    }

    public static void clearColor(float f, float f2, float f3, float f4) {
        GLCompat.glClearColor(f, f2, f3, f4);
    }

    public static void alphaFunc(int n, float f) {
        GLCompat.glAlphaFunc(n, f);
    }

    public static void blendFunc(int n, int n2) {
        GLCompat.glBlendFunc(n, n2);
    }

    public static void setFog(int n) {
        GLCompat.glFogi(2917, n);
    }

    public static void setFogDensity(float f) {
        GLCompat.glFogf(2914, f);
    }

    public static void setFogStart(float f) {
        GLCompat.glFogf(2915, f);
    }

    public static void setFogEnd(float f) {
        GLCompat.glFogf(2916, f);
    }

    public static void shadeModel(int n) {
        GLCompat.glShadeModel(n);
    }

    public static void clear(int n) {
        GLCompat.glClear(n);
    }

    public static void matrixMode(int n) {
        GLCompat.glMatrixMode(n);
    }

    public static void loadIdentity() {
        GLCompat.glLoadIdentity();
    }

    public static void pushMatrix() {
        GLCompat.glPushMatrix();
    }

    public static void popMatrix() {
        GLCompat.glPopMatrix();
    }

    public static void tryBlendFuncSeparate(int n, int n2, int n3, int n4) {
        OpenGlHelper.glBlendFunc(n, n2, n3, n4);
    }

    public static void rotate(float f, float f2, float f3, float f4) {
        GLCompat.glRotatef(f, f2, f3, f4);
    }
}

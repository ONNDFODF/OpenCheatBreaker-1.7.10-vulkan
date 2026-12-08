package yt.ren.astatine.render;

import yt.ren.astatine.Native;

/**
 * 世界 pass 的渲染缩放。native 侧 renderer.cpp:379 已实现缩放与拉伸
 * （建 scaleTarget、切 target、viewport/scissor 按比例换算、结束时拉伸回主画面），
 * 这里只负责调它 —— 不含任何 Java 侧 FBO 逻辑，也不碰 HUD/文字/手。
 *
 * 100% / 0% / externalPass / replayRendering 在 native 内部自动短路（renderer.cpp:381-397），
 * 所以本类只管"该调就调、别漏掉 end"。
 */
public final class RenderScale {
    private static int percent = 100;      // 由设置项 / -Dcb.renderScale 写
    private static boolean nearest;        // 由"Pixelated" / -Dcb.renderScale.nearest 写
    private static boolean active;

    static {
        // -Dcb.renderScale=<25..100>，默认 100（行为与不接这根线完全相同）
        percent = clamp(Integer.getInteger("cb.renderScale", 100));
        // -Dcb.renderScale.nearest=true，默认 false（linear 拉伸）
        nearest = Boolean.getBoolean("cb.renderScale.nearest");
    }

    private RenderScale() {
    }

    private static int clamp(int pct) {
        return Math.max(25, Math.min(100, pct));
    }

    public static void set(int pct, boolean pixelated) {
        percent = clamp(pct);
        nearest = pixelated;
    }

    public static void begin() {
        if (percent >= 100) {
            return; // JNI 内部已有 Renderer::ready() 保护，Java 侧不需要判断原生是否可用
        }
        long picture = GL.framebufferValue(); // 游戏刚绑过 mc.getFramebuffer()
        if (picture == 0L) {
            return; // 窗口直绘：native 侧 picture=null 本来就会短路，这里提前省一次命令
        }
        Native.renderScaleBegin(picture, percent, nearest);
        active = true;
    }

    public static void end() {
        if (!active) {
            return;
        }
        active = false;
        Native.renderScaleEnd();
    }
}

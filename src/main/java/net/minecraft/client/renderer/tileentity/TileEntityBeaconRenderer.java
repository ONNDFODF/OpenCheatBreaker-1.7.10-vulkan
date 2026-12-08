package net.minecraft.client.renderer.tileentity;

import yt.ren.astatine.compat.GLCompat;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBeacon;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.optifine.Config;
import org.lwjgl.opengl.GL11;
import shadersmod.client.Shaders;

public class TileEntityBeaconRenderer extends TileEntitySpecialRenderer {
    public static ResourceLocation beaconBeam = new ResourceLocation("textures/entity/beacon_beam.png");

    /**
     * BakePlus 静态信标光束开关。默认关（本次提交不改变任何画面），验证通过后再改成 true。
     * 打开后 renderTileEntityAt 走下面的十字光束实现；关掉即回退到原实现（renderBeaconBeamVanilla）。
     */
    public static boolean BAKEPLUS_STATIC_BEAM = "true".equals(System.getProperty("cb.bakeplus.beacon"));

    /** 距离门限（格）：相机相对坐标的平方和超过它的平方就直接不画。 */
    private static final double BAKEPLUS_BEAM_RANGE = 48.0D;
    private static final double BAKEPLUS_BEAM_RANGE_SQ = BAKEPLUS_BEAM_RANGE * BAKEPLUS_BEAM_RANGE;

    /** 静态实现只报一次异常，避免每帧刷日志。 */
    private static boolean bakeplusBeamFailureReported;

    public void renderTileEntityAt(TileEntityBeacon tileEntityBeacon, double d, double d2, double d3, float f) {
        if (BAKEPLUS_STATIC_BEAM && !Config.isShaders()) {
            // 距离门限：超出 48 格连 shouldBeamRender() 都不查，直接放弃。
            if (d * d + d2 * d2 + d3 * d3 > BAKEPLUS_BEAM_RANGE_SQ) {
                return;
            }

            // 保留原实现的 hasBeam 判断，放在距离判断之后。
            if (tileEntityBeacon.shouldBeamRender() > 0.0F) {
                try {
                    this.renderBeaconBeamStatic(d, d2, d3);
                    return;
                } catch (Throwable t) {
                    if (!bakeplusBeamFailureReported) {
                        bakeplusBeamFailureReported = true;
                        System.out.println("[bakeplus] beacon failed: " + t);
                    }
                }
            } else {
                return;
            }
        }

        this.renderBeaconBeamVanilla(tileEntityBeacon, d, d2, d3, f);
    }

    /**
     * 原实现（1.7.10 vanilla 的双层旋转光束），行为与替换前逐字一致。
     * 只在开关关闭、开着着色器包、或静态实现抛异常时作为回退路径。
     */
    private void renderBeaconBeamVanilla(TileEntityBeacon tileEntityBeacon, double d, double d2, double d3, float f) {
        float shouldBeamRender = tileEntityBeacon.shouldBeamRender();
        if (shouldBeamRender > 0.0F) {
            if (Config.isShaders()) {
                Shaders.beginBeacon();
            }

            GLCompat.glAlphaFunc(516, 0.1F);
            if (shouldBeamRender > 0.0F) {
                Tessellator instance = Tessellator.instance;
                this.bindTexture(beaconBeam);
                GLCompat.glTexParameterf(3553, 10242, 10497.0F);
                GLCompat.glTexParameterf(3553, 10243, 10497.0F);
                GLCompat.glDisable(2896);
                GLCompat.glDisable(2884);
                GLCompat.glDisable(3042);
                GLCompat.glDepthMask(true);
                OpenGlHelper.glBlendFunc(770, 1, 1, 0);
                float f2 = (float)tileEntityBeacon.getWorld().getTotalWorldTime() + f;
                float f3 = -f2 * 0.2F - MathHelper.floor_float(-f2 * 0.1F);
                byte b = 1;
                double d4 = f2 * 0.025 * (1.0 - (b & 1) * 2.5);
                instance.startDrawingQuads();
                instance.setColorRGBA(255, 255, 255, 32);
                double d5 = b * 0.2;
                double d6 = 0.5 + Math.cos(d4 + (Math.PI * 3.0 / 4.0)) * d5;
                double d7 = 0.5 + Math.sin(d4 + (Math.PI * 3.0 / 4.0)) * d5;
                double d8 = 0.5 + Math.cos(d4 + (Math.PI / 4)) * d5;
                double d9 = 0.5 + Math.sin(d4 + (Math.PI / 4)) * d5;
                double d10 = 0.5 + Math.cos(d4 + (Math.PI * 5.0 / 4.0)) * d5;
                double d11 = 0.5 + Math.sin(d4 + (Math.PI * 5.0 / 4.0)) * d5;
                double d12 = 0.5 + Math.cos(d4 + (Math.PI * 7.0 / 4.0)) * d5;
                double d13 = 0.5 + Math.sin(d4 + (Math.PI * 7.0 / 4.0)) * d5;
                double d14 = 256.0F * shouldBeamRender;
                double d15 = 0.0;
                double d16 = 1.0;
                double d17 = -1.0F + f3;
                double d18 = 256.0F * shouldBeamRender * (0.5 / d5) + d17;
                instance.addVertexWithUV(d + d6, d2 + d14, d3 + d7, d16, d18);
                instance.addVertexWithUV(d + d6, d2, d3 + d7, d16, d17);
                instance.addVertexWithUV(d + d8, d2, d3 + d9, d15, d17);
                instance.addVertexWithUV(d + d8, d2 + d14, d3 + d9, d15, d18);
                instance.addVertexWithUV(d + d12, d2 + d14, d3 + d13, d16, d18);
                instance.addVertexWithUV(d + d12, d2, d3 + d13, d16, d17);
                instance.addVertexWithUV(d + d10, d2, d3 + d11, d15, d17);
                instance.addVertexWithUV(d + d10, d2 + d14, d3 + d11, d15, d18);
                instance.addVertexWithUV(d + d8, d2 + d14, d3 + d9, d16, d18);
                instance.addVertexWithUV(d + d8, d2, d3 + d9, d16, d17);
                instance.addVertexWithUV(d + d12, d2, d3 + d13, d15, d17);
                instance.addVertexWithUV(d + d12, d2 + d14, d3 + d13, d15, d18);
                instance.addVertexWithUV(d + d10, d2 + d14, d3 + d11, d16, d18);
                instance.addVertexWithUV(d + d10, d2, d3 + d11, d16, d17);
                instance.addVertexWithUV(d + d6, d2, d3 + d7, d15, d17);
                instance.addVertexWithUV(d + d6, d2 + d14, d3 + d7, d15, d18);
                instance.draw();
                GLCompat.glEnable(3042);
                OpenGlHelper.glBlendFunc(770, 771, 1, 0);
                GLCompat.glDepthMask(false);
                instance.startDrawingQuads();
                instance.setColorRGBA(255, 255, 255, 32);
                double d19 = 0.2;
                double d20 = 0.2;
                double d21 = 0.8;
                double d22 = 0.2;
                double d23 = 0.2;
                double d24 = 0.8;
                double d25 = 0.8;
                double d26 = 0.8;
                double d27 = 256.0F * shouldBeamRender;
                double d28 = 0.0;
                double d29 = 1.0;
                double d30 = -1.0F + f3;
                double d31 = 256.0F * shouldBeamRender + d30;
                instance.addVertexWithUV(d + d19, d2 + d27, d3 + d20, d29, d31);
                instance.addVertexWithUV(d + d19, d2, d3 + d20, d29, d30);
                instance.addVertexWithUV(d + d21, d2, d3 + d22, d28, d30);
                instance.addVertexWithUV(d + d21, d2 + d27, d3 + d22, d28, d31);
                instance.addVertexWithUV(d + d25, d2 + d27, d3 + d26, d29, d31);
                instance.addVertexWithUV(d + d25, d2, d3 + d26, d29, d30);
                instance.addVertexWithUV(d + d23, d2, d3 + d24, d28, d30);
                instance.addVertexWithUV(d + d23, d2 + d27, d3 + d24, d28, d31);
                instance.addVertexWithUV(d + d21, d2 + d27, d3 + d22, d29, d31);
                instance.addVertexWithUV(d + d21, d2, d3 + d22, d29, d30);
                instance.addVertexWithUV(d + d25, d2, d3 + d26, d28, d30);
                instance.addVertexWithUV(d + d25, d2 + d27, d3 + d26, d28, d31);
                instance.addVertexWithUV(d + d23, d2 + d27, d3 + d24, d29, d31);
                instance.addVertexWithUV(d + d23, d2, d3 + d24, d29, d30);
                instance.addVertexWithUV(d + d19, d2, d3 + d20, d28, d30);
                instance.addVertexWithUV(d + d19, d2 + d27, d3 + d20, d28, d31);
                instance.draw();
                GLCompat.glEnable(2896);
                GLCompat.glEnable(3553);
                GLCompat.glDepthMask(true);
            }

            if (Config.isShaders()) {
                Shaders.endBeacon();
            }
        }
    }

    /**
     * BakePlus 静态信标光束：两组互相垂直的四边形（“十字”），几何一次算好，不再有每帧的旋转、双段、双层。
     * 数值照 luka 的 1.7.10 参考实现：截面 0.30 ~ 0.70、高度 256、v = height * 0.5、alpha 0.72。
     *
     * @param d  方块中心的相机相对 X（就是 renderTileEntityAt 传进来的 d）
     * @param d2 方块中心的相机相对 Y
     * @param d3 方块中心的相机相对 Z
     */
    private void renderBeaconBeamStatic(double d, double d2, double d3) {
        Tessellator tessellator = Tessellator.instance;
        // 进来时的 GL 状态，finally 里原样还回去，否则会污染后面的实体/方块渲染。
        boolean cullEnabled = GLCompat.glIsEnabled(2884);        // GL_CULL_FACE
        boolean lightingEnabled = GLCompat.glIsEnabled(2896);    // GL_LIGHTING
        boolean textureEnabled = GLCompat.glIsEnabled(3553);     // GL_TEXTURE_2D
        boolean blendEnabled = GLCompat.glIsEnabled(3042);       // GL_BLEND
        boolean depthMask = GLCompat.glGetBoolean(2930);         // GL_DEPTH_WRITEMASK
        boolean startedQuads = false;

        GLCompat.glPushMatrix();
        try {
            GLCompat.glDisable(2896);                            // GL_LIGHTING
            GLCompat.glDisable(2884);                            // GL_CULL_FACE：十字的两面都要看见
            GLCompat.glEnable(3553);                             // GL_TEXTURE_2D
            GLCompat.glEnable(3042);                             // GL_BLEND
            GLCompat.glBlendFunc(770, 1);                        // GL_SRC_ALPHA, GL_ONE
            GLCompat.glDepthMask(false);
            this.bindTexture(beaconBeam);
            GLCompat.glTexParameterf(3553, 10242, 10497.0F);     // GL_TEXTURE_WRAP_S = GL_REPEAT（v 到 128，必须 repeat）
            GLCompat.glTexParameterf(3553, 10243, 10497.0F);     // GL_TEXTURE_WRAP_T = GL_REPEAT

            double min = 0.30D;
            double max = 0.70D;
            int height = 256;
            double bottom = d2;
            double top = d2 + height;
            double v = height * 0.5D;

            tessellator.startDrawingQuads();
            startedQuads = true;
            tessellator.setColorRGBA_F(1.0F, 1.0F, 1.0F, 0.72F);
            // 第一组：沿 X 轴的一个竖直面，z 固定在方块中心。
            addBeaconBeamPlane(tessellator, d + min, d3 + 0.5D, d + max, d3 + 0.5D, bottom, top, v);
            // 第二组：旋转 90°，沿 Z 轴的一个竖直面，x 固定在方块中心。
            addBeaconBeamPlane(tessellator, d + 0.5D, d3 + min, d + 0.5D, d3 + max, bottom, top, v);
            tessellator.draw();
            startedQuads = false;
        } finally {
            if (startedQuads) {
                // 顶点写到一半抛异常：把 Tessellator 复位。否则回退的原实现会在 startDrawingQuads() 里
                // 撞上 "Already tesselating!"，把一次渲染错误放大成崩溃。
                tessellator.isDrawing = false;
                tessellator.reset();
            }
            GLCompat.glDepthMask(depthMask);
            if (blendEnabled) {
                GLCompat.glEnable(3042);                         // GL_BLEND
                GLCompat.glBlendFunc(770, 771);                  // 标准世界混合：GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA
            } else {
                GLCompat.glDisable(3042);
            }
            GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            if (cullEnabled) {
                GLCompat.glEnable(2884);
            } else {
                GLCompat.glDisable(2884);
            }
            if (lightingEnabled) {
                GLCompat.glEnable(2896);
            } else {
                GLCompat.glDisable(2896);
            }
            if (textureEnabled) {
                GLCompat.glEnable(3553);
            } else {
                GLCompat.glDisable(3553);
            }
            GLCompat.glPopMatrix();
        }
    }

    /**
     * 一个竖直面：从 (x1, bottom, z1) 到 (x2, top, z2)，UV 的 v 直接就是纹理重复次数。
     */
    private static void addBeaconBeamPlane(Tessellator tessellator, double x1, double z1, double x2, double z2,
                                           double bottom, double top, double v) {
        tessellator.addVertexWithUV(x1, bottom, z1, 0.0D, 0.0D);
        tessellator.addVertexWithUV(x1, top, z1, 0.0D, v);
        tessellator.addVertexWithUV(x2, top, z2, 1.0D, v);
        tessellator.addVertexWithUV(x2, bottom, z2, 1.0D, 0.0D);
    }

    @Override
    public void renderTileEntityAt(TileEntity tileEntity, double d, double d2, double d3, float f) {
        this.renderTileEntityAt((TileEntityBeacon)tileEntity, d, d2, d3, f);
    }
}

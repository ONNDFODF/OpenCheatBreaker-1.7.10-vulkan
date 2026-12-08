package net.minecraft.client.renderer.tileentity;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.CheatBreaker;
import java.nio.Buffer;
import java.nio.FloatBuffer;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityEndPortal;
import net.minecraft.util.ResourceLocation;
import net.optifine.Config;
import org.lwjgl.opengl.GL11;
import shadersmod.client.ShadersRender;

public class RenderEndPortal extends TileEntitySpecialRenderer {
    public static ResourceLocation SKY_TEXTURE = new ResourceLocation("textures/environment/end_sky.png");
    public static ResourceLocation PORTAL_TEXTURE = new ResourceLocation("textures/entity/end_portal.png");
    public static Random RANDOM = new Random(31100L);
    public FloatBuffer buffer = GLAllocation.createDirectFloatBuffer(16);

    /**
     * BakePlus 静态末地门开关。默认关（本次提交不改变任何画面），验证通过后再改成 true。
     * 打开后 renderTileEntityAt 走下面的 2 个 quad 实现；关掉即回退到原实现（renderEndPortalVanilla）。
     */
    public static boolean BAKEPLUS_STATIC_PORTAL = "true".equals(System.getProperty("cb.bakeplus.endportal"));

    /** 静态实现只报一次异常，避免每帧刷日志。 */
    private static boolean bakeplusPortalFailureReported;

    public void renderTileEntityAt(TileEntityEndPortal tileEntityEndPortal, double d, double d2, double d3, float f) {
        if (!CheatBreaker.getInstance().getKeybindSettings().hideEndPortals.getBooleanValue()) {
            if (BAKEPLUS_STATIC_PORTAL && !Config.isShaders()) {
                try {
                    this.renderEndPortalStatic(d, d2, d3);
                    return;
                } catch (Throwable t) {
                    if (!bakeplusPortalFailureReported) {
                        bakeplusPortalFailureReported = true;
                        System.out.println("[bakeplus] endportal failed: " + t);
                    }
                }
            }

            this.renderEndPortalVanilla(tileEntityEndPortal, d, d2, d3, f);
        }
    }

    /**
     * 原实现（16 层 end_sky / end_portal 叠加 + 每层 texgen 动画），行为与替换前逐字一致。
     * 只在开关关闭、开着着色器包、或静态实现抛异常时作为回退路径。
     */
    private void renderEndPortalVanilla(TileEntityEndPortal tileEntityEndPortal, double d, double d2, double d3, float f) {
        if (!Config.isShaders() || !ShadersRender.renderEndPortal(tileEntityEndPortal, d, d2, d3, f, 0, 0.75F)) {
                float cameraX = (float)this.dispatcher.cameraX;
                float cameraY = (float)this.dispatcher.cameraY;
                float cameraZ = (float)this.dispatcher.cameraZ;
                GLCompat.glDisable(2896);
                RANDOM.setSeed(31100L);
                float f2 = 0.75F;

                for (int i = 0; i < 16; i++) {
                    GLCompat.glPushMatrix();
                    float f3 = 16 - i;
                    float f4 = 0.0625F;
                    float f5 = 1.0F / (f3 + 1.0F);
                    if (i == 0) {
                        this.bindTexture(SKY_TEXTURE);
                        f5 = 0.1F;
                        f3 = 65.0F;
                        f4 = 0.125F;
                        GLCompat.glEnable(3042);
                        GLCompat.glBlendFunc(770, 771);
                    }

                    if (i == 1) {
                        this.bindTexture(PORTAL_TEXTURE);
                        GLCompat.glEnable(3042);
                        GLCompat.glBlendFunc(1, 1);
                        f4 = 0.5F;
                    }

                    float f6 = (float)(-(d2 + f2));
                    float f7 = f6 + ActiveRenderInfo.objectY;
                    float f8 = f6 + f3 + ActiveRenderInfo.objectY;
                    float f9 = f7 / f8;
                    f9 += (float)(d2 + f2);
                    GLCompat.glTranslatef(cameraX, f9, cameraZ);
                    GLCompat.glTexGeni(8192, 9472, 9217);
                    GLCompat.glTexGeni(8193, 9472, 9217);
                    GLCompat.glTexGeni(8194, 9472, 9217);
                    GLCompat.glTexGeni(8195, 9472, 9216);
                    GLCompat.glTexGen(8192, 9473, this.createBuffer(1.0F, 0.0F, 0.0F, 0.0F));
                    GLCompat.glTexGen(8193, 9473, this.createBuffer(0.0F, 0.0F, 1.0F, 0.0F));
                    GLCompat.glTexGen(8194, 9473, this.createBuffer(0.0F, 0.0F, 0.0F, 1.0F));
                    GLCompat.glTexGen(8195, 9474, this.createBuffer(0.0F, 1.0F, 0.0F, 0.0F));
                    GLCompat.glEnable(3168);
                    GLCompat.glEnable(3169);
                    GLCompat.glEnable(3170);
                    GLCompat.glEnable(3171);
                    GLCompat.glPopMatrix();
                    GLCompat.glMatrixMode(5890);
                    GLCompat.glPushMatrix();
                    GLCompat.glLoadIdentity();
                    GLCompat.glTranslatef(0.0F, (float)(Minecraft.getSystemTime() % 700000L) / 700000.0F, 0.0F);
                    GLCompat.glScalef(f4, f4, f4);
                    GLCompat.glTranslatef(0.5F, 0.5F, 0.0F);
                    GLCompat.glRotatef((i * i * 4321 + i * 9) * 2.0F, 0.0F, 0.0F, 1.0F);
                    GLCompat.glTranslatef(-0.5F, -0.5F, 0.0F);
                    GLCompat.glTranslatef(-cameraX, -cameraZ, -cameraY);
                    f7 = f6 + ActiveRenderInfo.objectY;
                    GLCompat.glTranslatef(ActiveRenderInfo.objectX * f3 / f7, ActiveRenderInfo.objectZ * f3 / f7, -cameraY);
                    Tessellator instance = Tessellator.instance;
                    instance.startDrawingQuads();
                    f9 = RANDOM.nextFloat() * 0.5F + 0.1F;
                    float f10 = RANDOM.nextFloat() * 0.5F + 0.4F;
                    float f11 = RANDOM.nextFloat() * 0.5F + 0.5F;
                    if (i == 0) {
                        f11 = 1.0F;
                        f10 = 1.0F;
                        f9 = 1.0F;
                    }

                    instance.setColorRGBA_F(f9 * f5, f10 * f5, f11 * f5, 1.0F);
                    instance.addVertex(d, d2 + f2, d3);
                    instance.addVertex(d, d2 + f2, d3 + 1.0);
                    instance.addVertex(d + 1.0, d2 + f2, d3 + 1.0);
                    instance.addVertex(d + 1.0, d2 + f2, d3);
                    instance.draw();
                    GLCompat.glPopMatrix();
                    GLCompat.glMatrixMode(5888);
                }

                GLCompat.glDisable(3042);
                GLCompat.glDisable(3168);
                GLCompat.glDisable(3169);
                GLCompat.glDisable(3170);
                GLCompat.glDisable(3171);
                GLCompat.glEnable(2896);
            }
    }

    /**
     * BakePlus 静态末地门：2 个 quad。
     * 底层 end_sky 不透明（blendFunc(770, 771)、depthMask(true)、y+0.75、颜色 0.055/0.075/0.09/1.0），
     * 上层 end_portal additive（blendFunc(770, 1)、depthMask(false)、y+0.751、颜色 0.08/0.28/0.32/0.72）。
     * 顺序不能颠倒：先不透明底把洞口铺实，再叠 additive，否则会出黑块/白块。
     *
     * @param d  方块中心的相机相对 X（就是 renderTileEntityAt 传进来的 d）
     * @param d2 方块中心的相机相对 Y
     * @param d3 方块中心的相机相对 Z
     */
    private void renderEndPortalStatic(double d, double d2, double d3) {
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
            GLCompat.glDisable(2884);                            // GL_CULL_FACE：平面从上下两侧都要能看见
            GLCompat.glEnable(3553);                             // GL_TEXTURE_2D
            GLCompat.glEnable(3042);                             // GL_BLEND

            // 第一层：end_sky 不透明底。
            GLCompat.glBlendFunc(770, 771);                      // GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA
            GLCompat.glDepthMask(true);
            this.bindTexture(SKY_TEXTURE);
            tessellator.startDrawingQuads();
            startedQuads = true;
            tessellator.setColorRGBA_F(0.055F, 0.075F, 0.09F, 1.0F);
            addEndPortalQuad(tessellator, d, d2 + 0.75D, d3);
            tessellator.draw();
            startedQuads = false;

            // 第二层：end_portal additive，压在底层上方 1/1000 格。
            GLCompat.glDepthMask(false);
            GLCompat.glBlendFunc(770, 1);                        // GL_SRC_ALPHA, GL_ONE
            this.bindTexture(PORTAL_TEXTURE);
            tessellator.startDrawingQuads();
            startedQuads = true;
            tessellator.setColorRGBA_F(0.08F, 0.28F, 0.32F, 0.72F);
            addEndPortalQuad(tessellator, d, d2 + 0.751D, d3);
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
     * 一个水平 quad，铺满方块顶面 1x1，UV 正好 0..1。顶点顺序是 +Y 朝上的正面。
     */
    private static void addEndPortalQuad(Tessellator tessellator, double x, double y, double z) {
        tessellator.addVertexWithUV(x, y, z, 0.0D, 0.0D);
        tessellator.addVertexWithUV(x, y, z + 1.0D, 0.0D, 1.0D);
        tessellator.addVertexWithUV(x + 1.0D, y, z + 1.0D, 1.0D, 1.0D);
        tessellator.addVertexWithUV(x + 1.0D, y, z, 1.0D, 0.0D);
    }

    public FloatBuffer createBuffer(float f, float f2, float f3, float f4) {
        ((Buffer)this.buffer).clear();
        this.buffer.put(f).put(f2).put(f3).put(f4);
        ((Buffer)this.buffer).flip();
        return this.buffer;
    }

    @Override
    public void renderTileEntityAt(TileEntity tileEntity, double d, double d2, double d3, float f) {
        this.renderTileEntityAt((TileEntityEndPortal)tileEntity, d, d2, d3, f);
    }
}

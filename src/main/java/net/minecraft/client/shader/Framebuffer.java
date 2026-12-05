package net.minecraft.client.shader;

import yt.ren.astatine.compat.GLCompat;

import java.nio.ByteBuffer;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

public class Framebuffer {
    /**
     * 硬件 blit 状态：0 = 尚未验证，1 = 可用，2 = 不可用（永久回退到 Tessellator 路径）。
     * <p>
     * 原来的 framebufferRender 用 Tessellator 画一个全屏 quad 来"拷贝"FBO 内容：
     * 完整的矩阵重设 + viewport + 5 次 enable/disable + 纹理绑定 + 4 顶点提交 + glDrawArrays。
     * 而 glBlitFramebuffer 是固定功能单元的拷贝，没有顶点处理、没有纹理采样单元往返。
     */
    private static int hardwareBlitState = 0;

    public int framebufferTextureWidth;
    public int framebufferTextureHeight;
    public int framebufferWidth;
    public int framebufferHeight;
    public boolean useDepth;
    public int framebufferObject;
    public int framebufferTexture;
    public int depthBuffer;
    public float[] framebufferColor;
    public int framebufferFilter;

    public Framebuffer(int n, int n2, boolean flag) {
        this.useDepth = flag;
        this.framebufferObject = -1;
        this.framebufferTexture = -1;
        this.depthBuffer = -1;
        this.framebufferColor = new float[4];
        this.framebufferColor[0] = 1.0F;
        this.framebufferColor[1] = 1.0F;
        this.framebufferColor[2] = 1.0F;
        this.framebufferColor[3] = 0.0F;
        this.createBindFramebuffer(n, n2);
    }

    public void createBindFramebuffer(int n, int n2) {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            this.framebufferWidth = n;
            this.framebufferHeight = n2;
        } else {
            GLCompat.glEnable(2929);
            if (this.framebufferObject >= 0) {
                this.deleteFramebuffer();
            }

            this.createFramebuffer(n, n2);
            this.checkFramebufferComplete();
            OpenGlHelper.advancedBindFramebuffer(OpenGlHelper.framebuffer, 0);
        }
    }

    public void deleteFramebuffer() {
        if (OpenGlHelper.isFramebufferEnabled()) {
            this.unbindFramebufferTexture();
            this.unbindFramebuffer();
            if (this.depthBuffer > -1) {
                OpenGlHelper.advancedDeleteRenderBuffers(this.depthBuffer);
                this.depthBuffer = -1;
            }

            if (this.framebufferTexture > -1) {
                TextureUtil.deleteTexture(this.framebufferTexture);
                this.framebufferTexture = -1;
            }

            if (this.framebufferObject > -1) {
                OpenGlHelper.advancedBindFramebuffer(OpenGlHelper.framebuffer, 0);
                OpenGlHelper.advancedDeleteFrameBuffers(this.framebufferObject);
                this.framebufferObject = -1;
            }
        }
    }

    public void createFramebuffer(int n, int n2) {
        this.framebufferWidth = n;
        this.framebufferHeight = n2;
        this.framebufferTextureWidth = n;
        this.framebufferTextureHeight = n2;
        if (!OpenGlHelper.isFramebufferEnabled()) {
            this.framebufferClear();
        } else {
            this.framebufferObject = OpenGlHelper.advancedGenFrameBuffers();
            this.framebufferTexture = TextureUtil.glGenTextures();
            if (this.useDepth) {
                this.depthBuffer = OpenGlHelper.advancedGenRenderBuffers();
            }

            this.setFramebufferFilter(9728);
            GLCompat.glBindTexture(3553, this.framebufferTexture);
            GLCompat.glTexImage2D(3553, 0, 32856, this.framebufferTextureWidth, this.framebufferTextureHeight, 0, 6408, 5121, (ByteBuffer)null);
            OpenGlHelper.advancedBindFramebuffer(OpenGlHelper.framebuffer, this.framebufferObject);
            OpenGlHelper.advancedFrameBufferTexture2D(OpenGlHelper.framebuffer, OpenGlHelper.colorAttachment, 3553, this.framebufferTexture, 0);
            if (this.useDepth) {
                OpenGlHelper.advancedBindRenderBuffer(OpenGlHelper.renderbuffer, this.depthBuffer);
                OpenGlHelper.advancedRenderBufferStorage(OpenGlHelper.renderbuffer, 33190, this.framebufferTextureWidth, this.framebufferTextureHeight);
                OpenGlHelper.advancedFramebufferRenderbuffer(OpenGlHelper.framebuffer, OpenGlHelper.depthAttachment, OpenGlHelper.renderbuffer, this.depthBuffer);
            }

            this.framebufferClear();
            this.unbindFramebufferTexture();
        }
    }

    public void setFramebufferFilter(int n) {
        if (OpenGlHelper.isFramebufferEnabled()) {
            this.framebufferFilter = n;
            GLCompat.glBindTexture(3553, this.framebufferTexture);
            GLCompat.glTexParameterf(3553, 10241, n);
            GLCompat.glTexParameterf(3553, 10240, n);
            GLCompat.glTexParameterf(3553, 10242, 10496.0F);
            GLCompat.glTexParameterf(3553, 10243, 10496.0F);
            GLCompat.glBindTexture(3553, 0);
        }
    }

    public void checkFramebufferComplete() {
        int advancedCheckFrameBufferStatus = OpenGlHelper.advancedCheckFrameBufferStatus(OpenGlHelper.framebuffer);
        if (advancedCheckFrameBufferStatus != OpenGlHelper.completeFramebuffer) {
            if (advancedCheckFrameBufferStatus == OpenGlHelper.incompleteFramebufferAttachment) {
                throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT");
            } else if (advancedCheckFrameBufferStatus == OpenGlHelper.incompleteFramebufferAttachmentMiss) {
                throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT");
            } else if (advancedCheckFrameBufferStatus == OpenGlHelper.incompleteFramebufferAttachmentDraw) {
                throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER");
            } else if (advancedCheckFrameBufferStatus == OpenGlHelper.incompleteFramebufferAttachmentRead) {
                throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER");
            } else {
                throw new RuntimeException("glCheckFramebufferStatus returned unknown status:" + advancedCheckFrameBufferStatus);
            }
        }
    }

    public void bindFramebufferTexture() {
        if (OpenGlHelper.isFramebufferEnabled()) {
            GLCompat.glBindTexture(3553, this.framebufferTexture);
        }
    }

    public void unbindFramebufferTexture() {
        if (OpenGlHelper.isFramebufferEnabled()) {
            GLCompat.glBindTexture(3553, 0);
        }
    }

    public void bindFramebuffer(boolean flag) {
        if (OpenGlHelper.isFramebufferEnabled()) {
            OpenGlHelper.advancedBindFramebuffer(OpenGlHelper.framebuffer, this.framebufferObject);
            if (flag) {
                GLCompat.glViewport(0, 0, this.framebufferWidth, this.framebufferHeight);
            }
        }
    }

    public void unbindFramebuffer() {
        if (OpenGlHelper.isFramebufferEnabled()) {
            OpenGlHelper.advancedBindFramebuffer(OpenGlHelper.framebuffer, 0);
        }
    }

    public void setFramebufferColor(float f, float f2, float f3, float f4) {
        this.framebufferColor[0] = f;
        this.framebufferColor[1] = f2;
        this.framebufferColor[2] = f3;
        this.framebufferColor[3] = f4;
    }

    public void framebufferRender(int n, int n2) {
        if (OpenGlHelper.isFramebufferEnabled()) {
            // blit 会被 scissor 裁剪（OpenGL 4.6 Core §18.3.1：blit 只受 pixel ownership / scissor / sRGB 影响），
            // 所以在走 blit 路径前必须把 scissor 关掉，结束后恢复。
            boolean scissorWasEnabled = GLCompat.glIsEnabled(GL11.GL_SCISSOR_TEST);
            if (scissorWasEnabled) {
                GLCompat.glDisable(GL11.GL_SCISSOR_TEST);
            }

            if (hardwareBlitState != 2 && this.tryHardwareBlit(n, n2)) {
                if (scissorWasEnabled) {
                    GLCompat.glEnable(GL11.GL_SCISSOR_TEST);
                }

                return;
            }

            if (scissorWasEnabled) {
                GLCompat.glEnable(GL11.GL_SCISSOR_TEST);
            }

            GLCompat.glColorMask(true, true, true, false);
            GLCompat.glDisable(2929);
            GLCompat.glDepthMask(false);
            GLCompat.glMatrixMode(5889);
            GLCompat.glLoadIdentity();
            GLCompat.glOrtho(0.0, n, n2, 0.0, 1000.0, 3000.0);
            GLCompat.glMatrixMode(5888);
            GLCompat.glLoadIdentity();
            GLCompat.glTranslatef(0.0F, 0.0F, -2000.0F);
            GLCompat.glViewport(0, 0, n, n2);
            GLCompat.glEnable(3553);
            GLCompat.glDisable(2896);
            GLCompat.glDisable(3008);
            GLCompat.glDisable(3042);
            GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            GLCompat.glEnable(2903);
            this.bindFramebufferTexture();
            float f = n;
            float f2 = n2;
            float f3 = (float)this.framebufferWidth / this.framebufferTextureWidth;
            float f4 = (float)this.framebufferHeight / this.framebufferTextureHeight;
            Tessellator instance = Tessellator.instance;
            instance.startDrawingQuads();
            instance.setColorOpaque_I(-1);
            instance.addVertexWithUV(0.0, f2, 0.0, 0.0, 0.0);
            instance.addVertexWithUV(f, f2, 0.0, f3, 0.0);
            instance.addVertexWithUV(f, 0.0, 0.0, f3, f4);
            instance.addVertexWithUV(0.0, 0.0, 0.0, 0.0, f4);
            instance.draw();
            this.unbindFramebufferTexture();
            GLCompat.glDepthMask(true);
            GLCompat.glColorMask(true, true, true, true);
        }
    }

    /**
     * 用 glBlitFramebuffer 把 FBO 内容拷到默认帧缓冲。
     * <p>
     * 注意两件事（都在 OpenGL 4.6 Core §18.3.1 里写明）：
     * <ul>
     *   <li>blit <b>不读 color mask</b>，所以原来靠 {@code glColorMask(...,false)} "不写 alpha" 的做法在这条路径上无效，
     *       alpha 必须单独补一趟 {@code glColorMask(false,false,false,true) + glClear}；</li>
     *   <li>blit <b>会被 scissor 裁剪</b>，调用方已负责临时关闭。</li>
     * </ul>
     * 第一次调用时校验一次 GL 错误：不支持或格式不兼容时永久回退到 Tessellator 路径，
     * 之后不再尝试，也不会每帧多做一次 glGetError（那是管线同步点）。
     *
     * @return true 表示已经完成拷贝，调用方不应再走 Tessellator 路径
     */
    private boolean tryHardwareBlit(int n, int n2) {
        try {
            GLCompat.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, this.framebufferObject);
            GLCompat.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
            GLCompat.glBlitFramebuffer(
                0,
                0,
                this.framebufferTextureWidth,
                this.framebufferTextureHeight,
                0,
                0,
                n,
                n2,
                GL11.GL_COLOR_BUFFER_BIT,
                GL11.GL_NEAREST
            );

            // FBO 的 clear alpha 是 0（构造函数里 framebufferColor[3] = 0），blit 会原样搬进 backbuffer，
            // 而 GUI 的半透明背景依赖 backbuffer 的 alpha 为 1。blit 不看 colorMask，
            // 所以这里用 glColorMask + glClear 单独把 alpha 补成 1，RGB 不受影响。
            GLCompat.glColorMask(false, false, false, true);
            GLCompat.glClearColor(0.0F, 0.0F, 0.0F, 1.0F);
            GLCompat.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GLCompat.glColorMask(true, true, true, true);

            GLCompat.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);

            if (hardwareBlitState == 0) {
                if (GLCompat.glGetError() != GL11.GL_NO_ERROR) {
                    hardwareBlitState = 2;
                    return false;
                }

                hardwareBlitState = 1;
            }

            return true;
        } catch (Throwable t) {
            hardwareBlitState = 2;

            try {
                GLCompat.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            } catch (Throwable ignored) {
            }

            return false;
        }
    }

    public void framebufferClear() {
        this.bindFramebuffer(true);
        GLCompat.glClearColor(this.framebufferColor[0], this.framebufferColor[1], this.framebufferColor[2], this.framebufferColor[3]);
        int n = 16384;
        if (this.useDepth) {
            GLCompat.glClearDepth(1.0);
            n |= 256;
        }

        GLCompat.glClear(n);
        this.unbindFramebuffer();
    }
}

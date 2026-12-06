package com.cheatbreaker.client.render;

import yt.ren.astatine.render.GLCapabilities;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.util.Logging;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;

/**
 * 移植自 DangoMusic {@code legacy/src/main/kotlin/me/sorihiko/dango/lyrics/DeepGlow.kt}。
 *
 * <p>类似 AE Deep Glow 的发光：
 * <ol>
 *   <li>把要发光的东西（歌词）单独画到一张离屏画布（mask）上</li>
 *   <li>逐级缩小到 1/2、1/4 … 1/128（每级做一次模糊）</li>
 *   <li>再从最小一级逐级放大叠回来 —— 小级别给出很大很柔的光晕，大级别给出贴着字的亮边</li>
 *   <li>用指数色调映射叠加到画面上：越亮的地方越接近白色（字芯发白），边缘是饱和的颜色</li>
 * </ol>
 *
 * <p>用法：begin() → 画要发光的内容 → end(...)，之后再正常画一遍清晰的本体。
 * 只能在渲染线程调用；画布状态会自己保存 / 恢复当前帧缓冲和视口。
 */
public final class DeepGlow {

    private static final int LEVELS = 5;

    /** 1.7.10 的 OpenGlHelper 没有这两个常量，数值同 GL30 */
    private static final int FRAMEBUFFER = 0x8D40;
    private static final int COLOR_ATTACHMENT0 = 0x8CE0;

    private static final String VERT =
        "#version 120\n"
            + "void main() {\n"
            + "    gl_TexCoord[0] = gl_MultiTexCoord0;\n"
            + "    gl_Position = gl_Vertex;\n"
            + "}\n";

    /** 缩小：中心 + 四个角（双重 Kawase 下采样），顺便做一次模糊 */
    private static final String DOWN =
        "#version 120\n"
            + "uniform sampler2D tex;\n"
            + "uniform vec2 texel;\n"
            + "void main() {\n"
            + "    vec2 uv = gl_TexCoord[0].xy;\n"
            + "    vec4 c = texture2D(tex, uv) * 4.0;\n"
            + "    c += texture2D(tex, uv - texel);\n"
            + "    c += texture2D(tex, uv + texel);\n"
            + "    c += texture2D(tex, uv + vec2(texel.x, -texel.y));\n"
            + "    c += texture2D(tex, uv + vec2(-texel.x, texel.y));\n"
            + "    gl_FragColor = c / 8.0;\n"
            + "}\n";

    /** 放大：8 点帐篷滤波，乘上"扩散"系数后叠加到上一级 */
    private static final String UP =
        "#version 120\n"
            + "uniform sampler2D tex;\n"
            + "uniform vec2 texel;\n"
            + "uniform float intensity;\n"
            + "void main() {\n"
            + "    vec2 uv = gl_TexCoord[0].xy;\n"
            + "    vec4 s = texture2D(tex, uv + vec2(-2.0 * texel.x, 0.0));\n"
            + "    s += texture2D(tex, uv + vec2(2.0 * texel.x, 0.0));\n"
            + "    s += texture2D(tex, uv + vec2(0.0, -2.0 * texel.y));\n"
            + "    s += texture2D(tex, uv + vec2(0.0, 2.0 * texel.y));\n"
            + "    s += texture2D(tex, uv + vec2(-texel.x, texel.y)) * 2.0;\n"
            + "    s += texture2D(tex, uv + vec2(texel.x, texel.y)) * 2.0;\n"
            + "    s += texture2D(tex, uv + vec2(texel.x, -texel.y)) * 2.0;\n"
            + "    s += texture2D(tex, uv + vec2(-texel.x, -texel.y)) * 2.0;\n"
            + "    gl_FragColor = s / 12.0 * intensity;\n"
            + "}\n";

    /** 合成：指数色调映射（亮处趋向白色），加一点抖动避免色带 */
    private static final String COMPOSITE =
        "#version 120\n"
            + "uniform sampler2D tex;\n"
            + "uniform vec3 tint;\n"
            + "uniform float exposure;\n"
            + "float rand(vec2 co) { return fract(sin(dot(co, vec2(12.9898, 78.233))) * 43758.5453); }\n"
            + "void main() {\n"
            + "    vec4 g = texture2D(tex, gl_TexCoord[0].xy);\n"
            + "    vec3 energy = g.rgb * tint * exposure;\n"
            + "    vec3 c = vec3(1.0) - exp(-energy);\n"
            + "    c = floor(c * 255.0 + rand(gl_FragCoord.xy)) / 255.0;\n"
            + "    gl_FragColor = vec4(c, 1.0);\n"
            + "}\n";

    private int progDown;
    private int progUp;
    private int progComp;
    /**
     * uniform location 缓存。glGetUniformLocation 是字符串哈希查表，每帧调用 9 次
     * 在 700 FPS 下就是每秒 6000 多次字符串查找，全部在驱动里遍历 uniform 表。
     * shader 编译成功后就查好存起来，之后直接用。
     */
    private int locDownTex;
    private int locDownTexel;
    private int locUpTex;
    private int locUpTexel;
    private int locUpIntensity;
    private int locCompTex;
    private int locCompTint;
    private int locCompExposure;
    private boolean failed;

    /**
     * 本分支的 native 没有 GLSL 翻译层（见 {@code compat/CustomProgram.java}），
     * 所以 {@link #ensurePrograms()} 里的三次 link 必然失败。这时不再整体关掉发光，
     * 而是改用固定管线搭金字塔：
     * <ul>
     *   <li>降采样：把上一级当普通贴图画进下一级（GL_LINEAR 双线性 1/2 缩小 = 2x2 盒式模糊）；</li>
     *   <li>升采样：把下一级画回上一级，加法混合（GL_ONE/GL_ONE），越小的级别光晕越大；</li>
     *   <li>合成：level0 用加法叠回主画面，"曝光"换算成叠加次数（glColor 每通道封顶 1.0）。</li>
     * </ul>
     * 全部是已验证过的贴图 quad + 状态机，不碰着色器。
     */
    private boolean fixedFunction;

    /** 固定管线路径的探针，避免每帧刷日志。 */
    private int fixedProbe;

    private int width;
    private int height;
    private int maskTex;
    private int maskFbo;
    private final int[] levelTex = new int[LEVELS];
    private final int[] levelFbo = new int[LEVELS];
    private final int[] levelW = new int[LEVELS];
    private final int[] levelH = new int[LEVELS];

    private int savedFbo;
    private final IntBuffer savedViewport = BufferUtils.createIntBuffer(16);
    private final FloatBuffer savedClear = BufferUtils.createFloatBuffer(16);
    private boolean active;

    public boolean available() {
        return !this.failed;
    }

    /** 出错后整局关掉发光（日志里会写原因），保证歌词本身照常显示 */
    public void disable(Throwable reason) {
        if (!this.failed) {
            Logging.warnTagged("Lyrics", "DeepGlow disabled after error: %s", reason);
        }

        this.failed = true;
        this.abort();
    }

    /* ------------------------------------------------------------------ */
    /*  初始化                                                             */
    /* ------------------------------------------------------------------ */

    private static int compile(int type, String src) {
        int id = GLCompat.glCreateShader(type);
        // LWJGL 2 的字符串重载会截掉多字节字符的高字节，让驱动提前读到源码末尾，所以统一走 UTF-8 字节缓冲。
        byte[] bytes = src.getBytes(StandardCharsets.UTF_8);
        ByteBuffer source = BufferUtils.createByteBuffer(bytes.length);
        source.put(bytes);
        source.flip();
        GLCompat.glShaderSource(id, source);
        GLCompat.glCompileShader(id);

        if (GLCompat.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GLCompat.glGetShaderInfoLog(id, 4096);
            GLCompat.glDeleteShader(id);
            throw new IllegalStateException("DeepGlow shader compile failed: " + log);
        }

        return id;
    }

    private static int program(String frag) {
        int vs = compile(GL20.GL_VERTEX_SHADER, VERT);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, frag);
        int p = GLCompat.glCreateProgram();
        GLCompat.glAttachShader(p, vs);
        GLCompat.glAttachShader(p, fs);
        GLCompat.glLinkProgram(p);
        GLCompat.glDeleteShader(vs);
        GLCompat.glDeleteShader(fs);

        if (GLCompat.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("DeepGlow shader link failed: " + GLCompat.glGetProgramInfoLog(p, 4096));
        }

        return p;
    }

    private boolean ensurePrograms() {
        if (this.failed) {
            return false;
        }

        if (this.progComp != 0 || this.fixedFunction) {
            return true;
        }

        try {
            this.progDown = program(DOWN);
            this.progUp = program(UP);
            this.progComp = program(COMPOSITE);
            this.locDownTex = GLCompat.glGetUniformLocation(this.progDown, "tex");
            this.locDownTexel = GLCompat.glGetUniformLocation(this.progDown, "texel");
            this.locUpTex = GLCompat.glGetUniformLocation(this.progUp, "tex");
            this.locUpTexel = GLCompat.glGetUniformLocation(this.progUp, "texel");
            this.locUpIntensity = GLCompat.glGetUniformLocation(this.progUp, "intensity");
            this.locCompTex = GLCompat.glGetUniformLocation(this.progComp, "tex");
            this.locCompTint = GLCompat.glGetUniformLocation(this.progComp, "tint");
            this.locCompExposure = GLCompat.glGetUniformLocation(this.progComp, "exposure");
            return true;
        } catch (Throwable throwable) {
            // 没有 GLSL：降级到固定管线，光晕照样出得来（以前这里直接 disable，整局看不到发光）
            this.fixedFunction = true;
            Logging.infoTagged("Lyrics", "DeepGlow: GLSL unavailable (%s); using the fixed-function pyramid",
                throwable.getMessage());
            return true;
        }
    }

    /** 半精度浮点贴图光晕更细腻（没有色带）；显卡不支持就退回 8 位 */
    private Boolean floatFormat;

    private boolean useFloat() {
        if (this.floatFormat == null) {
            try {
                org.lwjgl.opengl.ContextCapabilities caps = GLCapabilities.getCapabilities();
                this.floatFormat = caps.OpenGL30 || caps.GL_ARB_texture_float;
            } catch (Throwable throwable) {
                this.floatFormat = Boolean.FALSE;
            }
        }

        return this.floatFormat.booleanValue();
    }

    private static int newTexture(int w, int h, boolean hdr) {
        int id = GLCompat.glGenTextures();
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        int internal = hdr ? 0x881A /* GL_RGBA16F */ : GL11.GL_RGBA8;
        GLCompat.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer)null);
        return id;
    }

    private static int newFbo(int tex) {
        int fbo = OpenGlHelper.advancedGenFrameBuffers();
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, fbo);
        OpenGlHelper.advancedFrameBufferTexture2D(FRAMEBUFFER, COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        return fbo;
    }

    private void release() {
        if (this.maskTex != 0) {
            GLCompat.glDeleteTextures(this.maskTex);
        }

        if (this.maskFbo != 0) {
            OpenGlHelper.advancedDeleteFrameBuffers(this.maskFbo);
        }

        for (int i = 0; i < LEVELS; i++) {
            if (this.levelTex[i] != 0) {
                GLCompat.glDeleteTextures(this.levelTex[i]);
            }

            if (this.levelFbo[i] != 0) {
                OpenGlHelper.advancedDeleteFrameBuffers(this.levelFbo[i]);
            }

            this.levelTex[i] = 0;
            this.levelFbo[i] = 0;
        }

        this.maskTex = 0;
        this.maskFbo = 0;
    }

    private void ensureTargets(int w, int h) {
        if (w == this.width && h == this.height && this.maskFbo != 0) {
            return;
        }

        this.release();
        this.width = w;
        this.height = h;
        this.maskTex = newTexture(w, h, false);
        this.maskFbo = newFbo(this.maskTex);
        int lw = w;
        int lh = h;

        for (int i = 0; i < LEVELS; i++) {
            lw = Math.max(1, lw / 2);
            lh = Math.max(1, lh / 2);
            this.levelW[i] = lw;
            this.levelH[i] = lh;
            this.levelTex[i] = newTexture(lw, lh, this.useFloat());
            this.levelFbo[i] = newFbo(this.levelTex[i]);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  使用                                                               */
    /* ------------------------------------------------------------------ */

    /** 开始往发光画布上画。返回 false 表示用不了（着色器编译失败等），这时直接跳过发光 */
    public boolean begin() {
        return this.begin(4);
    }

    /**
     * Same as {@link #begin()} but with a caller chosen mask downscale factor: 4 keeps the
     * original LyricsHud look, 2 gives a crisper halo for thin geometry such as a sword blade.
     */
    public boolean begin(int downsample) {
        if (!OpenGlHelper.isFramebufferEnabled() || !this.ensurePrograms()) {
            return false;
        }

        Minecraft mc = Minecraft.getMinecraft();
        // mask 用 1/4（2560x1600 → 640x400）。
        // 关键：composite 采样的是 levelTex[0]（mask 再降一级 = 320x200），
        // 这个尺寸放大到全屏只有 8 倍，光晕边缘是平滑的。
        // 之前降到 1/12 时 composite 源只有 106x66，放大 24 倍就变成方块了。
        // 开销靠减少金字塔级数来省，而不是靠压 mask 分辨率。
        int w = Math.max(1, mc.displayWidth / Math.max(1, downsample));
        int h = Math.max(1, mc.displayHeight / Math.max(1, downsample));

        if (w <= 0 || h <= 0) {
            return false;
        }

        // 用实际绑定查询，而不是 mc.getFramebuffer().framebufferObject：世界渲染阶段 MC 那个缓存
        // 和 native 真正绑着的目标不一定是同一个，合成的 6 次加法就会叠到 mask 自己身上 ——
        // 表现就是 glowStrength 调到 1.4（exposure 5.5、passes 6）也一点光晕都看不见。
        this.savedFbo = GLCompat.glGetInteger(0x8CA6 /* GL_FRAMEBUFFER_BINDING */);
        this.savedViewport.clear();
        GLCompat.glGetInteger(GL11.GL_VIEWPORT, this.savedViewport);

        // prevTex 只有 ensureTargets 真的重建纹理时才会被顶掉；缓存命中时根本不用读。
        boolean rebuild = this.maskFbo == 0 || this.width != w || this.height != h;
        int prevTex = 0;

        if (rebuild) {
            prevTex = GLCompat.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        }

        this.ensureTargets(w, h);

        if (rebuild) {
            GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        }

        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.maskFbo);
        GLCompat.glViewport(0, 0, w, h);
        // 清空画布要临时把清屏颜色设成透明黑，清完马上改回去：
        // MC 每帧开头用这个颜色（天空 / 雾的颜色）清屏，不改回去的话远处会露出一圈黑色
        this.savedClear.clear();
        GLCompat.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, this.savedClear);
        GLCompat.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
        GLCompat.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GLCompat.glClearColor(this.savedClear.get(0), this.savedClear.get(1), this.savedClear.get(2), this.savedClear.get(3));
        this.active = true;
        return true;
    }

    /**
     * 把画布做成光晕，叠加到原来的帧缓冲上。
     *
     * @param r        g b 光晕颜色（乘在内容本身的颜色上）
     * @param exposure 亮度
     * @param spread   0..1，越大光晕越大越柔
     */
    public void end(float r, float g, float b, float exposure, float spread) {
        if (!this.active) {
            return;
        }

        this.active = false;
        GlCaps.Saved caps = GlCaps.save();

        GLCompat.glDisable(GL11.GL_DEPTH_TEST);
        GLCompat.glDisable(GL11.GL_ALPHA_TEST);
        GLCompat.glDisable(GL11.GL_CULL_FACE);
        GLCompat.glDisable(GL11.GL_SCISSOR_TEST);
        GLCompat.glDisable(GL11.GL_LIGHTING);
        GLCompat.glDisable(GL11.GL_FOG);
        GLCompat.glActiveTexture(GL13.GL_TEXTURE0);
        GLCompat.glEnable(GL11.GL_TEXTURE_2D);
        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GLCompat.glMatrixMode(GL11.GL_PROJECTION);
        GLCompat.glPushMatrix();
        GLCompat.glLoadIdentity();
        GLCompat.glMatrixMode(GL11.GL_MODELVIEW);
        GLCompat.glPushMatrix();
        GLCompat.glLoadIdentity();

        // 逐级缩小
        if (this.fixedFunction) {
            this.endFixedFunction(r, g, b, exposure, spread);
        } else {
            this.endShaded(r, g, b, exposure, spread);
        }

        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GLCompat.glMatrixMode(GL11.GL_PROJECTION);
        GLCompat.glPopMatrix();
        GLCompat.glMatrixMode(GL11.GL_MODELVIEW);
        GLCompat.glPopMatrix();
        GlCaps.restore(caps);   // 原样恢复雾等开关，否则天边会露出黑底
    }

    /* ------------------------------------------------------------------ */
    /*  着色器路径（本分支的 native 没有 GLSL 翻译层，走不到这里）           */
    /* ------------------------------------------------------------------ */

    private void endShaded(float r, float g, float b, float exposure, float spread) {
        // 逐级缩小
        GLCompat.glDisable(GL11.GL_BLEND);
        GLCompat.glUseProgram(this.progDown);
        GLCompat.glUniform1i(this.locDownTex, 0);
        int texelDown = this.locDownTexel;
        int srcTex = this.maskTex;
        int srcW = this.width;
        int srcH = this.height;

        for (int i = 0; i < LEVELS; i++) {
            OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.levelFbo[i]);
            GLCompat.glViewport(0, 0, this.levelW[i], this.levelH[i]);
            GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, srcTex);
            GLCompat.glUniform2f(texelDown, 1.0F / srcW, 1.0F / srcH);
            quad();
            srcTex = this.levelTex[i];
            srcW = this.levelW[i];
            srcH = this.levelH[i];
        }

        // 逐级放大并叠加（加法混合）
        GLCompat.glEnable(GL11.GL_BLEND);
        GLCompat.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        GLCompat.glUseProgram(this.progUp);
        GLCompat.glUniform1i(this.locUpTex, 0);
        int texelUp = this.locUpTexel;
        GLCompat.glUniform1f(this.locUpIntensity, 0.55F + Math.max(0.0F, Math.min(1.0F, spread)) * 0.6F);

        for (int i = LEVELS - 2; i >= 0; i--) {
            OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.levelFbo[i]);
            GLCompat.glViewport(0, 0, this.levelW[i], this.levelH[i]);
            GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.levelTex[i + 1]);
            GLCompat.glUniform2f(texelUp, 1.0F / this.levelW[i + 1], 1.0F / this.levelH[i + 1]);
            quad();
        }

        // 合成到原来的画面上（加法混合）
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.savedFbo);
        GLCompat.glViewport(
            this.savedViewport.get(0), this.savedViewport.get(1), this.savedViewport.get(2), this.savedViewport.get(3)
        );
        GLCompat.glUseProgram(this.progComp);
        GLCompat.glUniform1i(this.locCompTex, 0);
        GLCompat.glUniform3f(this.locCompTint, r, g, b);
        GLCompat.glUniform1f(this.locCompExposure, exposure);
        GLCompat.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.levelTex[0]);
        quad();

        GLCompat.glUseProgram(0);
    }

    /* ------------------------------------------------------------------ */
    /*  固定管线路径（无着色器）：金字塔全靠贴图 quad + 加法混合             */
    /* ------------------------------------------------------------------ */

    private void endFixedFunction(float r, float g, float b, float exposure, float spread) {
        float radius = Math.max(0.0F, Math.min(1.0F, spread));
        GLCompat.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);

        // 1) 降采样：mask -> level0 -> level1 ... 每级就是一次双线性 1/2 缩小（2x2 盒式模糊）
        GLCompat.glDisable(GL11.GL_BLEND);
        int source = this.maskTex;

        for (int i = 0; i < LEVELS; i++) {
            OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.levelFbo[i]);
            GLCompat.glViewport(0, 0, this.levelW[i], this.levelH[i]);
            // 目标不清空的话上一帧的内容会叠进来
            GLCompat.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GLCompat.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, source);
            quad();
            source = this.levelTex[i];
        }

        // 2) 升采样 + 叠加：小级别给出大范围柔光，大级别给出贴着轮廓的亮边。
        //    每级只叠一次、用 glColor 当"扩散系数"（和着色器里的 intensity 同一个作用）：
        //    叠多次会让增益变成 2^n 指数增长，最小的那级把整片光晕顶成白色。
        GLCompat.glEnable(GL11.GL_BLEND);
        GLCompat.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        float intensity = 0.55F + radius * 0.6F;
        GLCompat.glColor4f(intensity, intensity, intensity, 1.0F);

        for (int i = LEVELS - 2; i >= 0; i--) {
            OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.levelFbo[i]);
            GLCompat.glViewport(0, 0, this.levelW[i], this.levelH[i]);
            GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.levelTex[i + 1]);
            quad();
        }

        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        // 3) 合成：level0 加法叠回画面。glColor 每通道封顶 1.0，所以"曝光"换算成叠加次数，
        //    总能量仍然 ≈ exposure —— 和着色器那边 1-exp(-e) 的色调映射在小值区间是等价的。
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.savedFbo);
        GLCompat.glViewport(
            this.savedViewport.get(0), this.savedViewport.get(1), this.savedViewport.get(2), this.savedViewport.get(3)
        );
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.levelTex[0]);
        int passes = Math.max(1, Math.min(6, (int) Math.ceil(exposure)));
        float scale = Math.max(0.0F, Math.min(1.0F, exposure / passes));
        GLCompat.glColor4f(Math.min(1.0F, r * scale), Math.min(1.0F, g * scale), Math.min(1.0F, b * scale), 1.0F);

        for (int i = 0; i < passes; i++) {
            quad();
        }

        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);

        if ((++this.fixedProbe % 120) == 0) {
            System.out.println("[glow] fixed pyramid mask=" + this.width + "x" + this.height + " level0="
                + this.levelW[0] + "x" + this.levelH[0] + " exposure=" + exposure + " passes=" + passes + " intensity="
                + intensity + " tint=" + r + "," + g + "," + b);
        }
    }

    /** 中途出错时保证切回原来的帧缓冲 */
    public void abort() {
        if (!this.active) {
            return;
        }

        this.active = false;
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.savedFbo);
        GLCompat.glViewport(
            this.savedViewport.get(0), this.savedViewport.get(1), this.savedViewport.get(2), this.savedViewport.get(3)
        );
    }

    private static void quad() {
        GLCompat.glBegin(GL11.GL_QUADS);
        GLCompat.glTexCoord2f(0.0F, 0.0F);
        GLCompat.glVertex2f(-1.0F, -1.0F);
        GLCompat.glTexCoord2f(1.0F, 0.0F);
        GLCompat.glVertex2f(1.0F, -1.0F);
        GLCompat.glTexCoord2f(1.0F, 1.0F);
        GLCompat.glVertex2f(1.0F, 1.0F);
        GLCompat.glTexCoord2f(0.0F, 1.0F);
        GLCompat.glVertex2f(-1.0F, 1.0F);
        GLCompat.glEnd();
    }
}

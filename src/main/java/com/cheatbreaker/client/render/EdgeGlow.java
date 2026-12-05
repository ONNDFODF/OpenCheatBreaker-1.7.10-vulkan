package com.cheatbreaker.client.render;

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
 * Rim glow: a stroke that hugs a silhouette instead of a soft Bloom around the whole shape.
 *
 * <p>Two passes on top of the existing mask:
 * <ol>
 *   <li>BAND widens the silhouette by a few mask texels and subtracts the original coverage, so
 *       the result is zero inside the shape and maximum just outside it;</li>
 *   <li>RIM adds that band to the framebuffer, tinted.</li>
 * </ol>
 *
 * <p>Everything samples texture unit 0 only. Unit 1 is the lightmap unit on 1.7.10, binding
 * anything there breaks the item render that follows.
 */
public final class EdgeGlow {

    private static final int FRAMEBUFFER = 0x8D40;
    private static final int COLOR_ATTACHMENT0 = 0x8CE0;

    private static final String VERT =
        "#version 120\n"
            + "void main() {\n"
            + "    gl_TexCoord[0] = gl_MultiTexCoord0;\n"
            + "    gl_Position = gl_Vertex;\n"
            + "}\n";

    /**
     * 9 tap gaussian minus the original coverage, i.e. the band itself. Doing the subtraction
     * here means the composite pass only needs one sampler, so texture unit 1 (the lightmap unit
     * on 1.7.10) is never touched.
     */
    private static final String BAND =
        "#version 120\n"
            + "uniform sampler2D src;\n"
            + "uniform vec2 texel;\n"
            + "uniform float radius;\n"
            + "uniform float softness;\n"
            + "float field(vec4 c) { return max(c.a, max(c.r, max(c.g, c.b))); }\n"
            + "void main() {\n"
            + "    vec2 uv = gl_TexCoord[0].xy;\n"
            + "    vec2 d = texel * radius;\n"
            + "    float m = field(texture2D(src, uv));\n"
            + "    float s = m * 0.25;\n"
            + "    s += field(texture2D(src, uv + vec2(d.x, 0.0))) * 0.125;\n"
            + "    s += field(texture2D(src, uv - vec2(d.x, 0.0))) * 0.125;\n"
            + "    s += field(texture2D(src, uv + vec2(0.0, d.y))) * 0.125;\n"
            + "    s += field(texture2D(src, uv - vec2(0.0, d.y))) * 0.125;\n"
            + "    s += field(texture2D(src, uv + d)) * 0.0625;\n"
            + "    s += field(texture2D(src, uv - d)) * 0.0625;\n"
            + "    s += field(texture2D(src, uv + vec2(d.x, -d.y))) * 0.0625;\n"
            + "    s += field(texture2D(src, uv + vec2(-d.x, d.y))) * 0.0625;\n"
            + "    float band = clamp((s - m) * softness, 0.0, 1.0);\n"
            + "    gl_FragColor = vec4(band, band, band, band);\n"
            + "}\n";

    /** One sampler only: additive tint times the precomputed band. */
    private static final String RIM =
        "#version 120\n"
            + "uniform sampler2D bandTex;\n"
            + "uniform vec3 tint;\n"
            + "uniform float exposure;\n"
            + "void main() {\n"
            + "    float b = texture2D(bandTex, gl_TexCoord[0].xy).r;\n"
            + "    gl_FragColor = vec4(tint * b * exposure, 1.0);\n"
            + "}\n";

    private int progBand;
    private int progRim;
    private int locBandSrc;
    private int locBandTexel;
    private int locBandRadius;
    private int locBandSoftness;
    private int locRimBand;
    private int locRimTint;
    private int locRimExposure;

    private boolean failed;

    private int width;
    private int height;
    private int maskTex;
    private int maskFbo;
    private int bandTex;
    private int bandFbo;

    private int savedFbo;
    private final IntBuffer savedViewport = BufferUtils.createIntBuffer(16);
    private final FloatBuffer savedClear = BufferUtils.createFloatBuffer(16);
    private boolean active;

    public boolean available() {
        return !this.failed;
    }

    public void disable(Throwable reason) {
        if (!this.failed) {
            Logging.warnTagged("GlowHeldItem", "EdgeGlow disabled after error: %s", reason);
        }

        this.failed = true;
        this.abort();
    }

    /* ------------------------------------------------------------------ */

    private static int compile(int type, String src) {
        int id = GLCompat.glCreateShader(type);
        byte[] bytes = src.getBytes(StandardCharsets.UTF_8);
        ByteBuffer source = BufferUtils.createByteBuffer(bytes.length);
        source.put(bytes);
        source.flip();
        GLCompat.glShaderSource(id, source);
        GLCompat.glCompileShader(id);

        if (GLCompat.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GLCompat.glGetShaderInfoLog(id, 4096);
            GLCompat.glDeleteShader(id);
            throw new IllegalStateException("EdgeGlow shader compile failed: " + log);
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
            throw new IllegalStateException("EdgeGlow shader link failed: " + GLCompat.glGetProgramInfoLog(p, 4096));
        }

        return p;
    }

    private boolean ensurePrograms() {
        if (this.failed) {
            return false;
        }

        if (this.progRim != 0) {
            return true;
        }

        try {
            this.progBand = program(BAND);
            this.progRim = program(RIM);
            this.locBandSrc = GLCompat.glGetUniformLocation(this.progBand, "src");
            this.locBandTexel = GLCompat.glGetUniformLocation(this.progBand, "texel");
            this.locBandRadius = GLCompat.glGetUniformLocation(this.progBand, "radius");
            this.locBandSoftness = GLCompat.glGetUniformLocation(this.progBand, "softness");
            this.locRimBand = GLCompat.glGetUniformLocation(this.progRim, "bandTex");
            this.locRimTint = GLCompat.glGetUniformLocation(this.progRim, "tint");
            this.locRimExposure = GLCompat.glGetUniformLocation(this.progRim, "exposure");
            return true;
        } catch (Throwable throwable) {
            Logging.warnTagged("GlowHeldItem", "EdgeGlow disabled: %s", throwable);
            this.failed = true;
            return false;
        }
    }

    private static int newTexture(int w, int h) {
        int id = GLCompat.glGenTextures();
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GLCompat.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer)null);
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
            this.maskTex = 0;
        }

        if (this.bandTex != 0) {
            GLCompat.glDeleteTextures(this.bandTex);
            this.bandTex = 0;
        }

        if (this.maskFbo != 0) {
            OpenGlHelper.advancedDeleteFrameBuffers(this.maskFbo);
            this.maskFbo = 0;
        }

        if (this.bandFbo != 0) {
            OpenGlHelper.advancedDeleteFrameBuffers(this.bandFbo);
            this.bandFbo = 0;
        }
    }

    private void ensureTargets(int w, int h) {
        if (w == this.width && h == this.height && this.maskFbo != 0) {
            return;
        }

        this.release();
        this.width = w;
        this.height = h;
        this.maskTex = newTexture(w, h);
        this.maskFbo = newFbo(this.maskTex);
        this.bandTex = newTexture(w, h);
        this.bandFbo = newFbo(this.bandTex);
    }

    /* ------------------------------------------------------------------ */

    public boolean begin() {
        return this.begin(2);
    }

    public boolean begin(int downsample) {
        if (!OpenGlHelper.isFramebufferEnabled() || !this.ensurePrograms()) {
            return false;
        }

        Minecraft mc = Minecraft.getMinecraft();
        int w = Math.max(1, mc.displayWidth / Math.max(1, downsample));
        int h = Math.max(1, mc.displayHeight / Math.max(1, downsample));
        this.savedFbo = mc.getFramebuffer().framebufferObject;
        this.savedViewport.clear();
        GLCompat.glGetInteger(GL11.GL_VIEWPORT, this.savedViewport);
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
        this.savedClear.clear();
        GLCompat.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, this.savedClear);
        GLCompat.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
        GLCompat.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GLCompat.glClearColor(this.savedClear.get(0), this.savedClear.get(1), this.savedClear.get(2), this.savedClear.get(3));
        this.active = true;
        return true;
    }

    /**
     * @param radiusPixels blur width in mask texels, this is the stroke thickness
     * @param softness     band contrast, higher is a harder edge
     */
    public void end(float r, float g, float b, float exposure, float radiusPixels, float softness) {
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

        // widen the silhouette and subtract the original coverage
        GLCompat.glDisable(GL11.GL_BLEND);
        GLCompat.glUseProgram(this.progBand);
        GLCompat.glUniform1i(this.locBandSrc, 0);
        GLCompat.glUniform2f(this.locBandTexel, 1.0F / this.width, 1.0F / this.height);
        GLCompat.glUniform1f(this.locBandRadius, Math.max(0.5F, radiusPixels));
        GLCompat.glUniform1f(this.locBandSoftness, softness);
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.bandFbo);
        GLCompat.glViewport(0, 0, this.width, this.height);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.maskTex);
        quad();

        // add the band onto the main framebuffer
        OpenGlHelper.advancedBindFramebuffer(FRAMEBUFFER, this.savedFbo);
        GLCompat.glViewport(
            this.savedViewport.get(0), this.savedViewport.get(1), this.savedViewport.get(2), this.savedViewport.get(3)
        );
        GLCompat.glUseProgram(this.progRim);
        GLCompat.glUniform1i(this.locRimBand, 0);
        GLCompat.glUniform3f(this.locRimTint, r, g, b);
        GLCompat.glUniform1f(this.locRimExposure, exposure);
        GLCompat.glEnable(GL11.GL_BLEND);
        GLCompat.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        GLCompat.glActiveTexture(GL13.GL_TEXTURE0);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, this.bandTex);
        quad();

        GLCompat.glUseProgram(0);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GLCompat.glMatrixMode(GL11.GL_PROJECTION);
        GLCompat.glPopMatrix();
        GLCompat.glMatrixMode(GL11.GL_MODELVIEW);
        GLCompat.glPopMatrix();
        GlCaps.restore(caps);
    }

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
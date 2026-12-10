package yt.ren.astatine.render;

import java.util.ArrayDeque;

import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;

// I wanted to avoid GL emulation, but seems like that's effectively impossible
public final class GL {
    private GL() {
    }

    private static final int HEADER = 16;
    private static final int CAPACITY = (4 << 20) - 64;

    private static final int ENABLE = 1;
    private static final int DISABLE = 2;
    private static final int ALPHA_FUNC = 3;
    private static final int COLOR_MATERIAL = 4;
    private static final int DEPTH_FUNC = 5;
    private static final int DEPTH_MASK = 6;
    private static final int BLEND_FUNC = 7;
    private static final int FOG_MODE = 8;
    private static final int FOG_DENSITY = 9;
    private static final int FOG_START = 10;
    private static final int FOG_END = 11;
    private static final int FOG_COLOR = 12;
    private static final int FOG_RADIAL = 13;
    private static final int CULL_FACE = 14;
    private static final int POLYGON_OFFSET = 15;
    private static final int LOGIC_OP = 16;
    private static final int COLOR_MASK = 17;
    private static final int TEXGEN_MODE = 18;
    private static final int TEXGEN_PLANE = 19;
    private static final int ACTIVE_TEXTURE = 20;
    private static final int BIND_TEXTURE = 21;
    private static final int SHADE_MODEL = 22;
    private static final int VIEWPORT = 23;
    private static final int LINE_WIDTH = 24;
    private static final int CLEAR_COLOR = 25;
    private static final int CLEAR_DEPTH = 26;
    private static final int COLOR = 27;
    private static final int NORMAL = 28;
    private static final int TEXCOORD = 29;
    private static final int OVERLAY = 30;
    private static final int CLEAR_OVERLAY = 31;
    private static final int PUSH_ATTRIB = 32;
    private static final int POP_ATTRIB = 33;
    private static final int MATRIX_MODE = 34;
    private static final int LOAD_IDENTITY = 35;
    private static final int PUSH_MATRIX = 36;
    private static final int POP_MATRIX = 37;
    private static final int ORTHO = 38;
    private static final int ROTATE = 39;
    private static final int PART_TRANSFORM = 120;
    private static final int SCALE = 40;
    private static final int TRANSLATE = 41;
    private static final int MULT_MATRIX = 42;
    private static final int PERSPECTIVE = 43;
    private static final int LIGHT = 44;
    private static final int LIGHT_MODEL_AMBIENT = 45;
    private static final int TEXTURE_PARAMETER = 46;
    private static final int CLEAR = 47;
    private static final int BIND_FRAMEBUFFER = 48;
    private static final int RELEASE_MESH = 49;
    private static final int DRAW_IDS = 50;
    private static final int SCISSOR = 60;
    private static final int BLEND_EQUATION = 61;
    private static final int PROGRAM = 62;
    private static final int PROGRAM_PARAMETERS = 63;
    private static final int CUSTOM_PROGRAM = 64;
    private static final int PROGRAM_DATA = 65;

    private static long cell = 0L;

    // luka: what glIsEnabled / glGet* have to answer now that no OpenGL context exists
    // luka (2026-12-01): plain words, not a BitSet. BitSet.clear rescans down to the highest set bit, and texture 2D
    // (0x9000 + unit) sits at the top, so every disableTexture in GUI drawing walked ~500 words (6 % of a tab list frame)
    private static final long[] capabilities = new long[0x9100 >>> 6];
    private static int unit = 0;
    private static int currentMatrixMode = 0x1700;
    private static boolean currentDepthMask = true;
    private static float currentLineWidth = 1f;

    // luka: state glPopAttrib has to put back and the native attribute stack does not cover. GlStateManager caches these
    // values, so a change left behind by a mod's push/pop would otherwise stay in force.
    private static final int[] blendValues = new int[] { 1, 0, 1, 0 };
    private static int depthFunctionValue = 0x0201;
    private static float depthClearValue = 1f;
    private static int alphaFunctionValue = 0x0207;
    private static float alphaReferenceValue = 0f;
    private static int colorMaskValue = 15;
    private static int cullFaceValue = 0x0405;
    private static final float[] clearColorValues = new float[] { 0f, 0f, 0f, 0f };
    private static final int[] viewportValues = new int[] { 0, 0, 0, 0 };
    private static final long[] boundTextures = new long[8];

    private static final class SavedAttributes {
        final int mask;
        final long[] capabilities;
        final int[] blend;
        final int depthFunction;
        final boolean depthMask;
        final float depthClear;
        final int alphaFunction;
        final float alphaReference;
        final int colorMask;
        final int cullFace;
        final float[] clearColor;
        final int[] viewport;
        final float[] color;
        final int unit;
        final long[] textures;

        SavedAttributes(int mask, long[] capabilities, int[] blend, int depthFunction, boolean depthMask,
                float depthClear, int alphaFunction, float alphaReference, int colorMask, int cullFace,
                float[] clearColor, int[] viewport, float[] color, int unit, long[] textures) {
            this.mask = mask;
            this.capabilities = capabilities;
            this.blend = blend;
            this.depthFunction = depthFunction;
            this.depthMask = depthMask;
            this.depthClear = depthClear;
            this.alphaFunction = alphaFunction;
            this.alphaReference = alphaReference;
            this.colorMask = colorMask;
            this.cullFace = cullFace;
            this.clearColor = clearColor;
            this.viewport = viewport;
            this.color = color;
            this.unit = unit;
            this.textures = textures;
        }
    }

    private static final ArrayDeque<SavedAttributes> attributeStack = new ArrayDeque<SavedAttributes>();

    /** Source colour, destination colour, source alpha, destination alpha. */
    public static int blendValue(int index) {
        return blendValues[index];
    }

    public static int depthFunctionValue() {
        return depthFunctionValue;
    }

    public static int alphaFunctionValue() {
        return alphaFunctionValue;
    }

    public static float alphaReferenceValue() {
        return alphaReferenceValue;
    }

    public static int cullFaceValue() {
        return cullFaceValue;
    }

    private static final int CURRENT_BIT = 0x1;
    private static final int POLYGON_BIT = 0x8;
    private static final int DEPTH_BUFFER_BIT = 0x100;
    private static final int VIEWPORT_BIT = 0x800;
    private static final int COLOR_BUFFER_BIT = 0x4000;
    private static final int TEXTURE_BIT = 0x40000;

    public static final float[] currentColor = new float[] { 1f, 1f, 1f, 1f };

    /**
     * 自 {@code glNewList} 以来有没有调过颜色。
     *
     * <p>决定 {@code glCallList} 要不要恢复颜色，非常关键：真实 OpenGL 里只有**列表内部**调过的 {@code glColor}
     * 才会被录进列表、每次重放重新执行；列表里没设过颜色的，重放后当前颜色**保持不变**。
     *
     * <p>两种写法在 1.7.10 里都有：
     * <ul>
     *   <li>{@code RenderGlobal.renderClouds} 把 {@code setColorRGBA_F} 写在 {@code glNewList}/{@code glEndList} 之间
     *       → 属于"列表自己设过"，重放时必须恢复，否则云每 20 tick 才有一帧颜色是对的（脉动）。
     *   <li>{@code HitAfterimageRenderer}/{@code HitColorMod} 是"调用方在 {@code glCallList} 之前设颜色"，
     *       列表里没设过 → 不能覆盖，否则残影和受伤红闪全变纯白。
     * </ul>
     */
    public static boolean colorSet;

    public static final float[] currentNormal = new float[] { 0f, 0f, 1f };

    // ---- luka: 状态去重（shadow state） ----
    //
    // 每一项在发命令之前先和这里的影子值比一次：一样就不发。native 侧每条命令都要走一遍
    // switch + 状态置位，1200 条/帧里有 700 条是这样的小 state 命令，重复的占大头。
    //
    // 只对"赋值型"状态（= 而不是 +=）这么做。矩阵操作（translate/rotate/scale）、glPushMatrix/glPopMatrix、
    // glBegin/glEnd、glClear、逐顶点数据（glVertex/glNormal/glTexCoord）一律不去重：它们不是赋值，
    // 同样的参数连续出现两次是两次效果（translate(0,1,0) 两次就是升高两格）。
    //
    // 影子的一致性来源：pushAttributes/popAttributes 已经把 capabilities/boundTextures/blend/... 整套克隆并
    // 在 pop 时还原（native 侧 POP_ATTRIB 也按同一个 mask 还原），所以去重不会和 native 走散。
    private static int shadeModelValue = 0x1D01;   // GL_SMOOTH
    private static float offsetFactorValue = 0f;
    private static float offsetUnitsValue = 0f;
    private static int colorMaterialValue = -1;    // -1 = 还不知道，第一次一定发
    private static int logicOpValue = -1;

    private static final int D_ENABLE = 0, D_DISABLE = 1, D_COLOR = 2, D_BIND_TEXTURE = 3, D_ALPHA_FUNC = 4,
        D_BLEND_FUNC = 5, D_DEPTH_FUNC = 6, D_DEPTH_MASK = 7, D_COLOR_MASK = 8, D_CULL_FACE = 9, D_SHADE_MODEL = 10,
        D_POLYGON_OFFSET = 11, D_COLOR_MATERIAL = 12, D_LOGIC_OP = 13, D_KINDS = 14;

    private static final long[] deduped = new long[D_KINDS];
    private static final String[] dedupedNames = {
        "enable", "disable", "color", "bindTexture", "alphaFunc", "blendFunc", "depthFunc", "depthMask", "colorMask",
        "cullFace", "shadeModel", "polygonOffset", "colorMaterial", "logicOp"
    };
    private static long emitted;
    private static int dedupeFrames;

    /** 一条命令真的发出去了：在唯一的出入口 begin() 里数。 */
    private static void countEmitted() {
        emitted++;
    }

    /**
     * 每帧末尾调一次（{@code VulkanBoot.present}）。每 240 帧打一行，看得到"发了多少 / 省了多少"：
     * {@code [glcompat] /frame: emitted=... deduped=... (enable=... disable=... ...)}。
     */
    public static void frameDone() {
        if (++dedupeFrames < 240) return;
        StringBuilder text = new StringBuilder(256);
        text.append("[glcompat] /frame: emitted=").append(emitted / dedupeFrames).append(" deduped=");
        long total = 0;
        for (int kind = 0; kind < D_KINDS; kind++) total += deduped[kind];
        text.append(total / dedupeFrames).append(" (");
        boolean first = true;
        for (int kind = 0; kind < D_KINDS; kind++) {
            if (deduped[kind] == 0) continue;
            if (!first) text.append(' ');
            text.append(dedupedNames[kind]).append('=').append(deduped[kind] / dedupeFrames);
            first = false;
        }
        text.append(')');
        System.out.println(text);
        yt.ren.astatine.compat.GLCompat.reportListMerge(dedupeFrames);
        java.util.Arrays.fill(deduped, 0L);
        emitted = 0;
        dedupeFrames = 0;
    }

    private static int capabilityKey(int capability) {
        return capability == 0x0DE1 ? 0x9000 + unit : capability & 0x8FFF;
    }

    public static boolean isEnabled(int capability) {
        int key = capabilityKey(capability);
        return ((capabilities[key >>> 6] >>> key) & 1L) != 0L;
    }

    public static int activeUnit() {
        return unit;
    }

    public static int matrixModeValue() {
        return currentMatrixMode;
    }

    public static boolean depthMaskValue() {
        return currentDepthMask;
    }

    public static float lineWidthValue() {
        return currentLineWidth;
    }

    public static void blendEquation(boolean max) {
        op(BLEND_EQUATION, max ? 1 : 0);
    }

    public static void program(int kind) {
        op(PROGRAM, kind);
    }

    public static void programParameters(float a, float b, float c) {
        op(PROGRAM_PARAMETERS, a, b, c);
    }

    // luka: a mod's own GLSL program (compat/CustomProgram), 0 for none
    public static void customProgram(int id) {
        op(CUSTOM_PROGRAM, id);
    }

    // luka: that program's uniform words, in the slots CustomProgram assigned
    public static void programData(int[] words, int count) {
        long at = begin(PROGRAM_DATA, 1 + count);
        Memory.putInt(at, count);
        for (int i = 0; i < count; i++) Memory.putInt(at + 4 + i * 4L, words[i]);
    }

    private static long currentFramebuffer = 0L;

    public static long framebufferValue() {
        return currentFramebuffer;
    }

    public static void scissor(int x, int y, int width, int height) {
        long at = begin(SCISSOR, 4);
        Memory.putInt(at, x);
        Memory.putInt(at + 4, y);
        Memory.putInt(at + 8, width);
        Memory.putInt(at + 12, height);
    }

    public static void attach() {
        cell = Native.streamAddress();
    }

    private static long begin(int code, int slots) {
        countEmitted();
        int bytes = 4 + slots * 4;
        long base = Memory.getLong(cell);
        int used = Memory.getInt(base);
        if (used + bytes > CAPACITY) {
            Native.flush();
            base = Memory.getLong(cell);
            used = Memory.getInt(base);
        }
        Memory.putInt(base, used + bytes);
        long at = base + HEADER + used;
        Memory.putInt(at, code);
        return at + 4;
    }

    private static void op(int code) {
        begin(code, 0);
    }

    private static void op(int code, int a) {
        Memory.putInt(begin(code, 1), a);
    }

    private static void op(int code, float a) {
        Memory.putFloat(begin(code, 1), a);
    }

    private static void op(int code, long a) {
        Memory.putLong(begin(code, 2), a);
    }

    private static void op(int code, int a, int b) {
        long at = begin(code, 2);
        Memory.putInt(at, a);
        Memory.putInt(at + 4, b);
    }

    private static void op(int code, float a, float b, float c) {
        long at = begin(code, 3);
        Memory.putFloat(at, a);
        Memory.putFloat(at + 4, b);
        Memory.putFloat(at + 8, c);
    }

    private static void op(int code, float a, float b, float c, float d) {
        long at = begin(code, 4);
        Memory.putFloat(at, a);
        Memory.putFloat(at + 4, b);
        Memory.putFloat(at + 8, c);
        Memory.putFloat(at + 12, d);
    }

    private static void op(int code, int a, int b, float c, float d, float e, float f) {
        long at = begin(code, 6);
        Memory.putInt(at, a);
        Memory.putInt(at + 4, b);
        Memory.putFloat(at + 8, c);
        Memory.putFloat(at + 12, d);
        Memory.putFloat(at + 16, e);
        Memory.putFloat(at + 20, f);
    }

    public static void enable(int capability) {
        int key = capabilityKey(capability);
        int index = key >>> 6;
        long bit = 1L << key;
        if ((capabilities[index] & bit) != 0L) {
            deduped[D_ENABLE]++;
            return;
        }
        DrawState.enable(capability, true);
        capabilities[index] = capabilities[index] | bit;
        op(ENABLE, capability);
    }

    public static void disable(int capability) {
        int key = capabilityKey(capability);
        int index = key >>> 6;
        long bit = 1L << key;
        if ((capabilities[index] & bit) == 0L) {
            deduped[D_DISABLE]++;
            return;
        }
        DrawState.enable(capability, false);
        capabilities[index] = capabilities[index] & ~bit;
        op(DISABLE, capability);
    }

    public static void alphaFunc(int function, float reference) {
        if (function == alphaFunctionValue && reference == alphaReferenceValue) {
            deduped[D_ALPHA_FUNC]++;
            return;
        }
        DrawState.alphaFunc(function, reference);
        alphaFunctionValue = function;
        alphaReferenceValue = reference;
        long at = begin(ALPHA_FUNC, 2);
        Memory.putInt(at, function);
        Memory.putFloat(at + 4, reference);
    }

    public static void colorMaterial(int mode) {
        if (mode == colorMaterialValue) {
            deduped[D_COLOR_MATERIAL]++;
            return;
        }
        colorMaterialValue = mode;
        op(COLOR_MATERIAL, mode);
    }

    public static void depthFunc(int function) {
        if (function == depthFunctionValue) {
            deduped[D_DEPTH_FUNC]++;
            return;
        }
        DrawState.depthFunc(function);
        depthFunctionValue = function;
        op(DEPTH_FUNC, function);
    }

    public static void depthMask(boolean mask) {
        if (mask == currentDepthMask) {
            deduped[D_DEPTH_MASK]++;
            return;
        }
        DrawState.depthMask(mask);
        currentDepthMask = mask;
        op(DEPTH_MASK, mask ? 1 : 0);
    }

    public static void blendFunc(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
        if (sourceColor == blendValues[0] && destinationColor == blendValues[1] && sourceAlpha == blendValues[2] &&
            destinationAlpha == blendValues[3]) {
            deduped[D_BLEND_FUNC]++;
            return;
        }
        DrawState.blendFunc(sourceColor, destinationColor, sourceAlpha, destinationAlpha);
        blendValues[0] = sourceColor;
        blendValues[1] = destinationColor;
        blendValues[2] = sourceAlpha;
        blendValues[3] = destinationAlpha;
        long at = begin(BLEND_FUNC, 4);
        Memory.putInt(at, sourceColor);
        Memory.putInt(at + 4, destinationColor);
        Memory.putInt(at + 8, sourceAlpha);
        Memory.putInt(at + 12, destinationAlpha);
    }

    public static void fogMode(int mode) {
        op(FOG_MODE, mode);
    }

    public static void fogDensity(float density) {
        op(FOG_DENSITY, density);
    }

    public static void fogStart(float start) {
        op(FOG_START, start);
    }

    public static void fogEnd(float end) {
        op(FOG_END, end);
    }

    public static void fogColor(float r, float g, float b, float a) {
        op(FOG_COLOR, r, g, b, a);
    }

    public static void fogRadial(boolean radial) {
        op(FOG_RADIAL, radial ? 1 : 0);
    }

    public static void cullFace(int face) {
        if (face == cullFaceValue) {
            deduped[D_CULL_FACE]++;
            return;
        }
        DrawState.cullFace(face);
        cullFaceValue = face;
        op(CULL_FACE, face);
    }

    public static void polygonOffset(float factor, float units) {
        if (factor == offsetFactorValue && units == offsetUnitsValue) {
            deduped[D_POLYGON_OFFSET]++;
            return;
        }
        DrawState.polygonOffset(factor, units);
        offsetFactorValue = factor;
        offsetUnitsValue = units;
        long at = begin(POLYGON_OFFSET, 2);
        Memory.putFloat(at, factor);
        Memory.putFloat(at + 4, units);
    }

    public static void logicOp(int mode) {
        if (mode == logicOpValue) {
            deduped[D_LOGIC_OP]++;
            return;
        }
        logicOpValue = mode;
        DrawState.logicOp(mode);
        op(LOGIC_OP, mode);
    }

    public static void colorMask(boolean r, boolean g, boolean b, boolean a) {
        int mask = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0);
        if (mask == colorMaskValue) {
            deduped[D_COLOR_MASK]++;
            return;
        }
        DrawState.colorMask(mask);
        colorMaskValue = mask;
        op(COLOR_MASK, mask);
    }

    public static void texGenMode(int coordinate, int mode) {
        op(TEXGEN_MODE, coordinate, mode);
    }

    public static void texGenPlane(int coordinate, int parameter, float x, float y, float z, float w) {
        op(TEXGEN_PLANE, coordinate, parameter, x, y, z, w);
    }

    public static void activeTexture(int unit) {
        GL.unit = unit & 7;
        GLState.activeTexture(unit);
        DrawState.activeTexture(unit);
        op(ACTIVE_TEXTURE, unit);
    }

    public static void bindTexture(long texture) {
        if (boundTextures[unit] == texture) {
            deduped[D_BIND_TEXTURE]++;
            return;
        }
        DrawState.bindTexture(texture);
        boundTextures[unit] = texture;
        op(BIND_TEXTURE, texture);
    }

    public static void shadeModel(int mode) {
        if (mode == shadeModelValue) {
            deduped[D_SHADE_MODEL]++;
            return;
        }
        shadeModelValue = mode;
        DrawState.shadeModel(mode);
        op(SHADE_MODEL, mode);
    }

    public static void viewport(int x, int y, int width, int height) {
        GLState.viewport(x, y, width, height);
        viewportValues[0] = x;
        viewportValues[1] = y;
        viewportValues[2] = width;
        viewportValues[3] = height;
        long at = begin(VIEWPORT, 4);
        Memory.putInt(at, x);
        Memory.putInt(at + 4, y);
        Memory.putInt(at + 8, width);
        Memory.putInt(at + 12, height);
    }

    public static void lineWidth(float width) {
        currentLineWidth = width;
        op(LINE_WIDTH, width);
    }

    public static void clearColor(float r, float g, float b, float a) {
        clearColorValues[0] = r;
        clearColorValues[1] = g;
        clearColorValues[2] = b;
        clearColorValues[3] = a;
        op(CLEAR_COLOR, r, g, b, a);
    }

    public static void clearDepth(float depth) {
        depthClearValue = depth;
        op(CLEAR_DEPTH, depth);
    }

    public static void color(float r, float g, float b, float a) {
        // colorSet 必须无条件置位：它是"这个 display list 自己设过颜色"的判据（见 colorSet 的注释），
        // 即便这次和上次的颜色一样、命令被省掉，语义上列表也确实设过。
        boolean same = colorSet && currentColor[0] == r && currentColor[1] == g && currentColor[2] == b &&
                       currentColor[3] == a;
        colorSet = true;
        if (same) {
            deduped[D_COLOR]++;
            return;
        }
        currentColor[0] = r;
        currentColor[1] = g;
        currentColor[2] = b;
        currentColor[3] = a;
        op(COLOR, r, g, b, a);
    }

    public static void normal(float x, float y, float z) {
        currentNormal[0] = x;
        currentNormal[1] = y;
        currentNormal[2] = z;
        op(NORMAL, x, y, z);
    }

    public static void texCoord(int unit, float s, float t) {
        long at = begin(TEXCOORD, 3);
        Memory.putInt(at, unit);
        Memory.putFloat(at + 4, s);
        Memory.putFloat(at + 8, t);
    }

    public static void drawIds(int entity, int blockEntity, int item) {
        long at = begin(DRAW_IDS, 3);
        Memory.putInt(at, entity);
        Memory.putInt(at + 4, blockEntity);
        Memory.putInt(at + 8, item);
    }

    public static void overlay(float r, float g, float b, float a) {
        op(OVERLAY, r, g, b, a);
    }

    public static void clearOverlay() {
        op(CLEAR_OVERLAY);
    }

    public static void pushAttributes() {
        pushAttributes(0);
    }

    public static void pushAttributes(int mask) {
        attributeStack.addLast(
            new SavedAttributes(
                mask, capabilities.clone(), blendValues.clone(), depthFunctionValue, currentDepthMask,
                depthClearValue, alphaFunctionValue, alphaReferenceValue, colorMaskValue, cullFaceValue,
                clearColorValues.clone(), viewportValues.clone(), currentColor.clone(), unit, boundTextures.clone()
            )
        );
        DrawState.push();
        op(PUSH_ATTRIB, mask);
    }

    public static void popAttributes() {
        DrawState.pop();
        op(POP_ATTRIB);
        SavedAttributes saved = attributeStack.pollLast();
        if (saved == null) return;
        int mask = saved.mask;
        // glPushAttrib(0) 的语义是"什么都不保存、什么都不恢复"，所以 mask==0 时直接返回。
        // native 侧 RenderState::popAttributes() 现在也按同一个 mask 判断（PUSH_ATTRIB 会把 mask
        // 传给 native），两边一起才一致：
        //   · native 不看 mask 时，push(0) 之后 glDisable(GL_LIGHTING) 关掉的光照会在 pop 时被拉回
        //     push 时的 true，而这里因为 mask==0 保持 false —— 两边 desync，HUD 里直接改状态的绘制
        //     （3D 歌词）就一直带着 LIGHTING 画，lit() 输出 color * sceneAmbient(0.4)，
        //     实测压暗到 0.36 倍（0.4 × 字形采样 0.91）。
        if (mask == 0) return;
        System.arraycopy(saved.capabilities, 0, capabilities, 0, capabilities.length);
        if ((mask & COLOR_BUFFER_BIT) != 0) {
            blendFunc(saved.blend[0], saved.blend[1], saved.blend[2], saved.blend[3]);
            alphaFunc(saved.alphaFunction, saved.alphaReference);
            colorMask((saved.colorMask & 1) != 0, (saved.colorMask & 2) != 0, (saved.colorMask & 4) != 0, (saved.colorMask & 8) != 0);
            clearColor(saved.clearColor[0], saved.clearColor[1], saved.clearColor[2], saved.clearColor[3]);
        }
        if ((mask & DEPTH_BUFFER_BIT) != 0) {
            depthFunc(saved.depthFunction);
            depthMask(saved.depthMask);
            clearDepth(saved.depthClear);
        }
        if ((mask & POLYGON_BIT) != 0) cullFace(saved.cullFace);
        if ((mask & VIEWPORT_BIT) != 0) viewport(saved.viewport[0], saved.viewport[1], saved.viewport[2], saved.viewport[3]);
        if ((mask & CURRENT_BIT) != 0) color(saved.color[0], saved.color[1], saved.color[2], saved.color[3]);
        if ((mask & TEXTURE_BIT) != 0) {
            for (int index = 0; index < boundTextures.length; index++) {
                if (boundTextures[index] == saved.textures[index]) continue;
                activeTexture(index);
                bindTexture(saved.textures[index]);
            }
            activeTexture(saved.unit);
        }
    }

    public static void matrixMode(int mode) {
        currentMatrixMode = mode;
        GLState.matrixMode(mode);
        op(MATRIX_MODE, mode);
    }

    public static void loadIdentity() {
        GLState.loadIdentity();
        op(LOAD_IDENTITY);
    }

    public static void pushMatrix() {
        GLState.pushMatrix();
        op(PUSH_MATRIX);
    }

    public static void popMatrix() {
        GLState.popMatrix();
        op(POP_MATRIX);
    }

    public static void ortho(float left, float right, float bottom, float top, float near, float far) {
        GLState.ortho(left, right, bottom, top, near, far);
        long at = begin(ORTHO, 6);
        Memory.putFloat(at, left);
        Memory.putFloat(at + 4, right);
        Memory.putFloat(at + 8, bottom);
        Memory.putFloat(at + 12, top);
        Memory.putFloat(at + 16, near);
        Memory.putFloat(at + 20, far);
    }

    /** luka: see GLState.partTransform. Only valid while the modelview matrix is current, which is always so for model parts. */
    public static void partTransform(float x, float y, float z, float rotationZ, float rotationY, float rotationX) {
        // luka: a part at the origin with no turn changes nothing (common in armour and head models)
        if (x == 0f && y == 0f && z == 0f && rotationZ == 0f && rotationY == 0f && rotationX == 0f) return;
        GLState.partTransform(x, y, z, rotationZ, rotationY, rotationX);
        long at = begin(PART_TRANSFORM, 6);
        Memory.putFloat(at, x);
        Memory.putFloat(at + 4, y);
        Memory.putFloat(at + 8, z);
        Memory.putFloat(at + 12, rotationZ);
        Memory.putFloat(at + 16, rotationY);
        Memory.putFloat(at + 20, rotationX);
    }

    public static void rotate(float angle, float x, float y, float z) {
        if (angle == 0f) return;
        GLState.rotate(angle, x, y, z);
        op(ROTATE, angle, x, y, z);
    }

    public static void scale(float x, float y, float z) {
        GLState.scale(x, y, z);
        op(SCALE, x, y, z);
    }

    public static void translate(float x, float y, float z) {
        GLState.translate(x, y, z);
        op(TRANSLATE, x, y, z);
    }

    public static void multMatrix(long matrix) {
        GLState.multMatrix(matrix);
        Memory.copy(matrix, begin(MULT_MATRIX, 16), 64);
    }

    public static void perspective(float fovy, float aspect, float near, float far) {
        GLState.perspective(fovy, aspect, near, far);
        op(PERSPECTIVE, fovy, aspect, near, far);
    }

    public static void light(int light, int parameter, float x, float y, float z, float w) {
        op(LIGHT, light, parameter, x, y, z, w);
    }

    public static void lightModelAmbient(float r, float g, float b, float a) {
        op(LIGHT_MODEL_AMBIENT, r, g, b, a);
    }

    public static void textureParameter(int name, float value) {
        long at = begin(TEXTURE_PARAMETER, 2);
        Memory.putInt(at, name);
        Memory.putFloat(at + 4, value);
    }

    public static void clear(int mask) {
        op(CLEAR, mask);
    }

    public static void bindFramebuffer(long framebuffer) {
        currentFramebuffer = framebuffer;
        currentReadFramebuffer = framebuffer;
        op(BIND_FRAMEBUFFER, framebuffer);
    }

    // luka: OpenGL keeps a draw and a read framebuffer (GL_DRAW_FRAMEBUFFER, GL_READ_FRAMEBUFFER). The renderer
    // draws into one target; the read one only matters to copies and blits, which GLCompat points at it.
    private static long currentReadFramebuffer = 0L;

    public static long readFramebufferValue() {
        return currentReadFramebuffer;
    }

    public static void bindDrawFramebuffer(long framebuffer) {
        currentFramebuffer = framebuffer;
        op(BIND_FRAMEBUFFER, framebuffer);
    }

    public static void bindReadFramebuffer(long framebuffer) {
        currentReadFramebuffer = framebuffer;
    }

    public static void releaseMesh(long mesh) {
        op(RELEASE_MESH, mesh);
    }
}

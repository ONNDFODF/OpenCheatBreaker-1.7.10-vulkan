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

    public static final float[] currentNormal = new float[] { 0f, 0f, 1f };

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
        DrawState.enable(capability, true);
        int key = capabilityKey(capability);
        capabilities[key >>> 6] = capabilities[key >>> 6] | (1L << key);
        op(ENABLE, capability);
    }

    public static void disable(int capability) {
        DrawState.enable(capability, false);
        int key = capabilityKey(capability);
        capabilities[key >>> 6] = capabilities[key >>> 6] & ~(1L << key);
        op(DISABLE, capability);
    }

    public static void alphaFunc(int function, float reference) {
        DrawState.alphaFunc(function, reference);
        alphaFunctionValue = function;
        alphaReferenceValue = reference;
        long at = begin(ALPHA_FUNC, 2);
        Memory.putInt(at, function);
        Memory.putFloat(at + 4, reference);
    }

    public static void colorMaterial(int mode) {
        op(COLOR_MATERIAL, mode);
    }

    public static void depthFunc(int function) {
        DrawState.depthFunc(function);
        depthFunctionValue = function;
        op(DEPTH_FUNC, function);
    }

    public static void depthMask(boolean mask) {
        DrawState.depthMask(mask);
        currentDepthMask = mask;
        op(DEPTH_MASK, mask ? 1 : 0);
    }

    public static void blendFunc(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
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
        DrawState.cullFace(face);
        cullFaceValue = face;
        op(CULL_FACE, face);
    }

    public static void polygonOffset(float factor, float units) {
        DrawState.polygonOffset(factor, units);
        long at = begin(POLYGON_OFFSET, 2);
        Memory.putFloat(at, factor);
        Memory.putFloat(at + 4, units);
    }

    public static void logicOp(int mode) {
        DrawState.logicOp(mode);
        op(LOGIC_OP, mode);
    }

    public static void colorMask(boolean r, boolean g, boolean b, boolean a) {
        int mask = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0);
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
        DrawState.bindTexture(texture);
        boundTextures[unit] = texture;
        op(BIND_TEXTURE, texture);
    }

    public static void shadeModel(int mode) {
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
        op(PUSH_ATTRIB);
    }

    public static void popAttributes() {
        DrawState.pop();
        op(POP_ATTRIB);
        SavedAttributes saved = attributeStack.pollLast();
        if (saved == null) return;
        int mask = saved.mask;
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

    // ---- display lists: the fixed-function state a list's geometry was recorded with (see GLCompat.glCallList) ----
    /*
     * A display list replays the state it was compiled with, not the caller's. GLCompat records a list's geometry as GPU
     * meshes, so without this the state at replay time is what a draw sees: a mod that turns GL_DEPTH_TEST off, records
     * text, and turns it back on got its text depth tested against the world when the list was replayed later (the
     * lyrics HUD dropping out from behind terrain). Frozen here per recorded draw, thawed with nothing but the
     * differences, so a list whose draws agree with the caller's state costs a handful of reads and no commands.
     */

    /** The capabilities a display list freezes. GL_TEXTURE_2D is per unit, so it is kept apart. */
    private static final int[] FROZEN_CAPS = {
        0x0B71, // GL_DEPTH_TEST
        0x0BE2, // GL_BLEND
        0x0B44, // GL_CULL_FACE
        0x3000, // GL_ALPHA_TEST
        0x0B50, // GL_LIGHTING
        0x0B60, // GL_FOG
        0x8037, // GL_POLYGON_OFFSET_FILL
        0x0B57, // GL_COLOR_MATERIAL
        0x0BA1, // GL_NORMALIZE
        0x803A, // GL_RESCALE_NORMAL
    };

    private static final int GL_TEXTURE_2D = 0x0DE1;

    /** One frozen piece of the fixed-function state. */
    public static final class Frozen {
        final int caps;
        final int[] blend;
        final int depthFunction;
        final int alphaFunction;
        final int colorMask;
        final int cullFace;
        final int unit;
        final boolean depthMask;
        final boolean texture2D;
        final float alphaReference;
        final float[] color;

        Frozen(int caps, int[] blend, int depthFunction, boolean depthMask, int alphaFunction, float alphaReference,
                int colorMask, int cullFace, float[] color, int unit, boolean texture2D) {
            this.caps = caps;
            this.blend = blend;
            this.depthFunction = depthFunction;
            this.depthMask = depthMask;
            this.alphaFunction = alphaFunction;
            this.alphaReference = alphaReference;
            this.colorMask = colorMask;
            this.cullFace = cullFace;
            this.color = color;
            this.unit = unit;
            this.texture2D = texture2D;
        }

        /** GL_DEPTH_TEST as it was when this piece was frozen (diagnostics: see GLCompat.frozenDepthDiffs). */
        public boolean depthTest() {
            return (caps & 1) != 0;
        }
    }

    public static Frozen freezeState() {
        int caps = 0;
        for (int index = 0; index < FROZEN_CAPS.length; index++) {
            if (isEnabled(FROZEN_CAPS[index])) caps |= 1 << index;
        }
        return new Frozen(caps, blendValues.clone(), depthFunctionValue, currentDepthMask, alphaFunctionValue,
                          alphaReferenceValue, colorMaskValue, cullFaceValue, currentColor.clone(), unit,
                          isEnabled(GL_TEXTURE_2D));
    }

    /** Makes {@code frozen} the current state, emitting only the differences. */
    public static void thawState(Frozen frozen) {
        if (frozen.unit != unit) activeTexture(frozen.unit);
        int caps = 0;
        for (int index = 0; index < FROZEN_CAPS.length; index++) {
            if (isEnabled(FROZEN_CAPS[index])) caps |= 1 << index;
        }
        int diff = caps ^ frozen.caps;
        for (int index = 0; index < FROZEN_CAPS.length; index++) {
            if ((diff & (1 << index)) == 0) continue;
            if ((frozen.caps & (1 << index)) != 0) enable(FROZEN_CAPS[index]);
            else disable(FROZEN_CAPS[index]);
        }
        if (frozen.texture2D != isEnabled(GL_TEXTURE_2D)) {
            if (frozen.texture2D) enable(GL_TEXTURE_2D);
            else disable(GL_TEXTURE_2D);
        }
        if (frozen.blend[0] != blendValues[0] || frozen.blend[1] != blendValues[1] || frozen.blend[2] != blendValues[2]
            || frozen.blend[3] != blendValues[3]) {
            blendFunc(frozen.blend[0], frozen.blend[1], frozen.blend[2], frozen.blend[3]);
        }
        if (frozen.depthFunction != depthFunctionValue) depthFunc(frozen.depthFunction);
        if (frozen.depthMask != currentDepthMask) depthMask(frozen.depthMask);
        if (frozen.alphaFunction != alphaFunctionValue || frozen.alphaReference != alphaReferenceValue) {
            alphaFunc(frozen.alphaFunction, frozen.alphaReference);
        }
        if (frozen.colorMask != colorMaskValue) {
            colorMask((frozen.colorMask & 1) != 0, (frozen.colorMask & 2) != 0, (frozen.colorMask & 4) != 0,
                      (frozen.colorMask & 8) != 0);
        }
        if (frozen.cullFace != cullFaceValue) cullFace(frozen.cullFace);
        if (frozen.color[0] != currentColor[0] || frozen.color[1] != currentColor[1] || frozen.color[2] != currentColor[2]
            || frozen.color[3] != currentColor[3]) {
            color(frozen.color[0], frozen.color[1], frozen.color[2], frozen.color[3]);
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

package yt.ren.astatine.render;

import java.util.ArrayDeque;

public final class DrawState {
    private DrawState() {
    }

    public static final int BLEND = 0x0BE2;
    public static final int DEPTH_TEST = 0x0B71;
    public static final int CULL_FACE = 0x0B44;
    public static final int ALPHA_TEST = 0x0BC0;
    public static final int TEXTURE_2D = 0x0DE1;
    public static final int FOG = 0x0B60;
    public static final int LIGHTING = 0x0B50;
    public static final int POLYGON_OFFSET_FILL = 0x8037;
    public static final int COLOR_LOGIC_OP = 0x0BF2;
    private static final int FLAT = 0x1D00;
    private static final int UNITS = 8;

    private static final class Values {
        boolean blend = false;
        boolean depthTest = false;
        boolean cull = false;
        boolean alphaTest = false;
        boolean fog = false;
        boolean lighting = false;
        boolean polygonOffset = false;
        boolean logicOp = false;
        boolean flatShading = false;
        final boolean[] textures = new boolean[UNITS];
        int alphaFunction = 0x0207;
        float alphaReference = 0f;
        int depthFunction = 0x0201;
        boolean depthMask = true;
        int sourceColor = 1;
        int destinationColor = 0;
        int sourceAlpha = 1;
        int destinationAlpha = 0;
        int cullFace = 0x0405;
        float offsetFactor = 0f;
        float offsetUnits = 0f;
        int colorMask = 15;
        int logicMode = 0x1503;

        Values copy() {
            Values copy = new Values();
            copy.blend = blend;
            copy.depthTest = depthTest;
            copy.cull = cull;
            copy.alphaTest = alphaTest;
            copy.fog = fog;
            copy.lighting = lighting;
            copy.polygonOffset = polygonOffset;
            copy.logicOp = logicOp;
            copy.flatShading = flatShading;
            System.arraycopy(textures, 0, copy.textures, 0, UNITS);
            copy.alphaFunction = alphaFunction;
            copy.alphaReference = alphaReference;
            copy.depthFunction = depthFunction;
            copy.depthMask = depthMask;
            copy.sourceColor = sourceColor;
            copy.destinationColor = destinationColor;
            copy.sourceAlpha = sourceAlpha;
            copy.destinationAlpha = destinationAlpha;
            copy.cullFace = cullFace;
            copy.offsetFactor = offsetFactor;
            copy.offsetUnits = offsetUnits;
            copy.colorMask = colorMask;
            copy.logicMode = logicMode;
            return copy;
        }
    }

    private static Values values = new Values();
    private static final ArrayDeque<Values> stack = new ArrayDeque<Values>();
    private static int unit = 0;
    private static final long[] bound = new long[UNITS];

    private static int version = 0;

    /** 上游是一个对外只读的属性（private set）：Java 没有属性，所以这里是 private 字段 + 静态 getter。 */
    public static int getVersion() {
        return version;
    }

    private static void changed() {
        version++;
    }

    public static void enable(int capability, boolean enabled) {
        switch (capability) {
            case BLEND:
                values.blend = enabled;
                break;
            case DEPTH_TEST:
                values.depthTest = enabled;
                break;
            case CULL_FACE:
                values.cull = enabled;
                break;
            case ALPHA_TEST:
                values.alphaTest = enabled;
                break;
            case TEXTURE_2D:
                values.textures[unit] = enabled;
                break;
            case FOG:
                values.fog = enabled;
                break;
            case LIGHTING:
                values.lighting = enabled;
                break;
            case POLYGON_OFFSET_FILL:
                values.polygonOffset = enabled;
                break;
            case COLOR_LOGIC_OP:
                values.logicOp = enabled;
                break;
            default:
                return;
        }
        changed();
    }

    public static void alphaFunc(int function, float reference) {
        values.alphaFunction = function;
        values.alphaReference = reference;
        changed();
    }

    public static void depthFunc(int function) {
        values.depthFunction = function;
        changed();
    }

    public static void depthMask(boolean mask) {
        values.depthMask = mask;
        changed();
    }

    public static void blendFunc(int sourceColor, int destinationColor, int sourceAlpha, int destinationAlpha) {
        values.sourceColor = sourceColor;
        values.destinationColor = destinationColor;
        values.sourceAlpha = sourceAlpha;
        values.destinationAlpha = destinationAlpha;
        changed();
    }

    public static void cullFace(int face) {
        values.cullFace = face;
        changed();
    }

    public static void polygonOffset(float factor, float units) {
        values.offsetFactor = factor;
        values.offsetUnits = units;
        changed();
    }

    public static void colorMask(int mask) {
        values.colorMask = mask;
        changed();
    }

    public static void logicOp(int mode) {
        values.logicMode = mode;
        changed();
    }

    public static void shadeModel(int mode) {
        values.flatShading = mode == FLAT;
        changed();
    }

    public static void activeTexture(int value) {
        unit = value & (UNITS - 1);
    }

    public static void bindTexture(long texture) {
        bound[unit] = texture;
        changed();
    }

    public static void push() {
        stack.addLast(values.copy());
    }

    public static void pop() {
        Values previous = stack.pollLast();
        if (previous == null) return;
        values.blend = previous.blend;
        values.depthTest = previous.depthTest;
        values.cull = previous.cull;
        values.alphaTest = previous.alphaTest;
        values.fog = previous.fog;
        values.lighting = previous.lighting;
        values.polygonOffset = previous.polygonOffset;
        values.logicOp = previous.logicOp;
        values.flatShading = previous.flatShading;
        System.arraycopy(previous.textures, 0, values.textures, 0, UNITS);
        changed();
    }

    public static boolean blend() {
        return values.blend;
    }

    public static boolean depthTest() {
        return values.depthTest;
    }

    public static boolean cull() {
        return values.cull;
    }

    public static boolean alphaTest() {
        return values.alphaTest;
    }

    public static boolean fog() {
        return values.fog;
    }

    public static boolean lighting() {
        return values.lighting;
    }

    public static boolean polygonOffset() {
        return values.polygonOffset;
    }

    public static boolean logicOpEnabled() {
        return values.logicOp;
    }

    public static boolean flatShading() {
        return values.flatShading;
    }

    public static int logicMode() {
        return values.logicMode;
    }

    public static boolean textureEnabled(int unit) {
        return values.textures[unit & (UNITS - 1)];
    }

    public static long boundTexture(int unit) {
        return bound[unit & (UNITS - 1)];
    }

    public static int alphaFunction() {
        return values.alphaFunction;
    }

    public static float alphaReference() {
        return values.alphaReference;
    }

    public static int depthFunction() {
        return values.depthFunction;
    }

    public static boolean depthMask() {
        return values.depthMask;
    }

    public static int sourceColor() {
        return values.sourceColor;
    }

    public static int destinationColor() {
        return values.destinationColor;
    }

    public static int sourceAlpha() {
        return values.sourceAlpha;
    }

    public static int destinationAlpha() {
        return values.destinationAlpha;
    }

    public static int cullFace() {
        return values.cullFace;
    }

    public static float offsetFactor() {
        return values.offsetFactor;
    }

    public static float offsetUnits() {
        return values.offsetUnits;
    }

    public static int colorMask() {
        return values.colorMask;
    }
}

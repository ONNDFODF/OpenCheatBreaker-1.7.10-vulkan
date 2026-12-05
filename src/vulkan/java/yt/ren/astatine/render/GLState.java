package yt.ren.astatine.render;

import java.util.Arrays;

import yt.ren.astatine.memory.Memory;

public final class GLState {
    private GLState() {
    }

    private static final int MODELVIEW = 0x1700;
    private static final int PROJECTION = 0x1701;
    private static final int MODELVIEW_MATRIX = 0x0BA6;
    private static final int PROJECTION_MATRIX = 0x0BA7;
    private static final int TEXTURE_MATRIX = 0x0BA8;
    private static final int UNITS = 8;

    private static final class Stack {
        private final int depth;
        final float[] data;
        int offset = 0;

        Stack(int depth) {
            this.depth = depth;
            this.data = new float[depth * 16];
            identity();
        }

        void identity() {
            Arrays.fill(data, offset, offset + 16, 0f);
            data[offset] = 1f;
            data[offset + 5] = 1f;
            data[offset + 10] = 1f;
            data[offset + 15] = 1f;
        }

        void push() {
            if (offset + 16 >= depth * 16) return;
            System.arraycopy(data, offset, data, offset + 16, 16);
            offset += 16;
        }

        void pop() {
            if (offset > 0) offset -= 16;
        }
    }

    private static final Stack modelView = new Stack(32);
    private static final Stack projection = new Stack(4);
    private static final Stack[] textures = new Stack[UNITS];

    static {
        for (int i = 0; i < UNITS; i++) textures[i] = new Stack(10);
    }

    private static int mode = MODELVIEW;
    private static int unit = 0;
    private static final int[] viewport = new int[4];
    private static final float[] operand = new float[16];
    private static final float[] result = new float[16];

    // luka (2026-12-01, 120 armour stands: model part transforms and rotations were 45 % of the game thread). The same
    // angles come back every frame (a standing model, a held item's fixed turns), so sine and cosine are kept per angle
    // value in a small direct-mapped table; 0 needs no lookup at all.
    private static final int TRIG_SLOTS = 4096;
    private static final int[] trigKey = new int[TRIG_SLOTS * 2];
    private static final float[] trigSin = new float[TRIG_SLOTS * 2];
    private static final float[] trigCos = new float[TRIG_SLOTS * 2];
    private static float lastSin = 0f;
    private static float lastCos = 1f;

    static {
        Arrays.fill(trigKey, -1);
    }

    /** Sets [lastSin] and [lastCos] for [value]; degrees selects the second table (keys are the raw float bits). */
    private static void trig(float value, boolean degrees) {
        if (value == 0f) {
            lastSin = 0f;
            lastCos = 1f;
            return;
        }
        int bits = Float.floatToRawIntBits(value);
        int slot = ((bits * -0x61c88647) >>> 20) + (degrees ? TRIG_SLOTS : 0);
        if (trigKey[slot] != bits) {
            double radians = degrees ? value * (Math.PI / 180.0) : (double) value;
            trigSin[slot] = (float) Math.sin(radians);
            trigCos[slot] = (float) Math.cos(radians);
            trigKey[slot] = bits;
        }
        lastSin = trigSin[slot];
        lastCos = trigCos[slot];
    }

    /** Right-multiplies by a rotation about one axis (0 x, 1 y, 2 z): only two columns change. */
    private static void rotateAxis(Stack stack, int axis, float s, float c) {
        float[] m = stack.data;
        int o = stack.offset;
        // columns a and b of the matrix mix: a' = a c + b s, b' = b c - a s (y turns the other way round)
        int a = o + (axis == 0 ? 4 : 0);
        int b = o + (axis == 2 ? 4 : 8);
        float sign = axis == 1 ? -s : s;
        for (int row = 0; row < 4; row++) {
            float ma = m[a + row];
            float mb = m[b + row];
            m[a + row] = ma * c + mb * sign;
            m[b + row] = mb * c - ma * sign;
        }
    }

    private static Stack current() {
        switch (mode) {
            case MODELVIEW:
                return modelView;
            case PROJECTION:
                return projection;
            default:
                return textures[unit];
        }
    }

    private static void multiply(Stack stack, float[] r) {
        float[] m = stack.data;
        int o = stack.offset;
        for (int row = 0; row < 4; row++) {
            float m0 = m[o + row];
            float m1 = m[o + 4 + row];
            float m2 = m[o + 8 + row];
            float m3 = m[o + 12 + row];
            for (int column = 0; column < 4; column++) {
                int c = column * 4;
                result[c + row] = m0 * r[c] + m1 * r[c + 1] + m2 * r[c + 2] + m3 * r[c + 3];
            }
        }
        System.arraycopy(result, 0, m, o, 16);
    }

    public static void matrixMode(int value) {
        mode = value;
    }

    public static void activeTexture(int value) {
        unit = value & (UNITS - 1);
    }

    public static void loadIdentity() {
        current().identity();
    }

    public static void pushMatrix() {
        current().push();
    }

    public static void popMatrix() {
        current().pop();
    }

    public static void translate(float x, float y, float z) {
        Stack stack = current();
        float[] m = stack.data;
        int o = stack.offset;
        for (int row = 0; row < 4; row++) m[o + 12 + row] += m[o + row] * x + m[o + 4 + row] * y + m[o + 8 + row] * z;
    }

    public static void scale(float x, float y, float z) {
        Stack stack = current();
        float[] m = stack.data;
        int o = stack.offset;
        for (int row = 0; row < 4; row++) {
            m[o + row] *= x;
            m[o + 4 + row] *= y;
            m[o + 8 + row] *= z;
        }
    }

    public static void rotate(float angle, float x, float y, float z) {
        if (angle == 0f) return;
        // turns about one axis (nearly all of them): two columns, no 4x4 product
        if (y == 0f && z == 0f && x != 0f) {
            trig(angle, true);
            rotateAxis(current(), 0, x > 0f ? lastSin : -lastSin, lastCos);
            return;
        }
        if (x == 0f && z == 0f && y != 0f) {
            trig(angle, true);
            rotateAxis(current(), 1, y > 0f ? lastSin : -lastSin, lastCos);
            return;
        }
        if (x == 0f && y == 0f && z != 0f) {
            trig(angle, true);
            rotateAxis(current(), 2, z > 0f ? lastSin : -lastSin, lastCos);
            return;
        }
        float length = (float) Math.sqrt(x * x + y * y + z * z);
        if (length == 0f) return;
        float nx = x / length;
        float ny = y / length;
        float nz = z / length;
        double radians = angle * (Math.PI / 180.0);
        float c = (float) Math.cos(radians);
        float s = (float) Math.sin(radians);
        float k = 1f - c;
        float[] r = operand;
        Arrays.fill(r, 0f);
        r[0] = nx * nx * k + c;
        r[1] = ny * nx * k + nz * s;
        r[2] = nx * nz * k - ny * s;
        r[4] = nx * ny * k - nz * s;
        r[5] = ny * ny * k + c;
        r[6] = ny * nz * k + nx * s;
        r[8] = nx * nz * k + ny * s;
        r[9] = ny * nz * k - nx * s;
        r[10] = nz * nz * k + c;
        r[15] = 1f;
        multiply(current(), r);
    }

    /** luka: translate, then rotate Z, Y, X, as one step. A model part does this every frame and three separate rotations cost three matrix multiplications. */
    public static void partTransform(float x, float y, float z, float rotationZ, float rotationY, float rotationX) {
        Stack stack = modelView;
        float[] m = stack.data;
        int o = stack.offset;
        if (x != 0f || y != 0f || z != 0f) for (int row = 0; row < 4; row++) m[o + 12 + row] += m[o + row] * x + m[o + 4 + row] * y + m[o + 8 + row] * z;
        int turns = (rotationZ != 0f ? 1 : 0) + (rotationY != 0f ? 1 : 0) + (rotationX != 0f ? 1 : 0);
        if (turns == 0) return;
        if (turns == 1) {
            // one turn (most parts): as GL would do it, rotate(angle, axis)
            if (rotationZ != 0f) {
                trig(rotationZ, false);
                rotateAxis(stack, 2, lastSin, lastCos);
            } else if (rotationY != 0f) {
                trig(rotationY, false);
                rotateAxis(stack, 1, lastSin, lastCos);
            } else {
                trig(rotationX, false);
                rotateAxis(stack, 0, lastSin, lastCos);
            }
            return;
        }
        trig(rotationZ, false);
        float sa = lastSin;
        float ca = lastCos;
        trig(rotationY, false);
        float sb = lastSin;
        float cb = lastCos;
        trig(rotationX, false);
        float sc = lastSin;
        float cc = lastCos;
        float r00 = ca * cb;
        float r10 = sa * cb;
        float r20 = -sb;
        float r01 = ca * sb * sc - sa * cc;
        float r11 = sa * sb * sc + ca * cc;
        float r21 = cb * sc;
        float r02 = ca * sb * cc + sa * sc;
        float r12 = sa * sb * cc - ca * sc;
        float r22 = cb * cc;
        for (int row = 0; row < 4; row++) {
            float a = m[o + row];
            float b = m[o + 4 + row];
            float c = m[o + 8 + row];
            m[o + row] = a * r00 + b * r10 + c * r20;
            m[o + 4 + row] = a * r01 + b * r11 + c * r21;
            m[o + 8 + row] = a * r02 + b * r12 + c * r22;
        }
    }

    public static void ortho(float left, float right, float bottom, float top, float near, float far) {
        if (left == right || bottom == top || near == far) return;
        float[] r = operand;
        Arrays.fill(r, 0f);
        r[0] = 2f / (right - left);
        r[5] = 2f / (top - bottom);
        r[10] = -2f / (far - near);
        r[12] = -(right + left) / (right - left);
        r[13] = -(top + bottom) / (top - bottom);
        r[14] = -(far + near) / (far - near);
        r[15] = 1f;
        multiply(current(), r);
    }

    public static void perspective(float fovy, float aspect, float near, float far) {
        float radians = fovy / 2 * (float) Math.PI / 180;
        float deltaZ = far - near;
        float sine = (float) Math.sin((double) radians);
        if (deltaZ == 0f || sine == 0f || aspect == 0f) return;
        float cotangent = (float) Math.cos((double) radians) / sine;
        float[] r = operand;
        Arrays.fill(r, 0f);
        r[0] = cotangent / aspect;
        r[5] = cotangent;
        r[10] = -(far + near) / deltaZ;
        r[11] = -1f;
        r[14] = -2 * near * far / deltaZ;
        multiply(current(), r);
    }

    public static void multMatrix(long address) {
        for (int i = 0; i < 16; i++) operand[i] = Memory.getFloat(address + i * 4L);
        multiply(current(), operand);
    }

    public static void viewport(int x, int y, int width, int height) {
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
    }

    public static void readMatrix(int name, long destination) {
        Stack stack;
        switch (name) {
            case MODELVIEW_MATRIX:
                stack = modelView;
                break;
            case PROJECTION_MATRIX:
                stack = projection;
                break;
            case TEXTURE_MATRIX:
                stack = textures[unit];
                break;
            default:
                return;
        }
        for (int i = 0; i < 16; i++) Memory.putFloat(destination + i * 4L, stack.data[stack.offset + i]);
    }

    public static void copyMatrix(int name, float[] destination) {
        Stack stack;
        switch (name) {
            case MODELVIEW_MATRIX:
                stack = modelView;
                break;
            case PROJECTION_MATRIX:
                stack = projection;
                break;
            case TEXTURE_MATRIX:
                stack = textures[unit];
                break;
            default:
                return;
        }
        System.arraycopy(stack.data, stack.offset, destination, 0, 16);
    }

    public static void readViewport(long destination) {
        for (int i = 0; i < 4; i++) Memory.putInt(destination + i * 4L, viewport[i]);
    }
}

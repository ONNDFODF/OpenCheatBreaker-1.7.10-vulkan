package yt.ren.astatine.compat;

import yt.ren.astatine.render.GL;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * {@code org.lwjgl.util.glu.GLU} / {@code org.lwjgl.util.glu.Project} 的替代实现。
 *
 * <p>为什么必须自己写：这两个类在 {@code lwjgl_util.jar} 里，内部直接调 {@code org.lwjgl.opengl.GL11}。
 * 本项目把游戏源码里的 GL 调用改写成 {@link GLCompat} 了，但 jar 里的字节码改不到，
 * 那些真 GL 调用在没有 GL 上下文时会直接崩。所以把矩阵数学搬到这里，最后一步只调 {@link GLCompat}。
 *
 * <p>矩阵一律按 OpenGL 的列主序（{@code m[col * 4 + row]}），与 {@code glMultMatrixf} 一致。
 */
public final class GluCompat {
	private static final int DIRECT_MATRIX_BYTES = 16 * 4;

	/**
	 * 转成 direct FloatBuffer。
	 *
	 * <p>关键：GLCompat.glMultMatrixf 会把 buffer 的 native 地址交给 GLState 去读矩阵，
	 * 而 {@code FloatBuffer.wrap(float[])} 是堆上的 buffer，没有 native 地址（Memory.address 得到 0），
	 * 结果就是 GLState 从地址 0 读 float → EXCEPTION_ACCESS_VIOLATION
	 * （实测：只有进世界后 EntityRenderer 调 gluPerspective 时才崩）。
	 */
	private static FloatBuffer direct(float[] values) {
		ByteBuffer bytes = ByteBuffer.allocateDirect(DIRECT_MATRIX_BYTES).order(ByteOrder.nativeOrder());
		FloatBuffer buffer = bytes.asFloatBuffer();
		buffer.put(values).flip();
		return buffer;
	}
	private static final int GL_NO_ERROR = 0;
	private static final int GL_INVALID_ENUM = 1280;
	private static final int GL_INVALID_VALUE = 1281;
	private static final int GL_INVALID_OPERATION = 1282;
	private static final int GL_STACK_OVERFLOW = 1283;
	private static final int GL_STACK_UNDERFLOW = 1284;
	private static final int GL_OUT_OF_MEMORY = 1285;

	private GluCompat() {
	}

	public static String gluErrorString(int error) {
		switch (error) {
			case GL_NO_ERROR:
				return "no error";
			case GL_INVALID_ENUM:
				return "invalid enumerant";
			case GL_INVALID_VALUE:
				return "invalid value";
			case GL_INVALID_OPERATION:
				return "invalid operation";
			case GL_STACK_OVERFLOW:
				return "stack overflow";
			case GL_STACK_UNDERFLOW:
				return "stack underflow";
			case GL_OUT_OF_MEMORY:
				return "out of memory";
			default:
				return "unknown error (" + error + ")";
		}
	}

	/** {@code gluPerspective}：构造投影矩阵并乘进当前矩阵。 */
	public static void gluPerspective(float fovy, float aspect, float zNear, float zFar) {
		// 直接交给渲染器的原生透视路径（GLState.perspective + op::PERSPECTIVE → native 的 mat4::perspective）。
		// 早先这里是自己算一个 16 float 再 glMultMatrixf，矩阵数值虽然一样，但 native 的视锥是用
		// state.projection 算的，两套路径一旦不一致就会把几乎所有区块判为"不可见"
		// （实测症状：terrain debug 里 visible=1，队列里 10000 个区块一个都不派发）。
		GL.perspective(fovy, aspect, zNear, zFar);
		if (true) {
			return;
		}
		// 与 LWJGL2 的 GLU 一致：不做参数校验。调用方（EntityRenderer）在某些状态下会传 0 视场角，
		// 原版照样算出一个退化矩阵继续画，这里也照样算 —— 抛异常会让整个渲染循环挂掉（实测崩在 EntityRenderer.render）。
		float radians = (float) (fovy * Math.PI / 180.0);
		float sine = (float) Math.sin(radians);
		float cotangent = sine == 0.0f ? 0.0f : (float) (Math.cos(radians) / sine);
		float depth = zFar - zNear;

		float[] m = new float[16];
		m[0] = aspect == 0.0f ? 0.0f : cotangent / aspect;
		m[5] = cotangent;
		m[10] = depth == 0.0f ? 0.0f : -(zFar + zNear) / depth;
		m[11] = -1.0f;
		m[14] = depth == 0.0f ? 0.0f : -2.0f * zFar * zNear / depth;
		GLCompat.glMultMatrixf(direct(m));
	}

	/** {@code gluLookAt}：构造视图矩阵并乘进当前矩阵。 */
	public static void gluLookAt(float eyeX, float eyeY, float eyeZ,
	                             float centerX, float centerY, float centerZ,
	                             float upX, float upY, float upZ) {
		float[] forward = normalize(new float[]{centerX - eyeX, centerY - eyeY, centerZ - eyeZ});
		float[] up = normalize(new float[]{upX, upY, upZ});
		float[] side = normalize(cross(forward, up));
		up = cross(side, forward);

		float[] m = new float[16];
		m[0] = side[0];
		m[4] = side[1];
		m[8] = side[2];
		m[1] = up[0];
		m[5] = up[1];
		m[9] = up[2];
		m[2] = -forward[0];
		m[6] = -forward[1];
		m[10] = -forward[2];
		m[12] = -(side[0] * eyeX + side[1] * eyeY + side[2] * eyeZ);
		m[13] = -(up[0] * eyeX + up[1] * eyeY + up[2] * eyeZ);
		m[14] = forward[0] * eyeX + forward[1] * eyeY + forward[2] * eyeZ;
		m[15] = 1.0f;
		GLCompat.glMultMatrixf(direct(m));
	}

	/** {@code gluProject}：物体坐标 → 窗口坐标。返回 false 表示点在视锥外侧（与 GLU 一致）。 */
	public static boolean gluProject(float objX, float objY, float objZ,
	                                 FloatBuffer modelMatrix, FloatBuffer projectionMatrix,
	                                 IntBuffer viewport, FloatBuffer windowCoords) {
		float[] model = readMatrix(modelMatrix);
		float[] projection = readMatrix(projectionMatrix);
		float[] combined = multiply(projection, model);

		float[] position = new float[4];
		position[0] = combined[0] * objX + combined[4] * objY + combined[8] * objZ + combined[12];
		position[1] = combined[1] * objX + combined[5] * objY + combined[9] * objZ + combined[13];
		position[2] = combined[2] * objX + combined[6] * objY + combined[10] * objZ + combined[14];
		position[3] = combined[3] * objX + combined[7] * objY + combined[11] * objZ + combined[15];

		if (position[3] == 0.0f) {
			return false;
		}

		float invW = 1.0f / position[3];
		position[0] *= invW;
		position[1] *= invW;
		position[2] *= invW;

		int viewportX = viewport.get(viewport.position());
		int viewportY = viewport.get(viewport.position() + 1);
		int viewportWidth = viewport.get(viewport.position() + 2);
		int viewportHeight = viewport.get(viewport.position() + 3);

		float winX = viewportX + (1.0f + position[0]) * viewportWidth * 0.5f;
		float winY = viewportY + (1.0f + position[1]) * viewportHeight * 0.5f;
		float winZ = (1.0f + position[2]) * 0.5f;

		int at = windowCoords.position();
		windowCoords.put(at, winX);
		windowCoords.put(at + 1, winY);
		windowCoords.put(at + 2, winZ);
		return true;
	}

	/** {@code gluUnProject}：窗口坐标 → 物体坐标。返回 false 表示矩阵不可逆（与 GLU 一致）。 */
	public static boolean gluUnProject(float winX, float winY, float winZ,
	                                   FloatBuffer modelMatrix, FloatBuffer projectionMatrix,
	                                   IntBuffer viewport, FloatBuffer objectCoords) {
		float[] model = readMatrix(modelMatrix);
		float[] projection = readMatrix(projectionMatrix);
		float[] combined = multiply(projection, model);
		float[] inverse = invert(combined);
		if (inverse == null) {
			return false;
		}

		int viewportX = viewport.get(viewport.position());
		int viewportY = viewport.get(viewport.position() + 1);
		int viewportWidth = viewport.get(viewport.position() + 2);
		int viewportHeight = viewport.get(viewport.position() + 3);
		if (viewportWidth == 0 || viewportHeight == 0) {
			return false;
		}

		float[] position = new float[4];
		position[0] = 2.0f * (winX - viewportX) / viewportWidth - 1.0f;
		position[1] = 2.0f * (winY - viewportY) / viewportHeight - 1.0f;
		position[2] = 2.0f * winZ - 1.0f;
		position[3] = 1.0f;

		float[] result = new float[4];
		for (int row = 0; row < 4; row++) {
			result[row] = inverse[row] * position[0] + inverse[4 + row] * position[1]
				+ inverse[8 + row] * position[2] + inverse[12 + row] * position[3];
		}
		if (result[3] == 0.0f) {
			return false;
		}

		float invW = 1.0f / result[3];
		int at = objectCoords.position();
		objectCoords.put(at, result[0] * invW);
		objectCoords.put(at + 1, result[1] * invW);
		objectCoords.put(at + 2, result[2] * invW);
		return true;
	}

	private static float[] readMatrix(FloatBuffer source) {
		int at = source.position();
		float[] m = new float[16];
		for (int i = 0; i < 16; i++) {
			m[i] = source.get(at + i);
		}
		return m;
	}

	/** 列主序矩阵乘法：{@code result = a * b}。 */
	private static float[] multiply(float[] a, float[] b) {
		float[] out = new float[16];
		for (int col = 0; col < 4; col++) {
			for (int row = 0; row < 4; row++) {
				float sum = 0.0f;
				for (int k = 0; k < 4; k++) {
					sum += a[k * 4 + row] * b[col * 4 + k];
				}
				out[col * 4 + row] = sum;
			}
		}
		return out;
	}

	/** 4x4 求逆（高斯-约当），不可逆返回 null。 */
	private static float[] invert(float[] m) {
		float[] a = m.clone();
		float[] inv = new float[16];
		for (int i = 0; i < 4; i++) {
			inv[i * 4 + i] = 1.0f;
		}

		for (int col = 0; col < 4; col++) {
			int pivot = col;
			for (int row = col + 1; row < 4; row++) {
				if (Math.abs(a[col * 4 + row]) > Math.abs(a[col * 4 + pivot])) {
					pivot = row;
				}
			}
			if (Math.abs(a[col * 4 + pivot]) < 1.0e-12f) {
				return null;
			}
			if (pivot != col) {
				for (int k = 0; k < 4; k++) {
					float tmp = a[k * 4 + col];
					a[k * 4 + col] = a[k * 4 + pivot];
					a[k * 4 + pivot] = tmp;
					tmp = inv[k * 4 + col];
					inv[k * 4 + col] = inv[k * 4 + pivot];
					inv[k * 4 + pivot] = tmp;
				}
			}

			float scale = 1.0f / a[col * 4 + col];
			for (int k = 0; k < 4; k++) {
				a[k * 4 + col] *= scale;
				inv[k * 4 + col] *= scale;
			}

			for (int row = 0; row < 4; row++) {
				if (row == col) {
					continue;
				}
				float factor = a[col * 4 + row];
				if (factor == 0.0f) {
					continue;
				}
				for (int k = 0; k < 4; k++) {
					a[k * 4 + row] -= factor * a[k * 4 + col];
					inv[k * 4 + row] -= factor * inv[k * 4 + col];
				}
			}
		}
		return inv;
	}

	private static float[] normalize(float[] v) {
		float length = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
		if (length == 0.0f) {
			return new float[]{0.0f, 0.0f, 0.0f};
		}
		return new float[]{v[0] / length, v[1] / length, v[2] / length};
	}

	private static float[] cross(float[] a, float[] b) {
		return new float[]{
			a[1] * b[2] - a[2] * b[1],
			a[2] * b[0] - a[0] * b[2],
			a[0] * b[1] - a[1] * b[0],
		};
	}
}

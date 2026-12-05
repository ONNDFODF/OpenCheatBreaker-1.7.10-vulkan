package yt.ren.astatine.shaderpack;

/**
 * OpenCheatBreaker 移植版的 shader pack 占位。
 *
 * <p>上游 Astatine 在这里挂 Iris 的 shader pack 管线。1.7.10 的 OpenCheatBreaker 用的是 shadersmod，
 * 与 Iris 的 GLSL 语义不兼容，所以这一层先不接入：{@link #isInitialized()} 恒为 false，
 * {@link #isWorldActive()} 恒为 false，世界绘制全部走 {@code Native} 的普通路径。
 *
 * <p>以后要接 shader pack，只需要把这两个方法改成读真实状态——GLCompat 的调用点不用动。
 */
public final class Shaderpacks {
	private Shaderpacks() {
	}

	public static boolean isInitialized() {
		return false;
	}

	public static boolean isWorldActive() {
		return false;
	}

	public static void fogMode(int mode) {
	}

	public static void fogDensity(float density) {
	}
}

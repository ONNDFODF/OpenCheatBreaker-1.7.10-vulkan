package yt.ren.astatine.shaderpack;

import yt.ren.astatine.Native;

/**
 * shader pack 的 world pass 占位。{@link Shaderpacks#isWorldActive()} 恒为 false，
 * 所以这些方法在 OpenCheatBreaker 里不会被走到；保留它们只是为了让 GLCompat 的调用点不改。
 * 万一被调用，退回 {@link Native} 的普通绘制，画面正确、只是没有 pack 效果。
 */
public final class WorldDraws {
	private WorldDraws() {
	}

	public static void draw(int layout, int mode, long source, int count, boolean vertexColour) {
		Native.draw(layout, mode, source, count, vertexColour);
	}

	public static void drawMesh(long mesh, int mode, boolean vertexColour) {
		Native.drawMesh(mesh, mode, vertexColour);
	}
}

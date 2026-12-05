package net.irisshaders.iris.uniforms;

/**
 * Iris 渲染状态的占位实现。GLCompat 只在 shader pack 初始化后才会写这里的 fog 值，
 * 而 OpenCheatBreaker 移植版没有接 shader pack（见 {@code Shaderpacks.isInitialized()} 恒 false），
 * 所以这些字段永远保持默认值。真正接 shader pack 时替换成 Iris 的实现即可。
 */
public final class CapturedRenderingState {
	public static final CapturedRenderingState INSTANCE = new CapturedRenderingState();

	private float fogStart = 0.0f;
	private float fogEnd = 1.0f;

	private CapturedRenderingState() {
	}

	public void setFogStart(float value) {
		this.fogStart = value;
	}

	public void setFogEnd(float value) {
		this.fogEnd = value;
	}

	public float getFogStart() {
		return fogStart;
	}

	public float getFogEnd() {
		return fogEnd;
	}
}

package yt.ren.astatine.compat;

/**
 * mod 自带 GLSL program 的占位实现。
 *
 * <p>上游 Astatine 用 LWJGL3 + Iris 的 glsl-transformer 把 mod 的 GLSL 翻译成 Vulkan GLSL，
 * 再交给 native 的 glslang 编成 SPIR-V（{@code Native.programCreate}）。本分支两者都没有：
 * shader pack 编译已关闭（见 src/shaderpack/compiler_stub.cpp），GLSL 翻译层也没接进来。
 *
 * <p>所以 {@link #link} 恒抛 {@link LinkException}：GLCompat 的 {@code glLinkProgram} 会把它
 * 当成"链接失败"（{@code GL_COMPILE_STATUS = false}），调用方走自己的降级分支，
 * 和真实 GL 驱动上编不过着色器时的行为一致，不会崩。
 */
public final class CustomProgram {
	/** native 侧的程序 id；占位实现永远不会拿到，保留字段是因为 GLCompat 会读。 */
	public final int id;

	/** 该程序的 uniform 数据字（GLCompat 的 glUniform* 写进来，glProgramData 再整体下发）；占位实现恒为空。 */
	public final int[] words = new int[0];

	private CustomProgram(int id) {
		this.id = id;
	}

	public static CustomProgram link(java.util.List<String> vertex, java.util.List<String> fragment) throws LinkException {
		throw new LinkException("GLSL program translation is disabled in the OpenCheatBreaker build");
	}

	/** uniform 名 → 槽位；占位实现没有槽位，一律 -1。 */
	public int location(String name) {
		return -1;
	}

	public void setFloats(int location, int components, float... values) {
	}

	public void setFloats(int location, int components, float[] values, int offset, int count) {
	}

	public void setInts(int location, int components, int[] values, int offset, int count) {
	}

	public void setMatrices(int location, int size, boolean transpose, float[] values, int offset) {
	}

	/** 日志里打印的 uniform 列表。 */
	public String uniformNames() {
		return "none";
	}

	/** 与上游同名：GLCompat 在 glLinkProgram 里 catch 它。 */
	public static final class LinkException extends Exception {
		private static final long serialVersionUID = 1L;

		public LinkException(String message) {
			super(message);
		}
	}
}

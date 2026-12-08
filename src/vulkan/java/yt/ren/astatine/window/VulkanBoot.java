package yt.ren.astatine.window;

import java.nio.file.Paths;

import yt.ren.astatine.Native;
import yt.ren.astatine.NativeLoader;
import yt.ren.astatine.render.GL;

/**
 * Vulkan 渲染器的启动与呈现入口。
 *
 * <p>生命周期跟着 LWJGL2 的 {@code Display} 走：
 * <pre>
 *   Display.create(...)   →  {@link #initialize()}   拉起 Vulkan 设备 + swapchain，接管 GL 命令流
 *   每帧                 →  {@link #present()}       把这一帧交给窗口
 *   Display.destroy()     →  {@link #shutdown()}
 * </pre>
 *
 * <p>{@code Native.initialize} 的 9 个参数里，只有窗口句柄和缓存路径是这里给的：
 * <ul>
 *   <li>{@code window} / {@code nativeWindow} 都传 HWND —— 前者给 {@code windowSize} 查尺寸用，
 *       后者给 native 自建 {@code VK_KHR_win32_surface} 用；</li>
 *   <li>{@code getInstanceExtensions} / {@code createSurface} / {@code destroySurface} /
 *       {@code getInstanceProcAddr} 传 0：native 检测到 {@code createSurface == 0} 且有 HWND 时，
 *       自己 {@code LoadLibrary} 拿 Vulkan 并建 surface；</li>
 *   <li>{@code windowSize} 传 0：native 用 {@code GetClientRect} 的默认实现。</li>
 * </ul>
 */
public final class VulkanBoot {
	private static volatile boolean initialized;
	private static volatile long window;

	private VulkanBoot() {
	}

	/** 在 GL 上下文建好、窗口可见之后调用一次。 */
	public static void initialize() {
		if (initialized) {
			return;
		}
		NativeLoader.load();
		long handle = DisplayBridge.handle();
		if (handle == 0L) {
			throw new IllegalStateException(
				"Astatine: 读不到 LWJGL2 窗口句柄（DisplayBridge），Vulkan 后端无法建 surface。"
					+ " 可以用 -Dastatine.native=<dll 路径> 指定 native，但仍需要窗口句柄。");
		}
		String cache = Paths.get(System.getProperty("astatine.pipelines", "astatine/pipelines.bin"))
			.toAbsolutePath().toString();
		// 关键一步：这个窗口的归属权必须从 WGL 手里拿回来。
		// 只调 releaseContext()（wglMakeCurrent(0,0)）是不够的 —— GL 上下文还活着，
		// DWM 合成时仍用 GL 的 front buffer（我们没画，全黑），GDI/Vulkan 画进窗口的内容会被它盖住
		// （实测：StretchDIBits 返回 720、GetPixel 能读到 0x5342da，但屏幕上仍是黑的）。
		// 所以这里把 WGL 上下文整个销毁掉，窗口从此归 GDI 所有。
		// 注意 DrawableGL / ContextGL 都是 LWJGL2 的包私有类，只能用反射碰。
		try {
			Object drawable = org.lwjgl.opengl.Display.getDrawable();
			if (drawable != null) {
				java.lang.reflect.Method getContext = drawable.getClass().getDeclaredMethod("getContext");
				getContext.setAccessible(true);
				Object context = getContext.invoke(drawable);
				if (context != null) {
					java.lang.reflect.Method forceDestroy = context.getClass().getDeclaredMethod("forceDestroy");
					forceDestroy.setAccessible(true);
					forceDestroy.invoke(context);
					System.out.println(
						"[astatine] destroyed the WGL context: the window now belongs to the Vulkan/GDI path");
				}
			}
		} catch (Throwable error) {
			System.err.println("[astatine] could not destroy the WGL context: " + error);
		}
		Native.initialize(handle, 0L, 0L, 0L, 0L, 0L, handle,
			Boolean.getBoolean("astatine.validation"), cache);
		GL.attach();
		window = handle;
		initialized = true;
	}

	/** 每帧末尾调用：把命令流刷给 GPU 并呈现到窗口。 */
	public static void present() {
		if (initialized) {
			Native.present();
		}
	}

	/**
	 * 替代 {@code Display.update()}：只处理窗口消息（含 WM_SIZE 造成的 wasResized 标志），
	 * 不做 SwapBuffers —— GL 上下文在 {@link #initialize()} 里已经释放，swap 会抛
	 * {@code IllegalStateException: No context is current}，而且画面本来就该由 Vulkan 呈现。
	 */
	public static void pumpMessages() {
		if (org.lwjgl.opengl.Display.isCreated()) {
			org.lwjgl.opengl.Display.processMessages();
		}
	}

	public static void shutdown() {
		if (!initialized) {
			return;
		}
		initialized = false;
		Native.shutdown();
	}

	/**
	 * 替代 {@code Display.setVSyncEnabled}。LWJGL2 的那个版本内部走 WGL 的 setSwapInterval，
	 * 需要 GL 上下文（我们已经释放了），所以垂直同步改由 Vulkan 的 present mode 决定。
	 */
	public static void setVSync(boolean enabled) {
		// pylon 接管窗口之后 VulkanBoot.initialize() 就没有调用点了（全项目 grep 为零），initialized 恒为 false，
		// 所以原来这条 if (initialized) Native.setVsync(...) 是死线：游戏里那个垂直同步开关点了没有任何效果，
		// native 的 SurfaceTarget::vsync 一直停在构造时的默认值上。
		// 现在转发给 pylon 的 Display：Display.setVSyncEnabled -> GpuSurface.setVSyncEnabled
		// -> VulkanSurface.setVSyncEnabled -> Native.setVsync -> SurfaceTarget::setVsync
		// -> presenter 以新的 present mode 重建 swapchain（日志里会重新打一行 [swapchain] present mode）。
		if (initialized) {
			Native.setVsync(enabled);
			return;
		}
		try {
			org.lwjgl.opengl.Display.setVSyncEnabled(enabled);
		} catch (Throwable ignored) {
			// 窗口还没建好（或者 pylon 没有接这条路）：保持现状，下一次设置变化会再试一次
		}
	}

	public static boolean isInitialized() {
		return initialized;
	}

	public static long windowHandle() {
		return window;
	}
}

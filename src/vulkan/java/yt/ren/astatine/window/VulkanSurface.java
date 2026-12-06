package yt.ren.astatine.window;

import java.nio.file.Paths;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;

import pl.tomgirl.pylon.window.GpuSurface;
import pl.tomgirl.pylon.window.MainThread;
import yt.ren.astatine.Native;
import yt.ren.astatine.NativeLoader;
import yt.ren.astatine.render.GL;

/**
 * pylon(SDL3) + Vulkan 的窗口/呈现层 —— 照 luka-vulkan 的 {@code VulkanSurface.kt} 移植成 Java。
 *
 * <p>工作方式：pylon 的 {@code DisplaySdl} 接管 LWJGL2 的 {@code Display}，它建窗口时回调这里的
 * {@link #createWindow}。窗口用 SDL3 创建（{@code SDL_PROP_WINDOW_CREATE_VULKAN_BOOLEAN}），
 * 因此**这个窗口从来没有 {@code SetPixelFormat} 过**，Vulkan 可以直接在它上面建 swapchain ——
 * 这正是 LWJGL2 原窗口做不到的那一步（见 README-luka-vulkan-1.7.10.md §6.8）。
 *
 * <p>surface 由 native 自建：把 SDL 窗口的 Win32 HWND 传进去，native 用
 * {@code vkCreateWin32SurfaceKHR} 建 surface（native/src/render/renderer.cpp 的 selfSurface 分支）。
 * 这样不用把 SDL 的 {@code SDL_Vulkan_*} 函数地址传过 JNI。
 */
public final class VulkanSurface implements GpuSurface {
	private long window;
	private boolean ready;

	@Override
	public long createWindow(String title, int width, int height, boolean resizable) {
		if (window != 0L) {
			throw new IllegalStateException("the SDL window has already been created");
		}
		NativeLoader.load();

		long[] handle = new long[1];
		MainThread.run(() -> handle[0] = createSdlWindow(title, width, height, resizable));
		window = handle[0];

		long hwnd = SDLProperties.SDL_GetPointerProperty(SDLVideo.SDL_GetWindowProperties(window),
			SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);		String cache = Paths.get(System.getProperty("astatine.pipelines", "astatine/pipelines.bin"))
			.toAbsolutePath().toString();
		// createSurface / getInstanceProcAddr 传 0：native 检测到 createSurface==0 且有 HWND 时自己加载
		// vulkan-1.dll 并建 VK_KHR_win32_surface；windowSize 传 0 时 native 用 GetClientRect。
		// 第一个参数（WindowSystem.window）也必须是 HWND 而不是 SDL 的 SDL_Window* —— 它只被
		// windowSize（GetClientRect）使用，传 SDL 指针会让宽高查成 0，SurfaceTarget 就不再 recreate。
		Native.initialize(hwnd, 0L, 0L, 0L, 0L, 0L, hwnd, Boolean.getBoolean("astatine.validation"), cache);
		GL.attach();
		ready = true;
		System.out.println("[astatine] Vulkan surface attached to the SDL window (hwnd=0x" + Long.toHexString(hwnd) + ")");
		return window;
	}

	@Override
	public void makeCurrent() {
		// 没有 GL 上下文：所有 GL 调用都走 GLCompat
	}

	@Override
	public void releaseCurrent() {
	}

	private int presented;

	@Override
	public void swapBuffers() {
		if (ready) {
			Native.present();
			if (presented++ % 120 == 0) {
				System.out.println("[astatine] present #" + presented);
			}
		}
	}

	@Override
	public void setVSyncEnabled(boolean enabled) {
		if (ready) {
			Native.setVsync(enabled);
		}
	}

	@Override
	public void destroy() {
		if (ready) {
			ready = false;
			Native.shutdown();
		}
		if (window != 0L) {
			long handle = window;
			window = 0L;
			MainThread.run(() -> SDLVideo.SDL_DestroyWindow(handle));
		}
	}

	private static long createSdlWindow(String title, int width, int height, boolean resizable) {
		int properties = SDLProperties.SDL_CreateProperties();
		try {
			SDLProperties.SDL_SetNumberProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_X_NUMBER,
				(long) SDLVideo.SDL_WINDOWPOS_CENTERED);
			SDLProperties.SDL_SetNumberProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_Y_NUMBER,
				(long) SDLVideo.SDL_WINDOWPOS_CENTERED);
			SDLProperties.SDL_SetNumberProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_WIDTH_NUMBER, (long) width);
			SDLProperties.SDL_SetNumberProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_HEIGHT_NUMBER, (long) height);
			SDLProperties.SDL_SetStringProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_TITLE_STRING, title);
			// 关键：让 SDL 建一个 Vulkan 能用的窗口（不带 GDI/pixel format 的历史包袱）
			SDLProperties.SDL_SetBooleanProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_VULKAN_BOOLEAN, true);
			SDLProperties.SDL_SetBooleanProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_HIDDEN_BOOLEAN, true);
			SDLProperties.SDL_SetBooleanProperty(properties, SDLVideo.SDL_PROP_WINDOW_CREATE_RESIZABLE_BOOLEAN, resizable);
			long handle = SDLVideo.SDL_CreateWindowWithProperties(properties);
			if (handle == 0L) {
				throw new IllegalStateException("SDL_CreateWindowWithProperties failed: " + SDLError.SDL_GetError());
			}
			return handle;
		} finally {
			SDLProperties.SDL_DestroyProperties(properties);
		}
	}
}

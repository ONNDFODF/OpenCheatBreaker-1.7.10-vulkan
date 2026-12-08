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
		// 让 SDL 自己建 surface（和 luka 的做法一致），而不是把 HWND 丢给 native 手搓
		// vkCreateWin32SurfaceKHR：
		//   1) 实例扩展列表由 SDL 给，不用自己拼；
		//   2) surface 由 SDL 创建/销毁，销毁回调天然存在（native 那边就不用自己 vkDestroySurfaceKHR）；
		//   3) 窗口尺寸走 SDL_GetWindowSizeInPixels（物理像素），避免 GetClientRect 的逻辑像素在
		//      125%/150% 缩放下与 swapchain extent 不一致；
		//   4) 不再需要改窗口类的 CS_OWNDC（那是手搓 surface 的副作用）。
		// 任何一个 SDL 入口缺失就退回旧的手搓路径（createSurface=0 + HWND），保证老环境仍能起。
		org.lwjgl.system.SharedLibrary sdl = org.lwjgl.sdl.SDL.getLibrary();
		long getInstanceExtensions = sdl.getFunctionAddress("SDL_Vulkan_GetInstanceExtensions");
		long createSurface = sdl.getFunctionAddress("SDL_Vulkan_CreateSurface");
		long destroySurface = sdl.getFunctionAddress("SDL_Vulkan_DestroySurface");
		long getInstanceProcAddr = sdl.getFunctionAddress("SDL_Vulkan_GetVkGetInstanceProcAddr");
		long windowSize = sdl.getFunctionAddress("SDL_GetWindowSizeInPixels");
		boolean sdlSurface = window != 0L && getInstanceExtensions != 0L && createSurface != 0L
			&& destroySurface != 0L && getInstanceProcAddr != 0L;
		// native 的 Renderer::initialize 第二次被调用时（OptiFine 的抗锯齿会 Display.destroy()+create()）会先把
		// 上一个渲染器 shutdown 掉，它手里的 Texture / GpuImage 全部析构。GLCompat 的 name → Texture* 映射还是
		// 旧句柄，下一次 textureAllocate 就是 reinterpret_cast 一个悬垂指针 —— 上传落进已释放的内存，表现是
		// 某几张贴图采样到垃圾（草方块最容易看出来），且结果取决于堆复用顺序。所以重建之前先把表清空。
		yt.ren.astatine.compat.GLCompat.resetRendererHandles();
		Native.initialize(sdlSurface ? window : hwnd, getInstanceExtensions, createSurface, destroySurface,
			getInstanceProcAddr, windowSize, hwnd, Boolean.getBoolean("astatine.validation"), cache);
		GL.attach();
		ready = true;
		System.out.println("[astatine] Vulkan surface attached via " + (sdlSurface ? "SDL" : "our own vkCreateWin32SurfaceKHR") + " (hwnd=0x" + Long.toHexString(hwnd) + ")");
		yt.ren.astatine.input.WindowFocus.attach(window);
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
			if (presented == 0) {
				System.out.println("[boot] first swapBuffers, asking native to present");
			}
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
			// 先断开 WindowFocus：SDL_DestroyWindow 之后那个 SDL_Window* 就是野指针了，而 isActive() 每帧都被问。
			yt.ren.astatine.input.WindowFocus.attach(0L);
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

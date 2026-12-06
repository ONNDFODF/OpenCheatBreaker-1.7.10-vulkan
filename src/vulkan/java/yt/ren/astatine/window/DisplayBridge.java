package yt.ren.astatine.window;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 从 LWJGL2 的 {@code Display} 里取出窗口的 Win32 句柄（HWND）。
 *
 * <p>为什么不用 SDL：上游 Astatine 用 pylon + SDL3 建窗口，再把 {@code SDL_Vulkan_CreateSurface}
 * 之类的函数地址交给 native。OpenCheatBreaker 的窗口是 LWJGL2 的 {@code Display} 建的，换窗口等于
 * 重写整个输入与显示层。所以这里只是把已有窗口的 HWND 交给 native —— Windows 上 native 支持
 * 用 HWND 自己建 {@code VK_KHR_win32_surface}（见 native/src/render/renderer.cpp 的 selfSurface 分支）。
 *
 * <p>LWJGL2 没有公开 HWND 的 API，只能反射：{@code Display.display_impl} →
 * {@code WindowsDisplay.hwnd}。两个成员都是私有的，所以这里 catch 所有反射异常并返回 0，
 * 由调用方判断并给出可读的错误。
 */
public final class DisplayBridge {
	private DisplayBridge() {
	}

	/** 当前窗口的 HWND；拿不到时返回 0。 */
	public static long handle() {
		Object implementation = displayImplementation();
		if (implementation == null) {
			return 0L;
		}
		try {
			Field hwnd = implementation.getClass().getDeclaredField("hwnd");
			hwnd.setAccessible(true);
			return hwnd.getLong(implementation);
		} catch (ReflectiveOperationException | RuntimeException error) {
			return 0L;
		}
	}

	/** {@code WindowsDisplay} 实例，其他平台返回 null。 */
	private static Object displayImplementation() {
		try {
			Class<?> display = Class.forName("org.lwjgl.opengl.Display");
			try {
				Method getter = display.getDeclaredMethod("getImplementation");
				getter.setAccessible(true);
				return getter.invoke(null);
			} catch (NoSuchMethodException missing) {
				// 老版本没有 getter，直接读字段
				Field field = display.getDeclaredField("display_impl");
				field.setAccessible(true);
				return field.get(null);
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
			return null;
		}
	}
}

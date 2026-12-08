package yt.ren.astatine.input;

import java.nio.IntBuffer;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;

/**
 * {@code Display.isActive()} 在 Vulkan 路径上的替代品。
 *
 * <p>pylon 的 {@code Display.isActive()} 基于 SDL3，实测在窗口确实有输入焦点时也会返回 false。
 * 而 {@code Minecraft.setIngameFocus()} 的第一道门就是它：
 *
 * <pre>
 * public void setIngameFocus() {
 *     if (Display.isActive() &amp;&amp; !this.inGameHasFocus) { ... }
 * }
 * </pre>
 *
 * <p>后果是：世界里点鼠标永远进不了"游戏内焦点"（{@code inGameHasFocus} 一直是 false），
 * 于是左键不挖/不攻击、右键不放置；而 GUI 不需要这个焦点，所以物品栏里一切正常。
 *
 * <p>判据有三条，缺一条就会在某个时间窗口里误判成"玩家切走了"：
 *
 * <ul>
 *   <li><b>键盘焦点 <i>或</i> 鼠标焦点</b>任一成立就算在交互。SDL3 在抓了鼠标、切了相对模式的窗口上会清掉
 *       {@code MOUSE_FOCUS}，而 {@code INPUT_FOCUS} 在窗口重建/全屏切换之后要等下一个事件泵周期才置位，
 *       只认 {@code INPUT_FOCUS} 就会在那几帧里返回 false。
 *   <li><b>窗口还没显示出来（{@code HIDDEN}）时不算失去焦点</b>。窗口是用
 *       {@code SDL_PROP_WINDOW_CREATE_HIDDEN_BOOLEAN = true} 建的，在 pylon 调 {@code SDL_ShowWindow}
 *       之前 SDL 一定没有焦点位，那一瞬间不代表玩家切走了。
 *   <li><b>读失败（窗口已销毁、SDL 未初始化）时保持上一次的值</b>，不要乐观地返回 true 也不要说 false：
 *       一个假的 false 会把玩家锁在世界交互之外（见上），假的 true 只会让 fps 上限和云淡一点点。
 * </ul>
 *
 * <p>另外提供窗口的<b>物理像素</b>尺寸：{@code SDL_GetWindowSizeInPixels} 和 Vulkan swapchain 的
 * {@code currentExtent} 是同一个坐标系，而 {@code Minecraft.toggleFullscreen()} 原来用的 AWT
 * {@code GraphicsEnvironment.getBounds()} 是 Java2D 用户空间（受 DPI 缩放影响），两者不一致时
 * {@code glViewport} 会比实际画面矮一截，顶部留下从未写过的行 —— 多张 swapchain image 交替显示各自的
 * 旧内容，看起来就是一条在闪的长方形。
 */
public final class WindowFocus {
	private static long sdlWindow;
	/** 最后一次确定的焦点状态。SDL 的 flags 由事件泵更新，读它的那一帧可能比真实状态慢一拍。 */
	private static boolean lastKnownActive = true;

	private WindowFocus() {
	}

	/** VulkanSurface 建好窗口后调用；窗口销毁时传 0，别让后面的人去读已经释放的 SDL_Window。 */
	public static void attach(long window) {
		sdlWindow = window;
		lastKnownActive = true;
	}

	/**
	 * 窗口是不是由 pylon(SDL3) 托管的。是的话输入路径已经归 SDL 了，任何再叠一层的 raw input
	 * （JInput 的 {@code DirectAndRawInputEnvironmentPlugin}，Windows 上走 {@code RegisterRawInputDevices}）
	 * 都会把 {@code WM_INPUT} 抢走，正在用 SDL 事件队列的窗口就收不到鼠标消息 —— 世界里挖不动、放不了方块。
	 */
	public static boolean isSdlBackend() {
		return sdlWindow != 0L;
	}

	private static boolean rawInputBypassed;

	/**
	 * 记一次"raw mouse 的位移改由 pylon 提供"。
	 *
	 * <p>不改设置项的值：开关留着，语义变成"用 pylon 的累积位移"。pylon 的 {@code MouseSdl.pollMouse} 把一帧内
	 * 每个 {@code SDL_EVENT_MOUSE_MOTION} 的 xrel/yrel 都累加进 {@code accumDx/accumDy}，{@code getDX()/getDY()}
	 * 拿到的是完整位移、不丢事件，而且天然是事件驱动的最高频率 —— 比 {@code mousePollingRate} 那个定时轮询更准。
	 * 原来那条 JInput 的 {@code DirectAndRawInputEnvironmentPlugin} 反而有害：它 {@code RegisterRawInputDevices}
	 * 抢走 {@code WM_INPUT}，SDL 就收不到鼠标按键状态，世界里挖不动、放不了方块。
	 */
	public static void noteRawInputBypassed(String where) {
		if (rawInputBypassed) {
			return;
		}
		rawInputBypassed = true;
		System.out.println("[input] raw mouse deltas come from pylon (SDL3) instead of JInput raw input (" + where
			+ "): JInput's raw input takes the window's mouse messages away from the SDL event queue");
	}

	public static boolean isActive() {
		long window = sdlWindow;
		if (window == 0L) {
			try {
				return org.lwjgl.opengl.Display.isActive();
			} catch (Throwable ignored) {
				return true;
			}
		}
		try {
			long flags = SDLVideo.SDL_GetWindowFlags(window);
			boolean focused = (flags & (SDLVideo.SDL_WINDOW_INPUT_FOCUS | SDLVideo.SDL_WINDOW_MOUSE_FOCUS)) != 0;
			boolean hidden = (flags & SDLVideo.SDL_WINDOW_HIDDEN) != 0;
			lastKnownActive = focused || hidden;
			return lastKnownActive;
		} catch (Throwable ignored) {
			return lastKnownActive;
		}
	}

	/** 窗口宽度（物理像素，和 swapchain 的 extent 同坐标系）。拿不到返回 0。 */
	public static int width() {
		return size(true);
	}

	/** 窗口高度（物理像素，和 swapchain 的 extent 同坐标系）。拿不到返回 0。 */
	public static int height() {
		return size(false);
	}

	private static int size(boolean wantWidth) {
		long window = sdlWindow;
		if (window == 0L) {
			return 0;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer w = stack.mallocInt(1);
			IntBuffer h = stack.mallocInt(1);
			if (!SDLVideo.SDL_GetWindowSizeInPixels(window, w, h)) {
				return 0;
			}
			return wantWidth ? w.get(0) : h.get(0);
		} catch (Throwable ignored) {
			return 0;
		}
	}
}

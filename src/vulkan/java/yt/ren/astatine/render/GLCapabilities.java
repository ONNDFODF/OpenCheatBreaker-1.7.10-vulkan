package yt.ren.astatine.render;

import static org.lwjgl.opengl.GL11.GL_RENDERER;
import static org.lwjgl.opengl.GL11.GL_VENDOR;
import static org.lwjgl.opengl.GL11.GL_VERSION;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import org.lwjgl.opengl.ContextCapabilities;

import sun.misc.Unsafe;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;

public final class GLCapabilities {
    private GLCapabilities() {
    }

    private static final List<String> SUPPORTED = Arrays.asList(
        "OpenGL11", "OpenGL12", "OpenGL13", "OpenGL14", "OpenGL15", "OpenGL20", "OpenGL21", "OpenGL30",
        "GL_ARB_multitexture", "GL_ARB_texture_env_combine", "GL_EXT_blend_func_separate",
        "GL_ARB_framebuffer_object", "GL_ARB_vertex_buffer_object", "GL_NV_fog_distance"
    );

    private static volatile ContextCapabilities capabilities;

    /** 等价于 Kotlin 的 `by lazy`（默认 SYNCHRONIZED，所以这里是双检锁）。 */
    public static ContextCapabilities getCapabilities() {
        ContextCapabilities result = capabilities;
        if (result == null) {
            synchronized (GLCapabilities.class) {
                result = capabilities;
                if (result == null) {
                    result = createCapabilities();
                    capabilities = result;
                }
            }
        }
        return result;
    }

    /**
     * 造一个假的 {@link ContextCapabilities}：跳过构造函数（真实实现一进去就探测 GL 上下文），
     * 再把上面 {@link #SUPPORTED} 里的能力位全部打开。
     *
     * <p>注意两个坑，这是本文件存在的全部理由：
     * <ol>
     *   <li>构造函数是包私有的，而且需要 GL 上下文 → 用 {@code Unsafe.allocateInstance} 跳过它；</li>
     *   <li>能力位字段是 {@code public final boolean}，反射的 {@code Field.setBoolean} 会抛
     *       {@code IllegalAccessException}（final 字段不可写）——上游正是这样被静默吞掉、
     *       导致所有能力恒为 false（于是 framebuffer object / multitexture 全部不可用）。
     *       这里改用 {@code Unsafe.putBoolean} 按字段偏移直接写。</li>
     * </ol>
     * 写入发生在 {@link #getCapabilities()} 首次调用时，早于游戏读取这些字段，不会有 JIT 常量折叠的问题。
     */
    private static ContextCapabilities createCapabilities() {
        Unsafe unsafe = Memory.unsafe();
        ContextCapabilities created;
        try {
            created = (ContextCapabilities) unsafe.allocateInstance(ContextCapabilities.class);
        } catch (InstantiationException error) {
            throw new IllegalStateException(error);
        }
        for (String name : SUPPORTED) {
            try {
                Field field = ContextCapabilities.class.getField(name);
                unsafe.putBoolean(created, unsafe.objectFieldOffset(field), true);
            } catch (Throwable ignored) {
                // 字段不存在（旧版 LWJGL）或写不进去：跳过，与上游 runCatching 的行为一致
            }
        }
        return created;
    }

    public static String string(int name) {
        switch (name) {
            case GL_VENDOR:
                switch (Native.vendorId()) {
                    case 0x10DE:
                        return "NVIDIA Corporation";
                    case 0x1002:
                        return "ATI Technologies Inc.";
                    case 0x8086:
                        return "Intel";
                    default:
                        return "Vulkan";
                }

            case GL_RENDERER:
                return Native.deviceName();

            case GL_VERSION: {
                int version = Native.apiVersion();
                return "Vulkan " + (version >>> 22) + "." + ((version >>> 12) & 0x3FF) + "." + (version & 0xFFF) + " (Astatine)";
            }

            default:
                return "";
        }
    }
}

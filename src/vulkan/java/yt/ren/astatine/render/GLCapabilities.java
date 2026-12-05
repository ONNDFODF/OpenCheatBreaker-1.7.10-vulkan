package yt.ren.astatine.render;

import static org.lwjgl.opengl.GL11.GL_RENDERER;
import static org.lwjgl.opengl.GL11.GL_VENDOR;
import static org.lwjgl.opengl.GL11.GL_VERSION;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.lwjgl.opengl.ContextCapabilities;

import yt.ren.astatine.Native;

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
     * 上游用 Unsafe 的 allocateInstance 分配 ContextCapabilities：这个类的构造函数是包私有的，
     * 而且一进去就用真实 GL 上下文探测能力，所以必须跳过构造函数直接分配。
     * Java 版的 Memory 没有把 Unsafe 暴露出来，sun.misc 在 --release 8 下又不能直接引用，
     * 这里改成运行时反射取 theUnsafe 和 allocateInstance（JDK 8 与 17+ 行为一致，不引入新依赖）。
     */
    private static ContextCapabilities createCapabilities() {
        ContextCapabilities created;
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
            created = (ContextCapabilities) allocateInstance.invoke(unsafe, ContextCapabilities.class);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
        for (String name : SUPPORTED) {
            // luka: 上游是 runCatching：字段不存在（旧版 LWJGL）或者写不进去都直接跳过
            try {
                ContextCapabilities.class.getField(name).setBoolean(created, true);
            } catch (Throwable ignored) {
                // 保持上游行为：失败静默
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

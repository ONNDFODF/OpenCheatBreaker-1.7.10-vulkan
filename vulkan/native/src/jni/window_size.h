#pragma once

namespace at::jni {
    /**
     * windowSize 的默认实现（Java 侧给不出 SDL_GetWindowSizeInPixels 那样的函数指针时用）。
     *
     * <p>刻意放在单独的编译单元里：Windows 实现要 include &lt;windows.h&gt;，
     * 而 windows.h 会把 {@code near} / {@code far} / {@code min} / {@code max} 定义成宏，
     * 污染 terrain/mesher.h 这类含同名成员的 C++ 头文件。单独一个 .cpp 就不会传染。
     */
    bool defaultWindowSize(void *window, int *width, int *height);
}

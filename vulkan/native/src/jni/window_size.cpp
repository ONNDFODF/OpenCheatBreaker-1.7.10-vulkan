// windowSize 的默认实现。
// 单独一个编译单元，避免 <windows.h> 的 near/far/min/max 宏泄漏到 terrain/mesher.h 等头文件里。

#include "jni/window_size.h"

#ifdef _WIN32
#include <windows.h>

namespace at::jni {
    bool defaultWindowSize(void *window, int *width, int *height) {
        if (!window) return false;
        RECT rect{};
        if (!::GetClientRect(static_cast<HWND>(window), &rect)) return false;
        *width = static_cast<int>(rect.right - rect.left);
        *height = static_cast<int>(rect.bottom - rect.top);
        return true;
    }
}
#else
namespace at::jni {
    bool defaultWindowSize(void *, int *, int *) {
        return false;
    }
}
#endif

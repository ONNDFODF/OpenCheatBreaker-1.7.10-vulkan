#pragma once

#include "vulkan/presenter.h"
#include "vulkan/device.h"
#include "vulkan/memory.h"

#include <memory>
#include <vector>

namespace at {
    /**
     * OpenCheatBreaker 专用呈现路径：Vulkan 渲染到离屏 image，读回后用 GDI 贴到 LWJGL2 的窗口。
     *
     * <p>为什么需要它（见 README-luka-vulkan-1.7.10.md §6.8）：
     * LWJGL2 建窗口时做了 {@code SetPixelFormat}（WGL 建 GL 上下文必需），
     * 而 DXGI / Vulkan 的 flip model swapchain 会拒绝这种 HWND ——
     * {@code CreateSwapChainForHwnd} 返回 E_ACCESSDENIED，
     * {@code vkCreateSwapchainKHR} 返回 VK_ERROR_NATIVE_WINDOW_IN_USE_KHR。
     * GDI 的 {@code StretchDIBits} 不受这个限制，所以走"离屏渲染 + 读回 + 贴图"。
     *
     * <p>代价：每帧一次全屏读回 + GDI blit（1280x720 ≈ 3.5 MB），1 ms 量级。
     * 换来的是窗口、消息循环、鼠标键盘全部留在 LWJGL2 手里，不用重写输入层。
     *
     * <p>上游 Astatine 用 pylon/SDL3 自建窗口从而能直接用 swapchain；
     * 那条路需要把 {@code Display}/{@code Mouse}/{@code Keyboard} 一起接管，属于另一个量级的改造。
     */
    class GdiPresenter : public Presenter {
    public:
        GdiPresenter(const Device &device, MemoryAllocator &allocator, void *window);

        ~GdiPresenter() override;

        bool create(u32 requestedWidth, u32 requestedHeight, bool vsync) override;

        int acquire(VkSemaphore available) override;

        void sync(SubmitSync &sync, VkCommandBuffer commands, u32 index, bool first, bool presenting) override;

        bool present(u32 index) override;

        bool setVsync(bool enabled) override;

    private:
        void blit(u32 index);

        const Device &device;
        MemoryAllocator &allocator;
        void *window;
        bool vsync = false;
        u32 next = 0;

        std::vector<std::unique_ptr<GpuImage> > owned;
        std::unique_ptr<GpuBuffer> staging;
        VkCommandPool pool = VK_NULL_HANDLE;
        VkCommandBuffer commands = VK_NULL_HANDLE;
    };
} // namespace at

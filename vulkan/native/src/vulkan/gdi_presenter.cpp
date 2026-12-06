#include "vulkan/gdi_presenter.h"

#include "core/error.h"
#include "core/log.h"
#include "render/renderer.h"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif

namespace at {
    static u32 imageCount() { return Renderer::FRAMES + 1; }

    GdiPresenter::GdiPresenter(const Device &device, MemoryAllocator &allocator, void *window)
        : device(device), allocator(allocator), window(window) {
        format = VK_FORMAT_B8G8R8A8_UNORM; // GDI 的 32bpp BI_RGB 就是 BGRA
        layout = VK_IMAGE_LAYOUT_GENERAL;
        blitTarget = true;
        readSource = true;
    }

    GdiPresenter::~GdiPresenter() = default;

    bool GdiPresenter::create(u32 requestedWidth, u32 requestedHeight, bool vsync) {
        if (requestedWidth == 0 || requestedHeight == 0) return false;
        this->vsync = vsync;
        const VkResult idle = device.waitIdle();
        if (idle != VK_SUCCESS) {
            log::error("[resize] the device was already lost before the GDI presenter was rebuilt: vkDeviceWaitIdle = %d "
                       "(requested %ux%u); nothing was destroyed", static_cast<int>(idle), requestedWidth,
                       requestedHeight);
            return false;
        }
        // 命令缓冲随 command pool 一起销毁，不需要单独 vkFreeCommandBuffers
        commands = VK_NULL_HANDLE;
        if (pool) {
            vkDestroyCommandPool(device.handle, pool, nullptr);
            pool = VK_NULL_HANDLE;
        }
        images.clear();
        views.clear();
        owned.clear();
        staging.reset();

        for (u32 i = 0; i < imageCount(); i++) {
            auto image = std::make_unique<GpuImage>(
                device, allocator, requestedWidth, requestedHeight, 1, format, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
            images.push_back(image->handle);
            views.push_back(image->view);
            owned.push_back(std::move(image));
        }

        staging = std::make_unique<GpuBuffer>(
            device, allocator, static_cast<u64>(requestedWidth) * requestedHeight * 4u, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        VkCommandPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        poolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        poolInfo.queueFamilyIndex = device.queueFamily;
        check(vkCreateCommandPool(device.handle, &poolInfo, nullptr, &pool), "vkCreateCommandPool");

        VkCommandBufferAllocateInfo allocateInfo{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        allocateInfo.commandPool = pool;
        allocateInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        allocateInfo.commandBufferCount = 1;
        check(vkAllocateCommandBuffers(device.handle, &allocateInfo, &commands), "vkAllocateCommandBuffers");

        width = requestedWidth;
        height = requestedHeight;
        next = 0;
        log::info("GDI presenter: %u offscreen images of %ux%u, blitted to the LWJGL2 window", imageCount(), width,
                  height);
        return true;
    }

    int GdiPresenter::acquire(VkSemaphore) {
        if (images.empty()) return -1;
        int index = static_cast<int>(next);
        next = (next + 1) % static_cast<u32>(images.size());
        return index;
    }

    void GdiPresenter::sync(SubmitSync &, VkCommandBuffer, u32, bool, bool) {
        // 没有 acquire 要等，也没有 present 要 signal：读回在 present() 里同步做
    }

    bool GdiPresenter::present(u32 index) {
        if (images.empty() || index >= images.size()) return false;
        // 等这一帧真的画完再读回。presenter 拿不到 Renderer 的 per-frame fence，
        // 这里用设备级等待：多花一次 GPU 完成时间，换来画面一定正确。
        const VkResult idle = device.waitIdle();
        if (idle != VK_SUCCESS) {
            static u32 lostLogged = 0;
            if (lostLogged++ < 3)
                log::error("[device-lost] the GDI presenter cannot read the frame back: vkDeviceWaitIdle = %d "
                           "(image %u, %ux%u)", static_cast<int>(idle), index, width, height);
            return false;
        }
        blit(index);
        static std::atomic<u32> blits{0};
        u32 count = blits.fetch_add(1);
        if (count < 3 || count % 600 == 0) {
            log::info("GDI present #%u: image %u, %ux%u", count, index, width, height);
        }
        return true;
    }

    bool GdiPresenter::setVsync(bool enabled) {
        vsync = enabled;
        return true;
    }

    void GdiPresenter::blit(u32 index) {
#ifdef _WIN32
        if (!window || !staging || !commands) return;

        VkCommandBufferBeginInfo beginInfo{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        beginInfo.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(commands, &beginInfo), "vkBeginCommandBuffer");

        VkBufferImageCopy region{};
        region.bufferOffset = 0;
        region.bufferRowLength = 0;
        region.bufferImageHeight = 0;
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.imageOffset = {0, 0, 0};
        region.imageExtent = {width, height, 1};
        vkCmdCopyImageToBuffer(commands, images[index], VK_IMAGE_LAYOUT_GENERAL, staging->handle, 1, &region);
        check(vkEndCommandBuffer(commands), "vkEndCommandBuffer");

        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &commands;
        check(vkQueueSubmit(device.queue, 1, &submit, VK_NULL_HANDLE), "vkQueueSubmit");
        check(vkQueueWaitIdle(device.queue), "vkQueueWaitIdle");

        BITMAPINFO info{};
        info.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
        info.bmiHeader.biWidth = static_cast<LONG>(width);
        info.bmiHeader.biHeight = -static_cast<LONG>(height); // 负高度 = 自上而下
        info.bmiHeader.biPlanes = 1;
        info.bmiHeader.biBitCount = 32;
        info.bmiHeader.biCompression = BI_RGB;
        info.bmiHeader.biSizeImage = width * height * 4u;

        HDC dc = GetDC(static_cast<HWND>(window));
        if (!dc) {
            log::warn("GDI blit: GetDC failed for window %p", window);
            return;
        }
        // 探针：确认读回的内容不是全 0（若全 0 说明渲染侧没画东西，而不是贴图失败）
        static std::atomic<u32> samples{0};
        if (samples.fetch_add(1) < 3) {
            const u8 *pixels = staging->mapped();
            const u32 center = (height / 2) * width * 4u + (width / 2) * 4u;
            log::info("GDI blit sample #%u: corner=%02x%02x%02x%02x center=%02x%02x%02x%02x", samples.load(),
                      pixels[0], pixels[1], pixels[2], pixels[3], pixels[center], pixels[center + 1],
                      pixels[center + 2], pixels[center + 3]);
        }
        int lines = StretchDIBits(dc, 0, 0, static_cast<int>(width), static_cast<int>(height), 0, 0,
                                  static_cast<int>(width), static_cast<int>(height), staging->mapped(), &info,
                                  DIB_RGB_COLORS, SRCCOPY);
        // GDI 是批处理的：不 flush 的话调用返回了、像素也可能还没进 DC 的可见表面
        GdiFlush();
        static std::atomic<u32> stretches{0};
        u32 probe = stretches.fetch_add(1);
        if (probe < 3) {
            COLORREF screen = GetPixel(dc, static_cast<int>(width) / 2, static_cast<int>(height) / 2);
            log::info("StretchDIBits=%d (want %u); GetPixel(centre)=0x%06lx", lines, height,
                      static_cast<unsigned long>(screen));
        }
        ReleaseDC(static_cast<HWND>(window), dc);
#endif
    }
} // namespace at

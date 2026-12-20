#include "vulkan/swapchain.h"

#include <cstdlib>
#include <cstring>

#include "core/error.h"
#include "core/log.h"
#include "vulkan/device.h"
#include "vulkan/frame.h"

namespace at {
    Swapchain::Swapchain(const Device &device, VkSurfaceKHR surface) : device(device), surface(surface) {
        format = chooseFormat();
        layout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device.handle, &fenceInfo, nullptr, &acquireFence), "vkCreateFence");
    }

    Swapchain::~Swapchain() {
        releaseHeld();
        if (acquireFence) vkDestroyFence(device.handle, acquireFence, nullptr);
        destroyViews();
        if (handle) vkDestroySwapchainKHR(device.handle, handle, nullptr);
    }

    /*
     * luka (OpenCheatBreaker, resize reports): a window that cannot be rebuilt used to fail without a word — the caller
     * only saw "false" and the log ended at the resize line. Every branch here now says which call failed and, for the
     * ones that depend on the surface, what the surface allowed (currentExtent / minImageExtent / maxImageExtent), so a
     * resize that ends in VK_ERROR_DEVICE_LOST or in a rejected size can be read off the log instead of guessed at.
     */
    bool Swapchain::create(u32 requestedWidth, u32 requestedHeight, bool vsync) {
        releaseHeld(); // an image kept from the old swapchain is not used any more
        VkSurfaceCapabilitiesKHR capabilities{};
        const VkResult capabilitiesResult =
                vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.physical, surface, &capabilities);
        if (capabilitiesResult != VK_SUCCESS) {
            log::error("[swapchain] vkGetPhysicalDeviceSurfaceCapabilitiesKHR failed: %d (surface %p, %ux%u asked for)",
                       static_cast<int>(capabilitiesResult), reinterpret_cast<void *>(surface), requestedWidth,
                       requestedHeight);
            if (capabilitiesResult == VK_ERROR_DEVICE_LOST)
                lost::note(capabilitiesResult, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
            // the surface is gone or the window changed under us again: the next frame asks again
            if (capabilitiesResult == VK_ERROR_SURFACE_LOST_KHR || capabilitiesResult == VK_ERROR_OUT_OF_DATE_KHR)
                return false;
            throw VulkanError(capabilitiesResult, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
        }
        VkExtent2D current = capabilities.currentExtent;
        // A live surface always offers a range of image sizes: minImageExtent is at least 1x1 and maxImageExtent is the
        // limit the clamp() below needs. maxImageExtent 0x0 is therefore not "the application chooses" and not "the
        // window is 0x0 for a moment" (a minimised window reports currentExtent 0x0 but keeps maxImageExtent at, say,
        // 16384x16384): the surface has stopped presenting to the window altogether -- the window it was made from is
        // gone, or it outlived its HWND. No requested size can fix it, and vkCreateSwapchainKHR would only fail, so the
        // swapchain stops here and the renderer makes the surface again (Presenter::replaceSurface).
        // Logged once per dead surface, not once per frame: this path used to print two ERROR lines every frame for
        // thousands of frames (#3060 in the AMD report) and spent a vkDeviceWaitIdle on each attempt.
        if (capabilities.maxImageExtent.width == 0 || capabilities.maxImageExtent.height == 0) {
            if (!lostSurface) {
                lostSurface = true;
                log::error("[swapchain] the surface offers no image sizes at all (currentExtent %ux%u, minImageExtent "
                           "%ux%u, maxImageExtent %ux%u, surface %p): it stopped presenting to the window. Rebuilding the "
                           "surface, not the swapchain; %ux%u was asked for", current.width, current.height,
                           capabilities.minImageExtent.width, capabilities.minImageExtent.height,
                           capabilities.maxImageExtent.width, capabilities.maxImageExtent.height,
                           reinterpret_cast<void *>(surface), requestedWidth, requestedHeight);
            }
            return false;
        }
        // A window surface reports 0xFFFFFFFF in currentExtent while the platform lets the application choose; every
        // other value is the size the compositor wants and has to be used as it is (clamp() would fight the window).
        const bool sizeIsOurs = current.width == 0xFFFFFFFFu || current.height == 0xFFFFFFFFu;
        u32 extentWidth = current.width == 0xFFFFFFFFu
                              ? clamp(requestedWidth, capabilities.minImageExtent.width,
                                      capabilities.maxImageExtent.width)
                              : current.width;
        u32 extentHeight = current.height == 0xFFFFFFFFu
                               ? clamp(requestedHeight, capabilities.minImageExtent.height,
                                       capabilities.maxImageExtent.height)
                               : current.height;
        if (extentWidth == 0 || extentHeight == 0) {
            log::error("[swapchain] the window would have no pixels: asked for %ux%u, currentExtent %ux%u (0xFFFFFFFF ="
                       " the application chooses), minImageExtent %ux%u, maxImageExtent %ux%u, surface %p",
                       requestedWidth, requestedHeight, current.width, current.height,
                       capabilities.minImageExtent.width, capabilities.minImageExtent.height,
                       capabilities.maxImageExtent.width, capabilities.maxImageExtent.height,
                       reinterpret_cast<void *>(surface));
            return false;
        }
        if (extentWidth != requestedWidth || extentHeight != requestedHeight) {
            log::warn("[swapchain] %ux%u was asked for, %ux%u is what the surface takes (currentExtent %ux%u%s, "
                      "minImageExtent %ux%u, maxImageExtent %ux%u)",
                      requestedWidth, requestedHeight, extentWidth, extentHeight, current.width, current.height,
                      sizeIsOurs ? ", the application chooses" : ", fixed by the window",
                      capabilities.minImageExtent.width, capabilities.minImageExtent.height,
                      capabilities.maxImageExtent.width, capabilities.maxImageExtent.height);
        }

        u32 imageCount = capabilities.minImageCount + 1;
        if (const char *wanted = std::getenv("ASTATINE_SWAPCHAIN_IMAGES")) {
            const int parsed = std::atoi(wanted);
            if (parsed > 0) imageCount = static_cast<u32>(parsed);
        }
        if (capabilities.maxImageCount > 0 && imageCount > capabilities.maxImageCount)
            imageCount = capabilities.maxImageCount;
        if (imageCount < capabilities.minImageCount) imageCount = capabilities.minImageCount;
        VkCompositeAlphaFlagBitsKHR compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
        if (!(capabilities.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)) {
            u32 supported = capabilities.supportedCompositeAlpha;
            compositeAlpha = static_cast<VkCompositeAlphaFlagBitsKHR>(supported & (~supported + 1));
        }

        VkSwapchainKHR old = handle;
        VkSwapchainCreateInfoKHR info{.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
        info.surface = surface;
        info.minImageCount = imageCount;
        info.imageFormat = format;
        info.imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        info.imageExtent = {.width = extentWidth, .height = extentHeight};
        info.imageArrayLayers = 1;
        info.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | (
                              capabilities.supportedUsageFlags & (VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                                                  VK_IMAGE_USAGE_TRANSFER_DST_BIT));
        blitTarget = (capabilities.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0;
        readSource = (capabilities.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) != 0;
        info.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
        info.preTransform = capabilities.currentTransform;
        info.compositeAlpha = compositeAlpha;
        info.presentMode = choosePresentMode(vsync);
        fifo = info.presentMode == VK_PRESENT_MODE_FIFO_KHR;
        // luka: VkSurfaceFullScreenExclusiveInfoEXT with DISALLOWED (declared here: the Win32 Vulkan header is not used)
        struct FullScreenExclusiveInfo {
            VkStructureType sType;
            const void *pNext;
            int32_t fullScreenExclusive;
        } exclusiveInfo{static_cast<VkStructureType>(1000255000), nullptr, 2};
        if (device.fullScreenExclusiveOff) info.pNext = &exclusiveInfo;
        info.clipped = VK_TRUE;
        info.oldSwapchain = old;
        VkSwapchainKHR created = VK_NULL_HANDLE;
        const VkResult createdResult = vkCreateSwapchainKHR(device.handle, &info, nullptr, &created);
        if (createdResult != VK_SUCCESS) {
            log::error("[swapchain] vkCreateSwapchainKHR failed: %d (asked for %ux%u, extent %ux%u, currentExtent %ux%u,"
                       " minImageExtent %ux%u, maxImageExtent %ux%u, images %u of %u..%u, format %d, colorSpace %d, "
                       "presentMode %d, compositeAlpha 0x%x, transform 0x%x, usage 0x%x of 0x%x, oldSwapchain %p)",
                       static_cast<int>(createdResult), requestedWidth, requestedHeight, info.imageExtent.width,
                       info.imageExtent.height, current.width, current.height, capabilities.minImageExtent.width,
                       capabilities.minImageExtent.height, capabilities.maxImageExtent.width,
                       capabilities.maxImageExtent.height, imageCount, capabilities.minImageCount,
                       capabilities.maxImageCount, static_cast<int>(info.imageFormat),
                       static_cast<int>(info.imageColorSpace), static_cast<int>(info.presentMode),
                       static_cast<unsigned>(info.compositeAlpha), static_cast<unsigned>(info.preTransform),
                       static_cast<unsigned>(info.imageUsage), static_cast<unsigned>(capabilities.supportedUsageFlags),
                       reinterpret_cast<void *>(old));
            if (createdResult == VK_ERROR_DEVICE_LOST) lost::note(createdResult, "vkCreateSwapchainKHR");
            // the window changed again while this one was being made, or its surface went away: try again next frame
            if (createdResult == VK_ERROR_OUT_OF_DATE_KHR || createdResult == VK_ERROR_SURFACE_LOST_KHR) return false;
            throw VulkanError(createdResult, "vkCreateSwapchainKHR");
        }
        destroyViews();
        if (old) vkDestroySwapchainKHR(device.handle, old, nullptr);
        handle = created;
        width = extentWidth;
        height = extentHeight;

        uint32_t count = 0;
        check(vkGetSwapchainImagesKHR(device.handle, handle, &count, nullptr), "vkGetSwapchainImagesKHR");
        images.resize(count);
        check(vkGetSwapchainImagesKHR(device.handle, handle, &count, images.data()), "vkGetSwapchainImagesKHR");
        views.resize(count);
        renderFinished.resize(count);
        for (VkSemaphore &semaphore: renderFinished) {
            VkSemaphoreCreateInfo semaphoreInfo{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            check(vkCreateSemaphore(device.handle, &semaphoreInfo, nullptr, &semaphore), "vkCreateSemaphore");
        }
        for (u32 i = 0; i < count; i++) {
            VkImageViewCreateInfo viewInfo{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
            viewInfo.image = images[i];
            viewInfo.viewType = VK_IMAGE_VIEW_TYPE_2D;
            viewInfo.format = format;
            viewInfo.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            const VkResult viewResult = vkCreateImageView(device.handle, &viewInfo, nullptr, &views[i]);
            if (viewResult != VK_SUCCESS) {
                log::error("[swapchain] vkCreateImageView %u/%u failed: %d (image %p, %ux%u, format %d)", i, count,
                           static_cast<int>(viewResult), reinterpret_cast<void *>(images[i]), width, height,
                           static_cast<int>(format));
                if (viewResult == VK_ERROR_DEVICE_LOST) lost::note(viewResult, "vkCreateImageView (swapchain)");
                throw VulkanError(viewResult, "vkCreateImageView");
            }
        }
        log::info("[swapchain] created %ux%u: %u images, present mode %d, vsync %d", width, height, count,
                  static_cast<int>(info.presentMode), vsync ? 1 : 0);
        return true;
    }

    bool Swapchain::replaceSurface(VkSurfaceKHR replacement) {
        if (replacement == VK_NULL_HANDLE) return false;
        // Everything below belongs to the surface that just died: an image kept from it is never given back, the
        // semaphores were signalled by it, and the old swapchain must not be passed as `oldSwapchain` to
        // vkCreateSwapchainKHR for a different surface.
        held = -1;
        available = VK_NULL_HANDLE;
        destroyViews();
        if (handle) vkDestroySwapchainKHR(device.handle, handle, nullptr);
        handle = VK_NULL_HANDLE;
        surface = replacement;
        lostSurface = false;
        return true;
    }

    int Swapchain::acquire(VkSemaphore semaphore) {
        if (held >= 0) { // kept by acquireOrDefer before the old path was switched back on: use it up first
            bool notReady = false;
            return acquireOrDefer(semaphore, false, notReady);
        }
        available = semaphore;
        uint32_t index = 0;
        // luka: bounded like the fence waits (waitFence): a window image that never comes back is logged and handled
        // like an out-of-date swapchain (recreated, the frame is not shown), instead of a game hung without a word
        const u64 limit = gpuWaitLimitNanos();
        VkResult result = vkAcquireNextImageKHR(device.handle, handle, limit ? limit : ~0ull, semaphore, VK_NULL_HANDLE, &index);
        if (result == VK_TIMEOUT || result == VK_NOT_READY) {
            log::error("No window image became free within %llu ms (vkAcquireNextImageKHR); recreating the swapchain",
                       static_cast<unsigned long long>(limit / 1000000ull));
            return -1;
        }
        if (result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR) return static_cast<int>(index);
        if (result == VK_ERROR_OUT_OF_DATE_KHR) return -1;
        if (result == VK_ERROR_DEVICE_LOST) lost::note(result, "vkAcquireNextImageKHR");
        throw VulkanError(result, "vkAcquireNextImageKHR");
    }

    /*
     * luka (2026-12-05, players: ~4-7k FPS on Windows, ~10x that on Linux). On Windows (NVIDIA, a window, IMMEDIATE)
     * the screen gives a window image back ~190 us after it was shown, and every frame's copy into the window waited
     * for that on the GPU: the frame rate could not pass ~5,000 whatever was drawn (rig, sky view: 4,200 FPS, GPU
     * "busy" 220 us of which 190 was that wait; showing every 8th frame: 11,500). Linux's compositors hand images
     * back at once. So the image is now asked for with a fence, and while frames are fast (the caller's mayDefer) a
     * frame whose image is not free yet is drawn but not shown: the image is kept for the next frame, which is newer.
     * What reaches the screen is always the newest finished frame, as with MAILBOX; nothing waits longer than before.
     * VSync (FIFO) keeps the old path, where waiting for the image is the pacing. ASTATINE_PRESENT_DEFER=0 (live flag
     * PRESENT_DEFER, SurfaceTarget::acquire) = the old path (waits for an image and presents every frame).
     */
    int Swapchain::acquireOrDefer(VkSemaphore semaphore, bool mayDefer, bool &notReady) {
        notReady = false;
        if (fifo && held < 0) return acquire(semaphore);
        if (held < 0) {
            uint32_t index = 0;
            const u64 limit = gpuWaitLimitNanos();
            VkResult result = vkAcquireNextImageKHR(device.handle, handle, limit ? limit : ~0ull, VK_NULL_HANDLE,
                                                    acquireFence, &index);
            if (result == VK_TIMEOUT || result == VK_NOT_READY) {
                log::error("No window image became free within %llu ms (vkAcquireNextImageKHR); recreating the swapchain",
                           static_cast<unsigned long long>(limit / 1000000ull));
                return -1;
            }
            if (result == VK_ERROR_OUT_OF_DATE_KHR) return -1;
            if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
                if (result == VK_ERROR_DEVICE_LOST) lost::note(result, "vkAcquireNextImageKHR (deferred)");
                throw VulkanError(result, "vkAcquireNextImageKHR");
            }
            held = static_cast<int>(index);
        }
        VkResult status = vkGetFenceStatus(device.handle, acquireFence);
        if (status == VK_NOT_READY) {
            notReady = true;
            if (mayDefer) return NOT_READY;
            waitFence(device, acquireFence, "a window image");
        } else if (status != VK_SUCCESS) {
            check(status, "vkGetFenceStatus");
        }
        check(vkResetFences(device.handle, 1, &acquireFence), "vkResetFences");
        available = VK_NULL_HANDLE; // the image is free already: the frame has nothing to wait for
        int index = held;
        held = -1;
        return index;
    }

    void Swapchain::releaseHeld() {
        if (held < 0) return;
        held = -1;
        // A kept image from a swapchain being replaced (resize, minimise): its fence should come soon. If a driver
        // never signals it, the fence is left alone (a fence with a signal still due must not be reset or destroyed)
        // and a new one is made, instead of the game stopping at the hang check.
        if (vkWaitForFences(device.handle, 1, &acquireFence, VK_TRUE, 500'000'000ull) == VK_SUCCESS) {
            vkResetFences(device.handle, 1, &acquireFence);
            return;
        }
        log::warn("A kept window image was not given back within 500 ms; using a new fence");
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device.handle, &fenceInfo, nullptr, &acquireFence), "vkCreateFence");
    }

    void Swapchain::sync(SubmitSync &sync, VkCommandBuffer, u32 index, bool first, bool presenting) {
        if (first && available)
            sync.wait(available, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT);
        if (presenting) sync.signal(renderFinished[index]);
    }

    bool Swapchain::present(u32 index) {
        VkSemaphore semaphore = renderFinished[index];
        VkPresentInfoKHR info{.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        info.waitSemaphoreCount = 1;
        info.pWaitSemaphores = &semaphore;
        info.swapchainCount = 1;
        info.pSwapchains = &handle;
        info.pImageIndices = &index;
        VkResult result = vkQueuePresentKHR(device.queue, &info);
        if (result == VK_SUCCESS) return true;
        if (result == VK_SUBOPTIMAL_KHR || result == VK_ERROR_OUT_OF_DATE_KHR) return false;
        if (result == VK_ERROR_DEVICE_LOST) lost::note(result, "vkQueuePresentKHR");
        throw VulkanError(result, "vkQueuePresentKHR");
    }

    void Swapchain::destroyViews() {
        for (VkImageView view: views) vkDestroyImageView(device.handle, view, nullptr);
        views.clear();
        for (VkSemaphore semaphore: renderFinished) vkDestroySemaphore(device.handle, semaphore, nullptr);
        renderFinished.clear();
    }

    VkFormat Swapchain::chooseFormat() const {
        uint32_t count = 0;
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical, surface, &count, nullptr),
              "vkGetPhysicalDeviceSurfaceFormatsKHR");
        std::vector<VkSurfaceFormatKHR> formats(count);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical, surface, &count, formats.data()),
              "vkGetPhysicalDeviceSurfaceFormatsKHR");
        if (count == 1 && formats[0].format == VK_FORMAT_UNDEFINED) return VK_FORMAT_B8G8R8A8_UNORM;
        for (VkFormat preferred: {
                 VK_FORMAT_B8G8R8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_A8B8G8R8_UNORM_PACK32
             }) {
            for (const auto &candidate: formats) {
                if (candidate.format == preferred && candidate.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    return
                            preferred;
            }
        }
        return formats[0].format;
    }

    VkPresentModeKHR Swapchain::choosePresentMode(bool vsync) const {
        if (vsync) return VK_PRESENT_MODE_FIFO_KHR;
        // luka test switch: ASTATINE_FORCE_FIFO=1 waits for the display with VSync off, like a screen-captured window
        if (const char *forced = std::getenv("ASTATINE_FORCE_FIFO"); forced && forced[0] == '1') return VK_PRESENT_MODE_FIFO_KHR;
        uint32_t count = 0;
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical, surface, &count, nullptr);
        std::vector<VkPresentModeKHR> modes(count);
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical, surface, &count, modes.data());
        if (const char *name = std::getenv("ASTATINE_PRESENT_MODE"); name && *name) {
            VkPresentModeKHR wanted = VK_PRESENT_MODE_FIFO_KHR;
            bool recognised = true;
            if (std::strcmp(name, "immediate") == 0) wanted = VK_PRESENT_MODE_IMMEDIATE_KHR;
            else if (std::strcmp(name, "mailbox") == 0) wanted = VK_PRESENT_MODE_MAILBOX_KHR;
            else if (std::strcmp(name, "fifo") == 0) wanted = VK_PRESENT_MODE_FIFO_KHR;
            else recognised = false;
            bool presentInModes = false;
            for (VkPresentModeKHR mode: modes) {
                if (mode == wanted) presentInModes = true;
            }
            if (recognised && presentInModes) {
                log::info("[swapchain] present mode '%s' chosen by ASTATINE_PRESENT_MODE", name);
                return wanted;
            }
            log::warn("[swapchain] ASTATINE_PRESENT_MODE='%s' is unavailable; choosing the default mode", name);
        }
        for (VkPresentModeKHR preferred: {VK_PRESENT_MODE_IMMEDIATE_KHR, VK_PRESENT_MODE_MAILBOX_KHR}) {
            for (VkPresentModeKHR mode: modes) {
                if (mode == preferred) return preferred;
            }
        }
        return VK_PRESENT_MODE_FIFO_KHR;
    }
} // namespace at

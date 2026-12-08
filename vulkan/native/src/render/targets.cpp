#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <thread>
#include "core/flags.h"
#include "render/targets.h"
#include "core/prof.h"

#include "core/error.h"
#include "core/log.h"
#include "render/renderer.h"
#include "vulkan/device.h"
#include "vulkan/render_pass.h"

namespace at {
    namespace {
        // Frames between two attempts at making the surface again: 2, 4, 8, 16, 32, then 60 (once a second at 60 fps).
        u32 surfaceBackoff(u32 failures) {
            return std::min(1u << std::min(failures, 6u), 60u);
        }

        // A rebuild that cannot succeed is retried on every frame, and thousands of identical ERROR lines bury everything
        // else: report the 1st, 2nd, 3rd, 5th, 10th, 100th and then every 600th failure.
        bool shouldReportResizeFailure(u32 failures) {
            return failures <= 3 || failures == 5 || failures == 10 || failures == 100 || failures % 600 == 0;
        }

        void reportResizeFailure(const char *reason, int width, int height, u32 &failures) {
            if (shouldReportResizeFailure(++failures))
                log::error("[resize] %s (%dx%d requested, #%u); the frame is skipped and the rebuild is tried again on "
                           "a later frame", reason, width, height, failures);
        }
    }

    VkRenderPass DrawTarget::renderPass(VkAttachmentLoadOp colorLoad, VkAttachmentLoadOp depthLoad) {
        return pass.handle(colorLoad, depthLoad);
    }

    bool DrawTarget::hasDepth() const {
        return pass.hasDepth();
    }

    Framebuffer::Framebuffer(const Device &device, MemoryAllocator &allocator, RenderPassType &pass, u32 width,
                             u32 height)
        : DrawTarget(pass), device(device), widthValue(width), heightValue(height) {
        // [boot] breadcrumbs: this constructor is the first place the process creates real Vulkan images, and a
        // driver that fail-fasts gives no exception and no dump. Unbuffered stdout in Renderer::initialize means the
        // last one of these lines is on disk before the process dies.
        std::fprintf(stdout, "[boot] framebuffer %ux%u: colour image (format %d)\n", width, height,
                     static_cast<int>(pass.colorFormat));
        std::fflush(stdout);
        color = std::make_unique<GpuImage>(device, allocator, width, height, 1, pass.colorFormat,
                                           VK_IMAGE_ASPECT_COLOR_BIT,
                                           VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
                                           VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                           VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        if (pass.hasDepth()) {
            std::fprintf(stdout, "[boot] framebuffer %ux%u: depth image (format %d)\n", width, height,
                         static_cast<int>(pass.depthFormat));
            std::fflush(stdout);
            depth = std::make_unique<GpuImage>(device, allocator, width, height, 1, pass.depthFormat,
                                               device.depthAspect,
                                               VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT);
        }
        VkImageView attachments[2] = {color->view, depth ? depth->view : VK_NULL_HANDLE};
        VkFramebufferCreateInfo info{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
        info.renderPass = pass.compatible();
        info.attachmentCount = depth ? 2 : 1;
        info.pAttachments = attachments;
        info.width = width;
        info.height = height;
        info.layers = 1;
        std::fprintf(stdout, "[boot] framebuffer %ux%u: vkCreateFramebuffer (renderPass=%p, attachments=%u)\n", width, height,
                     reinterpret_cast<void *>(info.renderPass), info.attachmentCount);
        std::fflush(stdout);
        check(vkCreateFramebuffer(device.handle, &info, nullptr, &handle), "vkCreateFramebuffer");
        std::fprintf(stdout, "[boot] framebuffer %ux%u: ready\n", width, height);
        std::fflush(stdout);
        texture.attach(color.get(), true);
        if (depth) Renderer::get().trackDepth(depth.get());
    }

    Framebuffer::~Framebuffer() {
        vkDestroyFramebuffer(device.handle, handle, nullptr);
    }

    SurfaceTarget::SurfaceTarget(const Device &device, MemoryAllocator &allocator, void *window,
                                 WindowSizeFunction windowSize,
                                 RenderPassType &pass, Presenter &presenter)
        : DrawTarget(pass), device(device), allocator(allocator), window(window), windowSize(windowSize),
          presenter(presenter) {
    }

    SurfaceTarget::~SurfaceTarget() {
        destroyResources();
    }

    u32 SurfaceTarget::width() const {
        return presenter.width;
    }

    u32 SurfaceTarget::height() const {
        return presenter.height;
    }

    VkImage SurfaceTarget::image() const {
        return presenter.images[static_cast<std::size_t>(imageIndex)];
    }

    VkFramebuffer SurfaceTarget::framebuffer() {
        if (imageIndex < 0 && !acquire()) return VK_NULL_HANDLE;
        return framebuffers[static_cast<std::size_t>(imageIndex)];
    }

    void SurfaceTarget::sync(SubmitSync &sync, VkCommandBuffer commands, bool presenting) {
        if (imageIndex < 0) return;
        presenter.sync(sync, commands, static_cast<u32>(imageIndex), !waited, presenting);
        waited = true;
    }

    bool SurfaceTarget::present() {
        bool presented = presenter.present(static_cast<u32>(imageIndex));
        if (!presented) valid = false;
        return presented;
    }

    void SurfaceTarget::endFrame() {
        frameCounter++;
        imageIndex = -1;
        waited = false;
        deferred = false;
        startedThisFrame = false;
        written = false;
        if (valid && !sizeMatches()) valid = false;
    }

    bool SurfaceTarget::acquire() {
        prof::Scope timed(prof::ACQUIRE);
        // luka diagnostic: ASTATINE_PRESENT_EVERY=N shows only every Nth frame, to measure what presenting costs
        const int presentEvery = std::max(1, flags::get(flags::PRESENT_EVERY)); // live (core/flags.h)
        if (presentEvery > 1 && frameCounter % presentEvery != 0) return false;
        // luka: once a frame is not shown (no window image free yet, Swapchain::acquireOrDefer), nothing else in it may
        // draw into the window: a later image would show only what came after
        if (deferred) return false;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!valid && !recreate()) return false;
            bool notReady = false;
            int index = flags::get(flags::PRESENT_DEFER)
                            ? presenter.acquireOrDefer(acquireSemaphore, mayDefer, notReady)
                            : presenter.acquire(acquireSemaphore);
            if (notReady) notReadyFrames++;
            if (index == Presenter::NOT_READY) {
                deferred = true;
                return false;
            }
            if (index >= 0) {
                imageIndex = index;
                return true;
            }
            valid = false;
        }
        return false;
    }

    bool SurfaceTarget::recreate() {
        int width = 0, height = 0;
        windowSize(window, &width, &height);
        if (width <= 0 || height <= 0) return false;
        // A surface that stopped presenting cannot be fixed by asking for another size, and every attempt below costs a
        // vkDeviceWaitIdle plus a capability query on the render thread. Make the surface again instead, and while that
        // keeps failing only try once every few frames -- the AMD report had this path retried on all 3,060 frames of a
        // run, losing the picture entirely and spending a device idle on each one.
        if (presenter.surfaceLost()) {
            if (resizeFailures != 0 && frameCounter % surfaceBackoff(resizeFailures) != 0) {
                valid = false;
                return false;
            }
            if (Renderer::rebuildSurface() && presenter.replaceSurface(Renderer::surfaceHandle())) {
                log::info("[resize] the surface was made again after %u failed rebuild(s) (%dx%d); building the "
                          "swapchain on it now", resizeFailures, width, height);
                resizeFailures = 0;
            } else {
                reportResizeFailure("the surface cannot be made again", width, height, resizeFailures);
                valid = false;
                return false;
            }
        }
        // A lost device cannot be brought back by rebuilding what it owns: everything below would fail as well, and the
        // first failure would hide the real one. Stop before touching anything and keep saying so, once in a while.
        if (deviceLost) {
            valid = false;
            // The window stays frozen from here on (nothing can be drawn into a lost device). Say so now and then, so a
            // player who reports "the picture stopped" finds the reason instead of a log that just ends.
            if (++resizeFailures % 600 == 1)
                log::error("[resize] the device is still lost (%s); the window stays frozen until the game is "
                           "restarted -- see the [device-lost] line above",
                           lost::where() && lost::where()[0] ? lost::where() : "no call reported it");
            return false;
        }
        const VkResult idle = device.waitIdle();
        if (idle != VK_SUCCESS) {
            deviceLost = true;
            valid = false;
            log::error("[resize] the device was already lost before the window was rebuilt: vkDeviceWaitIdle = %d "
                       "(requested %dx%d, the window was %ux%u at the time); nothing was destroyed, look for the "
                       "[device-lost] line above for the call that saw it first",
                       static_cast<int>(idle), width, height, presenter.width, presenter.height);
            return false;
        }
        // One line per step of a rebuild that changes the window size: the frame after a resize is where a lost device
        // first shows up, and "which of these calls lost it" cannot be answered from a single line.
        const bool resized = static_cast<u32>(width) != presenter.width ||
                             static_cast<u32>(height) != presenter.height;
        if (resized)
            log::info("[resize] rebuilding the window: %dx%d (was %ux%u, %zu images), device idle, imageIndex=%d "
                      "waited=%d deferred=%d frame=%u", width, height, presenter.width, presenter.height,
                      presenter.views.size(), imageIndex, waited ? 1 : 0, deferred ? 1 : 0, frameCounter);
        /*
         * luka: a rebuild that "succeeds" and then dies in the next vkQueueSubmit names no culprit at all -- the driver
         * reports a lost device at whatever call syncs next. So every step that destroys or creates GPU objects is
         * followed by its own wait: the step in whose bracket the wait fails is the step that lost the device.
         */
        const auto checkpoint = [&](const char *step) {
            const VkResult result = device.waitIdle();
            if (result != VK_SUCCESS) {
                log::error("[resize] the device was lost during '%s' (vkDeviceWaitIdle = %d, window %dx%d)", step,
                           static_cast<int>(result), width, height);
                if (result == VK_ERROR_DEVICE_LOST) lost::note(result, step);
                return false;
            }
            if (resized) log::info("[resize] checkpoint ok: %s", step);
            return true;
        };
        destroyResources();
        if (!checkpoint("destroyResources") ) {
            deviceLost = true;
            valid = false;
            return false;
        }
        if (!presenter.create(static_cast<u32>(width), static_cast<u32>(height), vsync)) {
            // Swapchain::create logs the exact step and the surface limits it ran into; this only says the frame is
            // skipped so the log does not end in the middle of the story. Throttled: this used to be one ERROR line per
            // frame for the whole run.
            reportResizeFailure("no window to draw into", width, height, resizeFailures);
            valid = false;
            return false;
        }
        if (!checkpoint("presenter.create (swapchain)")) {
            deviceLost = true;
            valid = false;
            return false;
        }
        if (resizeFailures != 0) {
            log::info("[resize] the window is back after %u failed rebuild(s)", resizeFailures);
            resizeFailures = 0;
        }
        log::info("Surface resized to %dx%d", width, height);
        if (resized)
            log::info("[resize] swapchain rebuilt: %ux%u, %zu images", presenter.width, presenter.height,
                      presenter.views.size());
        depth = std::make_unique<GpuImage>(device, allocator, presenter.width, presenter.height, 1, pass.depthFormat,
                                           device.depthAspect,
                                           VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT);
        if (resized) log::info("[resize] depth %ux%u ready", presenter.width, presenter.height);
        if (!checkpoint("the new depth image")) {
            deviceLost = true;
            valid = false;
            destroyResources();
            return false;
        }
        framebuffers.resize(presenter.views.size());
        for (std::size_t i = 0; i < presenter.views.size(); i++) {
            VkImageView attachments[2] = {presenter.views[i], depth->view};
            VkFramebufferCreateInfo info{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            info.renderPass = pass.compatible();
            info.attachmentCount = 2;
            info.pAttachments = attachments;
            info.width = presenter.width;
            info.height = presenter.height;
            info.layers = 1;
            const VkResult created = vkCreateFramebuffer(device.handle, &info, nullptr, &framebuffers[i]);
            if (created != VK_SUCCESS) {
                // The requested size and what the swapchain actually handed out are the two numbers a failed
                // framebuffer creation is always about, so both go in the log with the index of the image.
                log::error("[resize] vkCreateFramebuffer %zu/%zu failed: %d (window %dx%d, swapchain %ux%u, depth %p, "
                           "view %p, pass %p)", i, presenter.views.size(), static_cast<int>(created), width, height,
                           presenter.width, presenter.height, reinterpret_cast<void *>(depth->view),
                           reinterpret_cast<void *>(presenter.views[i]), reinterpret_cast<void *>(pass.compatible()));
                if (created == VK_ERROR_DEVICE_LOST) lost::note(created, "vkCreateFramebuffer (window framebuffer)");
                destroyResources();
                return false;
            }
        }
        if (resized)
            log::info("[resize] %zu framebuffers ready; the next frame acquires an image from the new window",
                      framebuffers.size());
        if (!checkpoint("the new framebuffers")) {
            deviceLost = true;
            valid = false;
            destroyResources();
            return false;
        }
        valid = true;
        return true;
    }

    bool SurfaceTarget::sizeMatches() const {
        int width = 0, height = 0;
        windowSize(window, &width, &height);
        return static_cast<u32>(width) == presenter.width && static_cast<u32>(height) == presenter.height;
    }

    void SurfaceTarget::destroyResources() {
        for (VkFramebuffer framebuffer: framebuffers) vkDestroyFramebuffer(device.handle, framebuffer, nullptr);
        framebuffers.clear();
        depth.reset();
        valid = false;
    }
} // namespace at

#pragma once

#include <vulkan/vulkan_core.h>

namespace at {
    /*
     * Where VK_ERROR_DEVICE_LOST was first seen.
     *
     * <p>A lost device makes every call after it fail, so the call that reports it is almost never the one that lost
     * it: by the time the game notices (a fence that never comes back, a swapchain that cannot be rebuilt) the first
     * failure is thousands of calls in the past, and the only thing in the log is the last, most misleading one.
     * Everything that turns a VkResult into an error hands it here first: the first sighting is logged once, with the
     * module and the call, and stays readable for the rest of the run.
     */
    namespace lost {
        // Called with a VkResult that turned out to be VK_ERROR_DEVICE_LOST. Only the first call logs.
        void note(VkResult result, const char *where);

        // Whether a device loss has been seen (the renderer uses it to stop rebuilding things on a dead device).
        [[nodiscard]] bool seen();

        // The module and call the first sighting came from, or "" before one.
        [[nodiscard]] const char *where();

        // How many VK_ERROR_DEVICE_LOST results have come through (the first is logged, the rest counted).
        [[nodiscard]] unsigned long long count();
    } // namespace lost
} // namespace at

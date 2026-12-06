#pragma once

#include <stdexcept>
#include <string>

#include <vulkan/vulkan_core.h>

#include "core/device_lost.h"

namespace at {
    class Error : public std::runtime_error {
    public:
        using std::runtime_error::runtime_error;
    };

    class VulkanError : public Error {
    public:
        VulkanError(const VkResult result, const char *action)
            : Error(std::string(action) + " failed with VkResult " + std::to_string(result)),
              result(result) {
        }

        VkResult result;
    };

    [[noreturn]] inline void fail(const std::string &message) {
        throw Error(message);
    }

    inline VkResult check(VkResult result, const char *action) {
        if (result != VK_SUCCESS) [[unlikely]] {
            // luka: a lost device is reported by whichever call happens to look at it first, which is usually long after
            // the call that lost it. Record that first sighting once, with the module and the call, before throwing.
            if (result == VK_ERROR_DEVICE_LOST) lost::note(result, action);
            throw VulkanError(result, action);
        }
        return result;
    }
} // namespace at

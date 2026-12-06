#include "core/device_lost.h"

#include "core/log.h"

#include <atomic>
#include <mutex>
#include <string>

namespace at::lost {
    namespace {
        std::atomic<bool> reported{false};
        std::atomic<unsigned long long> sightings{0};
        std::mutex lock;
        std::string firstWhere;

        // A lost device also breaks logging objects the driver hands back, so the record is a plain string filled once.
        const char *describe(VkResult result) {
            return result == VK_ERROR_DEVICE_LOST ? "VK_ERROR_DEVICE_LOST" : "another device error";
        }
    } // namespace

    void note(const VkResult result, const char *where) {
        sightings.fetch_add(1, std::memory_order_relaxed);
        bool expected = false;
        if (!reported.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) return;
        {
            std::lock_guard guard(lock);
            firstWhere = where ? where : "?";
        }
        log::error("[device-lost] first seen at: %s (%s, VkResult %d); every call after this one fails too, so this is "
                   "the call to look at, not the last one in the log",
                   where ? where : "?", describe(result), static_cast<int>(result));
    }

    bool seen() { return reported.load(std::memory_order_acquire); }

    const char *where() {
        std::lock_guard guard(lock);
        return firstWhere.c_str();
    }

    unsigned long long count() { return sightings.load(std::memory_order_relaxed); }
} // namespace at::lost

#include "alloc_tracker.hpp"

#include <cstdlib>
#include <new>

namespace auralis::feasibility {

namespace {
thread_local bool g_tracking_enabled = false;
thread_local AllocCounters g_counters{};
} // namespace

ScopedAllocTracker::ScopedAllocTracker()
    : prev_enabled_(g_tracking_enabled), prev_counters_(g_counters) {
    g_counters = AllocCounters{};
    g_tracking_enabled = true;
}

ScopedAllocTracker::~ScopedAllocTracker() {
    g_tracking_enabled = prev_enabled_;
    g_counters = prev_counters_;
}

AllocCounters ScopedAllocTracker::snapshot() const {
    return g_counters;
}

void ScopedAllocTracker::reset() {
    g_counters = AllocCounters{};
}

bool alloc_tracker_supported() {
    return true;
}

static inline void record_new(std::size_t size) noexcept {
    if (g_tracking_enabled) {
        ++g_counters.new_calls;
        g_counters.bytes_allocated += static_cast<uint64_t>(size);
    }
}

static inline void record_delete() noexcept {
    if (g_tracking_enabled) {
        ++g_counters.delete_calls;
    }
}

} // namespace auralis::feasibility

// Global operator new/delete overrides for deterministic per-thread allocation counting.
// Note: scoped strictly to the standalone feasibility test binaries.
void* operator new(std::size_t size) {
    if (size == 0) {
        size = 1;
    }
    auralis::feasibility::record_new(size);
    void* ptr = std::malloc(size);
    if (!ptr) {
        throw std::bad_alloc();
    }
    return ptr;
}

void* operator new[](std::size_t size) {
    if (size == 0) {
        size = 1;
    }
    auralis::feasibility::record_new(size);
    void* ptr = std::malloc(size);
    if (!ptr) {
        throw std::bad_alloc();
    }
    return ptr;
}

void* operator new(std::size_t size, const std::nothrow_t&) noexcept {
    if (size == 0) {
        size = 1;
    }
    auralis::feasibility::record_new(size);
    return std::malloc(size);
}

void* operator new[](std::size_t size, const std::nothrow_t&) noexcept {
    if (size == 0) {
        size = 1;
    }
    auralis::feasibility::record_new(size);
    return std::malloc(size);
}

void operator delete(void* ptr) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

void operator delete[](void* ptr) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

void operator delete(void* ptr, std::size_t) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

void operator delete[](void* ptr, std::size_t) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

void operator delete(void* ptr, const std::nothrow_t&) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

void operator delete[](void* ptr, const std::nothrow_t&) noexcept {
    if (ptr) {
        auralis::feasibility::record_delete();
        std::free(ptr);
    }
}

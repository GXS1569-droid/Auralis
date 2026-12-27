#pragma once

#include <cstddef>
#include <cstdint>

namespace auralis::feasibility {

struct AllocCounters {
    uint64_t new_calls = 0;
    uint64_t delete_calls = 0;
    uint64_t bytes_allocated = 0;
};

class ScopedAllocTracker {
public:
    ScopedAllocTracker();
    ~ScopedAllocTracker();

    ScopedAllocTracker(const ScopedAllocTracker&) = delete;
    ScopedAllocTracker& operator=(const ScopedAllocTracker&) = delete;

    AllocCounters snapshot() const;
    void reset();

private:
    bool prev_enabled_;
    AllocCounters prev_counters_;
};

// Returns true when global operator new/delete hooks are active in this binary.
bool alloc_tracker_supported();

} // namespace auralis::feasibility

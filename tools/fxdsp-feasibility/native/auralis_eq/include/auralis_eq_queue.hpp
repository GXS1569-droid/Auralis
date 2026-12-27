#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <type_traits>

#include "auralis_eq_types.hpp"

namespace auralis::eq {

// Wait-free, lock-free Single-Producer Single-Consumer (SPSC) bounded ring buffer
// for ordered control commands (ResetBand, ResetAll, SetMasterBypass, SetTransitionFrames).
//
// Ownership contract:
// - Producer (control/UI thread) exclusively owns write_idx_ and calls try_push().
// - Consumer (audio thread) exclusively owns read_idx_ and calls try_pop().
// - Capacity must be a power of two; usable slots = Capacity - 1.
// - Overflow policy: non-blocking drop-newest; try_push() returns false and
//   increments atomic overflow_count_. Audio thread never blocks or waits.
template <typename T, std::size_t Capacity>
class SpscRingBuffer {
    static_assert(Capacity >= 2 && (Capacity & (Capacity - 1)) == 0,
                  "SpscRingBuffer Capacity must be a power of two >= 2");
    static_assert(std::is_trivially_copyable_v<T>,
                  "SpscRingBuffer payload must be trivially copyable");
    static_assert(std::atomic<std::size_t>::is_always_lock_free,
                  "std::atomic<size_t> must be lock-free on target platform");

public:
    static constexpr std::size_t kUsableCapacity = Capacity - 1;

    bool try_push(const T& item) noexcept {
        const std::size_t w = write_idx_.load(std::memory_order_relaxed);
        const std::size_t next_w = (w + 1) & kMask;
        const std::size_t r = read_idx_.load(std::memory_order_acquire);
        if (next_w == r) {
            overflow_count_.fetch_add(1, std::memory_order_relaxed);
            return false;
        }
        storage_[w] = item;
        write_idx_.store(next_w, std::memory_order_release);
        return true;
    }

    bool try_pop(T& out) noexcept {
        const std::size_t r = read_idx_.load(std::memory_order_relaxed);
        const std::size_t w = write_idx_.load(std::memory_order_acquire);
        if (r == w) {
            return false;
        }
        out = storage_[r];
        read_idx_.store((r + 1) & kMask, std::memory_order_release);
        return true;
    }

    std::uint64_t overflow_count() const noexcept {
        return overflow_count_.load(std::memory_order_relaxed);
    }

    void clear_overflow_count() noexcept {
        overflow_count_.store(0, std::memory_order_relaxed);
    }

private:
    static constexpr std::size_t kMask = Capacity - 1;

    alignas(64) std::array<T, Capacity> storage_{};
    alignas(64) std::atomic<std::size_t> write_idx_{0};
    alignas(64) std::atomic<std::size_t> read_idx_{0};
    std::atomic<std::uint64_t> overflow_count_{0};
};

// Wait-free, lock-free 3-slot (triple-buffered) per-band parameter mailbox.
//
// Why triple-buffer instead of seqlock or atomic pointer:
// - Unlike a seqlock, consumer never reads memory concurrently with a writer,
//   eliminating all C++20 data-race UB under ThreadSanitizer.
// - Unlike std::atomic<T*>, no object allocation, destruction, or reclamation
//   is needed; all 3 slots are preallocated inline.
//
// Coalescing behavior:
// - Producer can publish arbitrarily many updates before the audio thread consumes
//   once; intermediate snapshots are overwritten in place and the latest valid
//   snapshot always wins with zero queue overflow.
//
// Ownership contract (encoded in shared_state_ = (slot_idx << 1) | dirty):
// - Producer exclusively owns producer_slot_ (initially 0).
// - Shared slot initially 1 (dirty = 0).
// - Consumer exclusively owns consumer_slot_ (initially 2).
class BandTripleBuffer {
    static_assert(std::is_trivially_copyable_v<BandSnapshot>,
                  "BandSnapshot must be trivially copyable");
    static_assert(std::atomic<std::uint8_t>::is_always_lock_free,
                  "std::atomic<uint8_t> must be lock-free on target platform");

public:
    BandTripleBuffer() = default;

    // Control thread only (single producer). Never blocks.
    void publish(const BandSnapshot& snapshot) noexcept {
        slots_[producer_slot_] = snapshot;
        const std::uint8_t publish_val =
            static_cast<std::uint8_t>((producer_slot_ << 1) | 1u);
        const std::uint8_t prev =
            shared_state_.exchange(publish_val, std::memory_order_acq_rel);
        producer_slot_ = static_cast<std::uint8_t>((prev >> 1) & 0x03u);
    }

    // Audio thread only (single consumer). Never blocks.
    // Returns true iff a new snapshot was swapped into consumer_slot_.
    bool consume(BandSnapshot& out) noexcept {
        const std::uint8_t cur = shared_state_.load(std::memory_order_acquire);
        if ((cur & 1u) == 0u) {
            return false;
        }
        const std::uint8_t swap_val =
            static_cast<std::uint8_t>((consumer_slot_ << 1) | 0u);
        const std::uint8_t prev =
            shared_state_.exchange(swap_val, std::memory_order_acq_rel);
        consumer_slot_ = static_cast<std::uint8_t>((prev >> 1) & 0x03u);
        out = slots_[consumer_slot_];
        return true;
    }

private:
    std::array<BandSnapshot, 3> slots_{};
    alignas(64) std::atomic<std::uint8_t> shared_state_{static_cast<std::uint8_t>(1u << 1)};
    // Exclusively owned by the single producer thread.
    std::uint8_t producer_slot_ = 0;
    // Exclusively owned by the single consumer (audio) thread.
    std::uint8_t consumer_slot_ = 2;
};

} // namespace auralis::eq

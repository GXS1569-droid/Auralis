#include "alloc_tracker.hpp"
#include "stage3a_playback_core.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <limits>
#include <memory>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

using namespace auralis::stage3a;
using auralis::eq::FilterType;
using auralis::eq::OutputProtectionMode;
using auralis::eq::ValidationError;
using auralis::feasibility::ScopedAllocTracker;

constexpr double kPi = 3.1415926535897932384626433832795;

struct TestResult {
    std::string category;
    std::string name;
    bool passed = false;
    std::string detail;
};

struct Suite {
    std::vector<TestResult> results;
    int passed = 0;
    int failed = 0;
    bool tsan_enabled = false;
};

void record(Suite& s, const std::string& cat, const std::string& name,
            bool ok, const std::string& detail) {
    s.results.push_back(TestResult{cat, name, ok, detail});
    if (ok) {
        ++s.passed;
    } else {
        ++s.failed;
    }
}

bool approx(double a, double b, double tol) {
    return std::isfinite(a) && std::isfinite(b) && std::fabs(a - b) <= tol;
}

std::string fmt(double v, int p = 4) {
    std::ostringstream os;
    os << std::fixed << std::setprecision(p) << v;
    return os.str();
}

std::vector<std::uint8_t> encode_pcm16_stereo(const std::vector<float>& stereo) {
    std::vector<std::uint8_t> bytes(stereo.size() * 2);
    for (std::size_t i = 0; i < stereo.size(); ++i) {
        double clamped = std::clamp(static_cast<double>(stereo[i]), -1.0, 32767.0 / 32768.0);
        auto v = static_cast<std::int16_t>(std::llround(clamped * 32768.0));
        auto u = static_cast<std::uint16_t>(v);
        bytes[i * 2] = static_cast<std::uint8_t>(u & 0xFF);
        bytes[i * 2 + 1] = static_cast<std::uint8_t>((u >> 8) & 0xFF);
    }
    return bytes;
}

void run_pcm_conversion_tests(Suite& s) {
    // 1. PCM_8BIT unsigned [0, 128, 255]
    {
        const std::array<std::uint8_t, 4> src = {0, 128, 255, 64}; // 2 stereo frames
        std::array<float, 4> dst{};
        std::uint64_t san = 0;
        bool err = false;
        std::size_t n = convert_pcm_to_stereo_float(
            src.data(), src.size(), PcmEncoding::Pcm8Bit, 2, dst.data(), 2, san, err);
        bool ok = !err && san == 0 && n == 2 &&
                  approx(dst[0], -1.0, 1e-4) &&
                  approx(dst[1], 0.0, 1e-4) &&
                  approx(dst[2], 127.0 / 128.0, 1e-4) &&
                  approx(dst[3], -0.5, 1e-4);
        record(s, "pcm", "PCM_8BIT stereo conversion", ok,
               "frames=" + std::to_string(n) + " out=[" + fmt(dst[0], 3) + "," + fmt(dst[1], 3) + "]");
    }

    // 2. PCM_16BIT signed LE stereo + mono->dual-mono
    {
        const std::array<std::int16_t, 4> raw = {-32768, 0, 16384, 32767};
        std::array<std::uint8_t, 8> bytes{};
        std::memcpy(bytes.data(), raw.data(), sizeof(raw));
        std::array<float, 4> dst{};
        std::uint64_t san = 0;
        bool err = false;
        std::size_t n = convert_pcm_to_stereo_float(
            bytes.data(), bytes.size(), PcmEncoding::Pcm16Bit, 2, dst.data(), 2, san, err);
        bool st_ok = !err && n == 2 &&
                     approx(dst[0], -1.0, 1e-5) && approx(dst[1], 0.0, 1e-5) &&
                     approx(dst[2], 0.5, 1e-5) && approx(dst[3], 32767.0 / 32768.0, 1e-5);

        std::array<float, 8> mono_dst{};
        std::size_t mn = convert_pcm_to_stereo_float(
            bytes.data(), bytes.size(), PcmEncoding::Pcm16Bit, 1, mono_dst.data(), 4, san, err);
        bool mono_ok = !err && mn == 4 &&
                       mono_dst[0] == mono_dst[1] && approx(mono_dst[0], -1.0, 1e-5) &&
                       mono_dst[4] == mono_dst[5] && approx(mono_dst[4], 0.5, 1e-5);
        record(s, "pcm", "PCM_16BIT stereo & mono->dual-mono", st_ok && mono_ok,
               "stereo_frames=" + std::to_string(n) + " mono_frames=" + std::to_string(mn));
    }

    // 3. PCM_24BIT_PACKED signed LE
    {
        // -8388608 (0x800000), 0 (0x000000), +4194304 (0x400000), -1 (0xFFFFFF)
        const std::array<std::uint8_t, 12> src = {
            0x00, 0x00, 0x80,
            0x00, 0x00, 0x00,
            0x00, 0x00, 0x40,
            0xFF, 0xFF, 0xFF,
        };
        std::array<float, 4> dst{};
        std::uint64_t san = 0;
        bool err = false;
        std::size_t n = convert_pcm_to_stereo_float(
            src.data(), src.size(), PcmEncoding::Pcm24BitPacked, 2, dst.data(), 2, san, err);
        bool ok = !err && n == 2 &&
                  approx(dst[0], -1.0, 1e-6) && approx(dst[1], 0.0, 1e-6) &&
                  approx(dst[2], 0.5, 1e-6) && approx(dst[3], -1.0 / 8388608.0, 1e-6);
        record(s, "pcm", "PCM_24BIT_PACKED sign-extension", ok,
               "frames=" + std::to_string(n) + " vals=[" + fmt(dst[0], 3) + "," + fmt(dst[2], 3) + "]");
    }

    // 4. PCM_32BIT signed LE
    {
        const std::array<std::int32_t, 2> raw = {-2147483647 - 1, 1073741824};
        std::array<std::uint8_t, 8> bytes{};
        std::memcpy(bytes.data(), raw.data(), sizeof(raw));
        std::array<float, 2> dst{};
        std::uint64_t san = 0;
        bool err = false;
        std::size_t n = convert_pcm_to_stereo_float(
            bytes.data(), bytes.size(), PcmEncoding::Pcm32Bit, 2, dst.data(), 1, san, err);
        bool ok = !err && n == 1 && approx(dst[0], -1.0, 1e-6) && approx(dst[1], 0.5, 1e-6);
        record(s, "pcm", "PCM_32BIT stereo conversion", ok,
               "frames=" + std::to_string(n) + " vals=[" + fmt(dst[0], 3) + "," + fmt(dst[1], 3) + "]");
    }

    // 5. PCM_FLOAT fast-path & non-finite sanitization
    {
        const std::array<float, 4> raw = {
            0.25f, std::numeric_limits<float>::quiet_NaN(),
            std::numeric_limits<float>::infinity(), -0.75f
        };
        std::array<std::uint8_t, 16> bytes{};
        std::memcpy(bytes.data(), raw.data(), sizeof(raw));
        std::array<float, 4> dst{};
        std::uint64_t san = 0;
        bool err = false;
        std::size_t n = convert_pcm_to_stereo_float(
            bytes.data(), bytes.size(), PcmEncoding::PcmFloat, 2, dst.data(), 2, san, err);
        bool ok = !err && n == 2 && san == 2 &&
                  dst[0] == 0.25f && dst[1] == 0.0f && dst[2] == 0.0f && dst[3] == -0.75f;
        record(s, "pcm", "PCM_FLOAT copy & NaN/Inf sanitization", ok,
               "frames=" + std::to_string(n) + " sanitized=" + std::to_string(san));
    }

    // 6. Invalid channels, encoding, truncated/misaligned byte sizes
    {
        const std::array<std::uint8_t, 7> odd = {0, 0, 0, 0, 0, 0, 0};
        std::array<float, 8> dst{};
        std::uint64_t san = 0;
        bool err_ch3 = false, err_ch0 = false, err_enc = false, err_trunc = false, err_odd = false;
        std::size_t r1 = convert_pcm_to_stereo_float(odd.data(), 4, PcmEncoding::Pcm16Bit, 3, dst.data(), 4, san, err_ch3);
        std::size_t r2 = convert_pcm_to_stereo_float(odd.data(), 4, PcmEncoding::Pcm16Bit, 0, dst.data(), 4, san, err_ch0);
        std::size_t r3 = convert_pcm_to_stereo_float(odd.data(), 4, PcmEncoding::Invalid, 2, dst.data(), 4, san, err_enc);
        std::size_t r4 = convert_pcm_to_stereo_float(odd.data(), 2, PcmEncoding::Pcm16Bit, 2, dst.data(), 4, san, err_trunc);
        std::size_t r5 = convert_pcm_to_stereo_float(odd.data(), 7, PcmEncoding::Pcm16Bit, 2, dst.data(), 4, san, err_odd);
        bool ok = r1 == 0 && err_ch3 && r2 == 0 && err_ch0 && r3 == 0 && err_enc &&
                  r4 == 0 && err_trunc && r5 == 1 && err_odd;
        record(s, "pcm", "Unsupported channels, encoding & misaligned buffer", ok,
               "ch3=" + std::to_string(err_ch3) + " odd_frames=" + std::to_string(r5));
    }
}

void run_ring_buffer_tests(Suite& s) {
    StereoFloatRingBuffer ring;
    bool bad_alloc = !ring.allocate(100) && !ring.allocate(16);
    bool alloc_ok = ring.allocate(256);

    // Empty read -> underrun + exact zeroes
    std::vector<float> out(64 * 2, 0.99f);
    std::size_t r0 = ring.read(out.data(), 64);
    bool all_zero = std::all_of(out.begin(), out.end(), [](float v) { return v == 0.0f; });

    // Overrun write (write 300 into 256 capacity)
    std::vector<float> in(300 * 2, 0.0f);
    for (std::size_t i = 0; i < 300; ++i) {
        in[i * 2] = static_cast<float>(i);
        in[i * 2 + 1] = -static_cast<float>(i);
    }
    std::size_t w1 = ring.write(in.data(), 300);

    // Read 200 (partial), then write 180 to force wrap-around across boundary
    std::vector<float> part(200 * 2, 0.0f);
    std::size_t r1 = ring.read(part.data(), 200);
    bool seq_ok = true;
    for (std::size_t i = 0; i < 200; ++i) {
        if (part[i * 2] != static_cast<float>(i) || part[i * 2 + 1] != -static_cast<float>(i)) {
            seq_ok = false;
        }
    }
    std::size_t w2 = ring.write(in.data(), 180);
    std::vector<float> tail(236 * 2, 0.0f);
    std::size_t r2 = ring.read(tail.data(), 236);
    // First 56 frames are 200..255; next 180 frames are 0..179.
    for (std::size_t i = 0; i < 56; ++i) {
        if (tail[i * 2] != static_cast<float>(200 + i)) seq_ok = false;
    }
    for (std::size_t i = 0; i < 180; ++i) {
        if (tail[(56 + i) * 2] != static_cast<float>(i)) seq_ok = false;
    }

    bool ok = bad_alloc && alloc_ok && r0 == 0 && all_zero &&
              w1 == 256 && r1 == 200 && w2 == 180 && r2 == 236 &&
              seq_ok && ring.overrun_count() == 1 && ring.overrun_frames() == 44 &&
              ring.underrun_count() == 1 && ring.underrun_frames() == 64;
    record(s, "ring", "Underrun zero-fill, overrun drop & wrap-around", ok,
           "overruns=" + std::to_string(ring.overrun_count()) +
               " underruns=" + std::to_string(ring.underrun_count()) +
               " hi=" + std::to_string(ring.high_water_frames()));
}

void run_bypass_and_eq_tests(Suite& s) {
    // 1. TRUE BYPASS: bit-exact output even with extreme +18 dB bands configured.
    {
        auto p = std::make_unique<Stage3aPlaybackProcessor>(4096);
        p->configure(48000, 2, PcmEncoding::PcmFloat);
        p->set_band_params(0, FilterType::PeakingEq, 1000.0, 1.5, 18.0, true);
        p->set_preamp_gain_db(-12.0);
        p->set_eq_enabled(false); // TRUE BYPASS

        std::vector<float> src(512 * 2);
        for (std::size_t i = 0; i < 512; ++i) {
            src[i * 2] = static_cast<float>(0.35 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(i) / 48000.0));
            src[i * 2 + 1] = static_cast<float>(0.25 * std::cos(2.0 * kPi * 500.0 * static_cast<double>(i) / 48000.0));
        }
        p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(src.data()),
                            src.size() * sizeof(float), PcmEncoding::PcmFloat, 2);
        std::vector<float> out(512 * 2, 0.0f);
        p->render_stereo_float(out.data(), 512);
        const bool bit_exact = (std::memcmp(src.data(), out.data(), src.size() * sizeof(float)) == 0);
        const auto d = p->get_diagnostics();
        record(s, "bypass", "True bypass is bit-exact & skips DSP completely",
               bit_exact && d.frames_eq_processed == 0 && d.frames_bypassed == 512,
               "bit_exact=" + std::string(bit_exact ? "1" : "0") +
                   " eq_frames=" + std::to_string(d.frames_eq_processed) +
                   " bypass_frames=" + std::to_string(d.frames_bypassed));
    }

    // 2. EQ ENABLED: +6 dB @ 1 kHz PeakingEq boosts output accurately, then -12 dB preamp attenuates.
    {
        auto p = std::make_unique<Stage3aPlaybackProcessor>(8192);
        p->configure(48000, 2, PcmEncoding::Pcm16Bit);
        auto err = p->set_band_params(0, FilterType::PeakingEq, 1000.0, 1.4142, 6.0, true);
        p->set_eq_enabled(true);

        constexpr std::size_t blk = 256;
        constexpr std::size_t total_blocks = 24;
        std::vector<float> in(blk * 2);
        std::vector<float> out(blk * 2);
        double sum_in = 0.0, sum_out = 0.0;
        for (std::size_t b = 0; b < total_blocks; ++b) {
            for (std::size_t i = 0; i < blk; ++i) {
                float val = static_cast<float>(0.10 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(b * blk + i) / 48000.0));
                in[i * 2] = val;
                in[i * 2 + 1] = val;
            }
            auto pcm16 = encode_pcm16_stereo(in);
            p->push_encoded_pcm(pcm16.data(), pcm16.size(), PcmEncoding::Pcm16Bit, 2);
            p->render_stereo_float(out.data(), blk);
            if (b >= 16) {
                for (std::size_t i = 0; i < blk; ++i) {
                    sum_in += static_cast<double>(in[i * 2]) * in[i * 2];
                    sum_out += static_cast<double>(out[i * 2]) * out[i * 2];
                }
            }
        }
        const double gain_db = 20.0 * std::log10(std::sqrt(sum_out / sum_in));

        // Now apply -12 dB preamp live -> expect net ~ -6 dB.
        bool preamp_ok = p->set_preamp_gain_db(-12.0);
        double sum_in2 = 0.0, sum_out2 = 0.0;
        for (std::size_t b = 0; b < 24; ++b) {
            for (std::size_t i = 0; i < blk; ++i) {
                float val = static_cast<float>(0.10 * std::sin(2.0 * kPi * 1000.0 * static_cast<double>(b * blk + i) / 48000.0));
                in[i * 2] = val;
                in[i * 2 + 1] = val;
            }
            auto pcm16 = encode_pcm16_stereo(in);
            p->push_encoded_pcm(pcm16.data(), pcm16.size(), PcmEncoding::Pcm16Bit, 2);
            p->render_stereo_float(out.data(), blk);
            if (b >= 16) {
                for (std::size_t i = 0; i < blk; ++i) {
                    sum_in2 += static_cast<double>(in[i * 2]) * in[i * 2];
                    sum_out2 += static_cast<double>(out[i * 2]) * out[i * 2];
                }
            }
        }
        const double net_db = 20.0 * std::log10(std::sqrt(sum_out2 / sum_in2));
        const auto d = p->get_diagnostics();
        record(s, "eq", "Live EQ +6dB boost & -12dB preamp update",
               err == ValidationError::None && preamp_ok &&
                   approx(gain_db, 6.0, 0.35) && approx(net_db, -6.0, 0.35) &&
                   d.frames_eq_processed == 48 * blk,
               "boost=" + fmt(gain_db, 2) + "dB net_with_preamp=" + fmt(net_db, 2) + "dB");
    }

    // 3. Bypass -> enable clears stale IIR delay ring (no pop from prior signal)
    {
        auto p = std::make_unique<Stage3aPlaybackProcessor>(4096);
        p->configure(48000, 2, PcmEncoding::PcmFloat);
        p->set_band_params(0, FilterType::PeakingEq, 1000.0, 10.0, 18.0, true);
        p->set_eq_enabled(true);
        std::vector<float> hot(256 * 2, 0.5f);
        std::vector<float> out(256 * 2, 0.0f);
        p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(hot.data()),
                            hot.size() * sizeof(float), PcmEncoding::PcmFloat, 2);
        p->render_stereo_float(out.data(), 256);

        // Toggle bypass on silence, then re-enable on silence -> must output exact 0.0.
        std::vector<float> sil(256 * 2, 0.0f);
        p->set_eq_enabled(false);
        p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(sil.data()),
                            sil.size() * sizeof(float), PcmEncoding::PcmFloat, 2);
        p->render_stereo_float(out.data(), 256);
        p->set_eq_enabled(true);
        p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(sil.data()),
                            sil.size() * sizeof(float), PcmEncoding::PcmFloat, 2);
        p->render_stereo_float(out.data(), 256);
        double max_tail = 0.0;
        for (float v : out) max_tail = std::max(max_tail, std::fabs(static_cast<double>(v)));
        record(s, "eq", "Bypass->Enable clears stale delay state", max_tail == 0.0,
               "max|silence_tail|=" + fmt(max_tail, 6));
    }
}

void run_lifecycle_alloc_and_error_tests(Suite& s) {
    // 1. Invalid configuration & unconfigured calls fail safely.
    {
        auto p = std::make_unique<Stage3aPlaybackProcessor>(4096);
        std::array<float, 64 * 2> buf{};
        bool push_before = (p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(buf.data()),
                                                buf.size() * sizeof(float), PcmEncoding::PcmFloat, 2) == 0);
        bool bad_sr = (p->configure(4000, 2, PcmEncoding::Pcm16Bit) == ConfigError::InvalidSampleRate);
        bool bad_ch = (p->configure(48000, 6, PcmEncoding::Pcm16Bit) == ConfigError::UnsupportedChannels);
        bool bad_enc = (p->configure(48000, 2, PcmEncoding::Invalid) == ConfigError::UnsupportedEncoding);
        bool bad_band = (p->set_band_params(99, FilterType::PeakingEq, 1000.0, 1.0, 3.0, true) != ValidationError::None);
        bool bad_freq = (p->configure(48000, 2, PcmEncoding::Pcm16Bit) == ConfigError::Ok) &&
                        (p->set_band_params(0, FilterType::PeakingEq, 30000.0, 1.0, 3.0, true) != ValidationError::None);
        bool bad_preamp = !p->set_preamp_gain_db(std::numeric_limits<double>::quiet_NaN()) &&
                          !p->set_preamp_gain_db(50.0);
        record(s, "errors", "Invalid config, unconfigured push & bad params rejected",
               push_before && bad_sr && bad_ch && bad_enc && bad_band && bad_freq && bad_preamp,
               "all 7 invalid paths safely rejected");
    }

    // 2. Repeated playback sessions across 44.1 / 48 / 96 / 192 kHz + zero-alloc check.
    {
        auto p = std::make_unique<Stage3aPlaybackProcessor>(8192);
        const std::array<int, 4> rates = {44100, 48000, 96000, 192000};
        std::vector<float> in(256 * 2, 0.2f);
        std::vector<float> out(256 * 2, 0.0f);
        bool all_ok = true;
        std::uint64_t total_new = 0, total_del = 0;

        for (int sr : rates) {
            if (p->configure(sr, 2, PcmEncoding::PcmFloat) != ConfigError::Ok) {
                all_ok = false;
                continue;
            }
            p->reset_diagnostics();
            p->set_eq_enabled(true);
            p->set_band_params(0, FilterType::LowShelf, 120.0, 0.707, 4.0, true);
            {
                ScopedAllocTracker tr;
                for (int b = 0; b < 16; ++b) {
                    p->push_encoded_pcm(reinterpret_cast<const std::uint8_t*>(in.data()),
                                        in.size() * sizeof(float), PcmEncoding::PcmFloat, 2);
                    p->render_stereo_float(out.data(), 256);
                }
                auto c = tr.snapshot();
                total_new += c.new_calls;
                total_del += c.delete_calls;
            }
            const auto d = p->get_diagnostics();
            if (d.frames_rendered != 16 * 256 || d.sample_rate_hz != sr) {
                all_ok = false;
            }
            p->reset_buffers();
            if (p->buffered_frames() != 0) {
                all_ok = false;
            }
        }
        record(s, "lifecycle", "Repeated sessions (44.1/48/96/192 kHz) & zero RT alloc",
               all_ok && total_new == 0 && total_del == 0,
               "new=" + std::to_string(total_new) + " delete=" + std::to_string(total_del));
    }
}

void run_concurrent_tsan_stress(Suite& s) {
    auto p = std::make_unique<Stage3aPlaybackProcessor>(8192);
    p->configure(48000, 2, PcmEncoding::Pcm16Bit);

    std::atomic<bool> stop{false};
    std::atomic<std::uint64_t> bad_samples{0};
    std::atomic<std::uint64_t> diag_reads{0};

    // Thread 1: Decoder producer thread (PCM_16BIT -> ring buffer)
    std::thread decoder([&]() {
        std::vector<float> fbuf(256 * 2);
        for (std::size_t i = 0; i < 256; ++i) {
            float v = static_cast<float>(0.3 * std::sin(2.0 * kPi * 440.0 * static_cast<double>(i) / 48000.0));
            fbuf[i * 2] = v;
            fbuf[i * 2 + 1] = -v;
        }
        auto pcm = encode_pcm16_stereo(fbuf);
        while (!stop.load(std::memory_order_relaxed)) {
            if (p->capacity_frames() - p->buffered_frames() >= 256) {
                p->push_encoded_pcm(pcm.data(), pcm.size(), PcmEncoding::Pcm16Bit, 2);
            } else {
                std::this_thread::yield();
            }
        }
    });

    // Thread 2: UI control + diagnostics polling thread
    std::thread control([&]() {
        std::uint64_t iter = 0;
        while (!stop.load(std::memory_order_relaxed)) {
            if (iter % 4 == 0) {
                p->set_eq_enabled((iter / 4) % 2 == 0);
            }
            p->set_band_params(
                iter % 5, FilterType::PeakingEq,
                100.0 + static_cast<double>((iter * 97) % 12000),
                1.2, -12.0 + static_cast<double>((iter * 13) % 24), true);
            if (iter % 16 == 0) {
                p->set_preamp_gain_db(-6.0 + static_cast<double>(iter % 9));
            }
            if (iter % 8 == 0) {
                std::string j = p->get_diagnostics_json();
                if (!j.empty()) {
                    diag_reads.fetch_add(1, std::memory_order_relaxed);
                }
            }
            ++iter;
        }
    });

    // Thread 3 (main): Audio render thread
    std::vector<float> out(256 * 2, 0.0f);
    for (int blk = 0; blk < 600; ++blk) {
        p->render_stereo_float(out.data(), 256);
        for (float v : out) {
            if (!std::isfinite(v) || std::fabs(v) > 1.0001f) {
                bad_samples.fetch_add(1, std::memory_order_relaxed);
            }
        }
    }
    stop.store(true, std::memory_order_relaxed);
    decoder.join();
    control.join();

    const auto d = p->get_diagnostics();
    bool ok = bad_samples.load() == 0 && d.frames_rendered == 600 * 256 &&
              d.non_finite_outputs_guarded == 0 && diag_reads.load() > 0;
    record(s, "concurrency", "3-thread stress (decoder + render + control/diag)", ok,
           "rendered=" + std::to_string(d.frames_rendered) +
               " eq=" + std::to_string(d.frames_eq_processed) +
               " bypass=" + std::to_string(d.frames_bypassed) +
               " diag_reads=" + std::to_string(diag_reads.load()) +
               " bad=" + std::to_string(bad_samples.load()));
}

void write_json(const std::string& path, const Suite& s) {
    std::ofstream out(path);
    out << "{\n"
        << "  \"overall_pass\": " << (s.failed == 0 ? "true" : "false") << ",\n"
        << "  \"tsan_enabled\": " << (s.tsan_enabled ? "true" : "false") << ",\n"
        << "  \"passed\": " << s.passed << ",\n"
        << "  \"failed\": " << s.failed << ",\n"
        << "  \"tests\": [\n";
    for (std::size_t i = 0; i < s.results.size(); ++i) {
        const auto& r = s.results[i];
        out << "    {\"category\": \"" << r.category << "\", \"name\": \"" << r.name
            << "\", \"passed\": " << (r.passed ? "true" : "false")
            << ", \"detail\": \"" << r.detail << "\"}"
            << (i + 1 < s.results.size() ? "," : "") << "\n";
    }
    out << "  ]\n}\n";
}

} // namespace

int main(int argc, char** argv) {
    std::string json_path;
    for (int i = 1; i < argc; ++i) {
        if (std::string(argv[i]) == "--json" && i + 1 < argc) {
            json_path = argv[++i];
        }
    }

    Suite s;
#if defined(__SANITIZE_THREAD__)
    s.tsan_enabled = true;
#elif defined(__has_feature)
#if __has_feature(thread_sanitizer)
    s.tsan_enabled = true;
#endif
#endif

    std::cout << "=== AURALIS Stage 3A Playback Core Tests ===\n";
    std::cout << "TSAN: " << (s.tsan_enabled ? "ENABLED" : "OFF") << "\n";

    run_pcm_conversion_tests(s);
    run_ring_buffer_tests(s);
    run_bypass_and_eq_tests(s);
    run_lifecycle_alloc_and_error_tests(s);
    run_concurrent_tsan_stress(s);

    for (const auto& r : s.results) {
        std::cout << "[" << (r.passed ? "PASS" : "FAIL") << "] " << r.category
                  << " :: " << r.name << " — " << r.detail << "\n";
    }
    std::cout << "\n--- Summary: " << s.passed << "/" << (s.passed + s.failed)
              << " checks passed (" << s.failed << " failed) ---\n";

    if (!json_path.empty()) {
        write_json(json_path, s);
    }
    return (s.failed == 0) ? 0 : 1;
}

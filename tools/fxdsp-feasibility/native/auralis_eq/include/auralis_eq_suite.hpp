#pragma once

#include <string>

namespace auralis::eq {

// Runs the self-contained Stage 2 / Stage 2.1 AURALIS-owned EQ engine suite
// (no FXDSP dependency, safe to link directly into Android libfxdsp_feasibility.so).
// Returns a JSON report string suitable for display in MainActivity or CLI capture.
std::string run_stage2_suite_json(int sample_rate, int bench_iterations);

} // namespace auralis::eq

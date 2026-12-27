#include "fxdsp_harness.hpp"

#include <cstdlib>
#include <fstream>
#include <iostream>
#include <string>

int main(int argc, char** argv) {
    int sample_rate = 48000;
    int iterations = 250;
    std::string json_path;
    std::string md_path;
    bool strict = false;

    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if (arg == "--sample-rate" && i + 1 < argc) {
            sample_rate = std::atoi(argv[++i]);
        } else if (arg == "--iterations" && i + 1 < argc) {
            iterations = std::atoi(argv[++i]);
        } else if (arg == "--json" && i + 1 < argc) {
            json_path = argv[++i];
        } else if (arg == "--md" && i + 1 < argc) {
            md_path = argv[++i];
        } else if (arg == "--strict") {
            strict = true;
        }
    }

    auto report = auralis::feasibility::run_full_suite(sample_rate, iterations);
    std::cout << auralis::feasibility::format_report_text(report);

    if (!json_path.empty()) {
        std::ofstream jf(json_path);
        if (!jf) {
            std::cerr << "ERROR: Unable to write JSON report to " << json_path << "\n";
            return 2;
        }
        jf << auralis::feasibility::format_report_json(report);
    }

    if (!md_path.empty()) {
        std::ofstream mf(md_path);
        if (!mf) {
            std::cerr << "ERROR: Unable to write Markdown report to " << md_path << "\n";
            return 2;
        }
        mf << auralis::feasibility::format_report_markdown(report);
    }

    if (strict && !report.overall_pass) {
        return 1;
    }
    return report.overall_pass ? 0 : 1;
}

#include "analysis.hpp"
#include "codegen.hpp"
#include "eerecomp_gen.hpp"
#include "elf.hpp"
#include "snr2.hpp"
#include "xff2.hpp"

#include "ps2/os.hpp"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <map>
#include <set>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <shellapi.h>
#endif

using namespace recomp;

namespace {

int usage() {
    std::fprintf(stderr, "usage: eerecomp <elf> [--entries file] [--modules dir] [--overlays dir] [--probes file] [--toggles file] [--out dir] [--entries-out file] [--stats]\n");
    std::fprintf(stderr, "       eerecomp --live-image <captured.bin> --base <hex> --stamp <hex> --out <dir> [--entry <hex>]... [--expect-name <base_crc>] [--dense-checks]\n");
    return 2;
}

}

int main(int argc, char **argv) {
#ifdef _WIN32
    // argv is in the ANSI code page and loses every character outside it: take the UTF-16 command line and use it as UTF-8
    std::vector<std::string> utf8_args;
    std::vector<char *> utf8_argv;
    int wide_argc = 0;
    if (wchar_t **wide = CommandLineToArgvW(GetCommandLineW(), &wide_argc)) {
        for (int i = 0; i < wide_argc; ++i) utf8_args.push_back(ps2::os::utf8(wide[i]));
        LocalFree(wide);
        for (std::string &a : utf8_args) utf8_argv.push_back(a.data());
        utf8_argv.push_back(nullptr);
        argc = wide_argc;
        argv = utf8_argv.data();
    }
#endif
    if (argc < 2) return usage();
    if (std::strcmp(argv[1], "--live-image") == 0) {
        if (argc < 3) return usage();
        std::string image_path = argv[2], out_dir, expected_name;
        std::uint32_t base = 0;
        std::uint64_t stamp = 0;
        bool have_base = false, have_stamp = false, dense_checks = false;
        std::vector<std::uint32_t> entries;
        try {
            for (int i = 3; i < argc; ++i) {
                const std::string arg = argv[i];
                if (arg == "--base" && i + 1 < argc) {
                    const unsigned long long value = std::stoull(argv[++i], nullptr, 16);
                    if (value > UINT32_MAX) return usage();
                    base = static_cast<std::uint32_t>(value);
                    have_base = true;
                } else if (arg == "--stamp" && i + 1 < argc) {
                    stamp = std::stoull(argv[++i], nullptr, 16);
                    have_stamp = true;
                } else if (arg == "--out" && i + 1 < argc) out_dir = argv[++i];
                else if (arg == "--expect-name" && i + 1 < argc) expected_name = argv[++i];
                else if (arg == "--entry" && i + 1 < argc) {
                    const unsigned long long value = std::stoull(argv[++i], nullptr, 16);
                    if (value > UINT32_MAX) return usage();
                    entries.push_back(static_cast<std::uint32_t>(value));
                } else if (arg == "--dense-checks") dense_checks = true;
                else return usage();
            }
            if (image_path.empty() || out_dir.empty() || !have_base || !have_stamp || !stamp) return usage();
            std::ifstream input(ps2::os::path(image_path), std::ios::binary);
            if (!input) throw std::runtime_error("cannot open captured image");
            std::vector<std::uint8_t> bytes((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
            if (bytes.size() > UINT32_MAX - base) throw std::runtime_error("image exceeds 32-bit address space");
            const std::string name = window_name(base, bytes.data(), bytes.size());
            if (!expected_name.empty() && expected_name != name) throw std::runtime_error("image content does not match expected window name");
            std::filesystem::create_directories(ps2::os::path(out_dir));
            LiveRequest request;
            request.base = base;
            request.image = std::move(bytes);
            request.name = name;
            request.prefix = "m_" + name + "_offline_";
            request.entries = std::move(entries);
            request.stamp = stamp;
            request.sparse_checks = !dense_checks;
            const LiveResult result = generate_live(request, ps2::os::path(out_dir));
            std::printf("live-image %s base=0x%08X bytes=%zu sparse=%d ok=%d code=%zu units=%zu accepted=%zu rejected=%zu\n",
                        name.c_str(), base, request.image.size(), request.sparse_checks, result.ok, result.code,
                        result.units, result.accepted.size(), result.rejected.size());
            for (const std::uint32_t pc : result.rejected) std::printf("rejected 0x%08X\n", pc);
            if (!result.ok) std::fprintf(stderr, "live-image error: %s\n", result.error.c_str());
            return result.ok ? 0 : 1;
        } catch (const std::exception &error) {
            std::fprintf(stderr, "live-image error: %s\n", error.what());
            return 1;
        }
    }
    std::string elf_path = argv[1];
    ProgramRequest request;
    for (int i = 2; i < argc; ++i) {
        const std::string arg = argv[i];
        if (arg == "--entries" && i + 1 < argc) request.entries = argv[++i];
        else if (arg == "--stats") request.stats = true;
        else if (arg == "--out" && i + 1 < argc) request.out = argv[++i];
        else if (arg == "--probes" && i + 1 < argc) request.probes = argv[++i];
        else if (arg == "--toggles" && i + 1 < argc) request.toggles = argv[++i];
        else if (arg == "--modules" && i + 1 < argc) request.modules = argv[++i];
        else if (arg == "--overlays" && i + 1 < argc) request.overlays = argv[++i];
        else if (arg == "--entries-out" && i + 1 < argc) request.entries_out = argv[++i];
        else return usage();
    }

    try {
        std::ifstream file(ps2::os::path(elf_path), std::ios::binary);
        if (!file) throw std::runtime_error("cannot open " + elf_path);
        const std::vector<std::uint8_t> elf{std::istreambuf_iterator<char>(file), {}};
        translate_program(elf, request);
    } catch (const std::exception &error) {
        std::fprintf(stderr, "eerecomp: %s\n", error.what());
        return 1;
    }
    return 0;
}

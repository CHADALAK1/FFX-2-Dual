#include "eerecomp_gen.hpp"
#include "xff2.hpp"

#include "ps2/os.hpp"

#include <algorithm>
#include <array>
#include <cstdio>
#include <chrono>
#include <cstring>
#include <deque>
#include <fstream>
#include <iterator>
#include <sstream>
#include <stdexcept>

namespace recomp {

Entries read_entries(const std::string &path) {
    Entries entries;
    std::ifstream file(ps2::os::path(path));
    std::string token;
    while (file >> token) {
        if (token[0] == '#') { std::getline(file, token); continue; }
        const auto colon = token.find(':');
        if (colon == std::string::npos)
            entries.main.push_back(static_cast<std::uint32_t>(std::stoul(token, nullptr, 16)));
        else
            entries.modules[token.substr(0, colon)].push_back(static_cast<std::uint32_t>(std::stoul(token.substr(colon + 1), nullptr, 16)));
    }
    return entries;
}

std::set<std::uint32_t> dynamic_sites(const Links &links) {
    std::set<std::uint32_t> sites;
    for (const auto &[at, link] : links)
        if (link.kind == Fix::Jump && link.external) sites.insert(at);
    return sites;
}

std::vector<std::uint32_t> window_entries(const Image &image, const Program &program, std::uint32_t base, std::uint32_t size) {
    std::vector<std::uint32_t> seeds;
    for (std::uint32_t pc = program.base; pc < program.end; pc += 4) {
        if (!program.is_code(pc)) continue;
        const Insn i = decode(*image.word(pc), pc);
        const Flow f = flow(i.op);
        if (f != Flow::Jump && f != Flow::Call) continue;
        const std::uint32_t t = i.jump_target();
        if (t - base < size) seeds.push_back(t);
    }
    return seeds;
}

std::vector<std::pair<std::uint32_t, std::uint32_t>> checks_for_window(const Snr2Module &o, const Program &program) {
    std::vector<std::pair<std::uint32_t, std::uint32_t>> checks;
    for (std::uint32_t at = 0; at + 4 <= o.size; at += 4) {
        if (!program.is_code(o.base + at)) continue;
        std::uint32_t word = 0;
        std::memcpy(&word, o.bytes.data() + at, 4);
        checks.emplace_back(at, word);
    }
    return checks;
}

HeadChecks entry_head_checks(const Snr2Module &o, const Program &program) {
    const auto word_at = [&](std::uint32_t at) {
        std::uint32_t word = 0;
        std::memcpy(&word, o.bytes.data() + at, 4);
        return word;
    };
    // The words that belong to the first words of an entry (up to its return and the delay slot of that, at most 16).
    const auto head = [&](std::uint32_t entry) {
        std::vector<std::uint32_t> offsets;
        bool after_return = false;
        for (std::uint32_t k = 0; k < 16; ++k) {
            const std::uint32_t at = entry - o.base + 4 * k;
            if (at + 4 > o.size || !program.is_code(o.base + at)) break;
            offsets.push_back(at);
            if (after_return) break;                  // the delay slot of the return
            after_return = word_at(at) == 0x03E00008u;       // jr ra
        }
        return offsets;
    };
    const auto inside = [&](std::uint32_t entry) { return program.is_code(entry) && entry >= o.base && entry - o.base < o.size; };
    std::set<std::uint32_t> offsets;
    for (const std::uint32_t entry : program.entries)
        if (inside(entry) && !program.weak.count(entry))
            for (const std::uint32_t at : head(entry)) offsets.insert(at);
    HeadChecks checks;
    checks.hard.reserve(offsets.size());
    for (const std::uint32_t at : offsets) checks.hard.emplace_back(at, word_at(at));
    for (const std::uint32_t entry : program.weak) {
        if (!inside(entry)) continue;
        std::vector<std::uint32_t> mine;
        for (const std::uint32_t at : head(entry))
            if (!offsets.count(at)) mine.push_back(at);   // words a hard entry checks anyway are proven there
        if (mine.empty()) continue;
        checks.soft.push_back(entry - o.base);
        checks.soft.push_back(static_cast<std::uint32_t>(mine.size()));
        for (const std::uint32_t at : mine) {
            checks.soft.push_back(at);
            checks.soft.push_back(word_at(at));
        }
    }
    return checks;
}

// ---------------------------------------------------------------------------------------------------------------- capturing

std::vector<std::uint32_t> code_windows(const std::vector<std::uint8_t> &elf) {
    std::vector<std::uint32_t> out;
    if (elf.size() < 52) return out;
    const auto u32 = [&](std::size_t at) {
        std::uint32_t v = 0;
        if (at + 4 <= elf.size()) std::memcpy(&v, elf.data() + at, 4);
        return v;
    };
    const auto u16 = [&](std::size_t at) {
        std::uint16_t v = 0;
        if (at + 2 <= elf.size()) std::memcpy(&v, elf.data() + at, 2);
        return v;
    };
    const std::uint32_t phoff = u32(28);
    const std::uint16_t phentsize = u16(42), phnum = u16(44);
    for (std::uint32_t i = 0; i < phnum; ++i) {
        const std::size_t at = static_cast<std::size_t>(phoff) + static_cast<std::size_t>(i) * phentsize;
        if (at + 32 > elf.size()) break;
        const std::uint32_t type = u32(at), vaddr = u32(at + 8), filesz = u32(at + 16), memsz = u32(at + 20), flags = u32(at + 24);
        // no PT_LOAD, code in the file, empty, not executable, or outside RAM
        if (type != 1 || !no_file_code(elf, u32(at + 4), filesz) || !memsz || !(flags & 1) || vaddr >= 0x02000000u) continue;
        std::uint32_t base = vaddr & ~(kWindowUnit - 1);
        const std::uint32_t limit = static_cast<std::uint32_t>(
            std::min<std::uint64_t>(0x02000000ull, (std::uint64_t{vaddr} + memsz + kWindowUnit - 1) & ~std::uint64_t{kWindowUnit - 1}));
        while (base < limit && std::find(out.begin(), out.end(), base) != out.end()) base += kWindowUnit;
        if (base < limit) out.push_back(base);
    }
    return out;
}

std::vector<std::pair<std::uint32_t, std::uint32_t>> file_segments(const std::vector<std::uint8_t> &elf) {
    std::vector<std::pair<std::uint32_t, std::uint32_t>> out;
    if (elf.size() < 52) return out;
    const auto u32 = [&](std::size_t at) {
        std::uint32_t v = 0;
        if (at + 4 <= elf.size()) std::memcpy(&v, elf.data() + at, 4);
        return v;
    };
    const auto u16 = [&](std::size_t at) {
        std::uint16_t v = 0;
        if (at + 2 <= elf.size()) std::memcpy(&v, elf.data() + at, 2);
        return v;
    };
    const std::uint32_t phoff = u32(28);
    const std::uint16_t phentsize = u16(42), phnum = u16(44);
    for (std::uint32_t i = 0; i < phnum; ++i) {
        const std::size_t at = static_cast<std::size_t>(phoff) + static_cast<std::size_t>(i) * phentsize;
        if (at + 32 > elf.size()) break;
        const std::uint32_t filesz = u32(at + 16);
        const bool window = (u32(at + 24) & 1) && no_file_code(elf, u32(at + 4), filesz);   // zero bytes of a code window are not contents
        if (u32(at) == 1 && filesz && !window && u32(at + 8) < 0x02000000u) out.emplace_back(u32(at + 8), u32(at + 20));
    }
    return out;
}

std::vector<std::pair<std::uint32_t, std::uint32_t>> code_segments(const std::vector<std::uint8_t> &elf) {
    std::vector<std::pair<std::uint32_t, std::uint32_t>> out;
    if (elf.size() < 52) return out;
    const auto u32 = [&](std::size_t at) {
        std::uint32_t v = 0;
        if (at + 4 <= elf.size()) std::memcpy(&v, elf.data() + at, 4);
        return v;
    };
    const auto u16 = [&](std::size_t at) {
        std::uint16_t v = 0;
        if (at + 2 <= elf.size()) std::memcpy(&v, elf.data() + at, 2);
        return v;
    };
    const std::uint32_t phoff = u32(28);
    const std::uint16_t phentsize = u16(42), phnum = u16(44);
    for (std::uint32_t i = 0; i < phnum; ++i) {
        const std::size_t at = static_cast<std::size_t>(phoff) + static_cast<std::size_t>(i) * phentsize;
        if (at + 32 > elf.size()) break;
        const std::uint32_t type = u32(at), vaddr = u32(at + 8), filesz = u32(at + 16), memsz = u32(at + 20), flags = u32(at + 24);
        if (type == 1 && (flags & 1) && !no_file_code(elf, u32(at + 4), filesz) && vaddr < 0x02000000u) out.emplace_back(vaddr, memsz);
    }
    return out;
}

std::uint32_t window_cap(const std::vector<std::uint8_t> &elf, std::uint32_t base) {
    std::uint32_t cap = kWindowCap;
    if (elf.size() < 52) return cap;
    const auto u32 = [&](std::size_t at) {
        std::uint32_t v = 0;
        if (at + 4 <= elf.size()) std::memcpy(&v, elf.data() + at, 4);
        return v;
    };
    const auto u16 = [&](std::size_t at) {
        std::uint16_t v = 0;
        if (at + 2 <= elf.size()) std::memcpy(&v, elf.data() + at, 2);
        return v;
    };
    const std::uint32_t phoff = u32(28);
    const std::uint16_t phentsize = u16(42), phnum = u16(44);
    for (std::uint32_t i = 0; i < phnum; ++i) {
        const std::size_t at = static_cast<std::size_t>(phoff) + static_cast<std::size_t>(i) * phentsize;
        if (at + 32 > elf.size()) break;
        const std::uint32_t type = u32(at), vaddr = u32(at + 8), filesz = u32(at + 16), memsz = u32(at + 20), flags = u32(at + 24);
        if (type != 1 || !no_file_code(elf, u32(at + 4), filesz) || !memsz || !(flags & 1) || vaddr >= 0x02000000u) continue;
        const std::uint32_t first = vaddr & ~(kWindowUnit - 1);
        const std::uint32_t limit = static_cast<std::uint32_t>(
            std::min<std::uint64_t>(0x02000000ull, (std::uint64_t{vaddr} + memsz + kWindowUnit - 1) & ~std::uint64_t{kWindowUnit - 1}));
        if (base >= first && base < limit) cap = std::max(cap, limit - base);
    }
    return cap;
}

std::uint32_t window_extent(const std::uint8_t *ram, std::uint32_t ram_size, std::uint32_t base, std::uint32_t cap) {
    // The ELF only says the window begins here; what the game unpacks decides how far it reaches, so the image covers the units it
    // wrote, stopping at the first entirely empty one.
    std::uint32_t size = 0;
    while (size < cap && base <= ram_size && size + kWindowUnit <= ram_size - base) {
        const std::uint8_t *unit = ram + base + size;
        bool empty = true;
        for (std::uint32_t i = 0; i < kWindowUnit; i += 8) {
            std::uint64_t word;
            std::memcpy(&word, unit + i, 8);
            if (word) { empty = false; break; }
        }
        if (empty) break;
        size += kWindowUnit;
    }
    return size ? size : kWindowUnit;
}

std::string window_name(std::uint32_t base, const std::uint8_t *image, std::size_t size) {
    static const std::array<std::uint32_t, 256> table = [] {
        std::array<std::uint32_t, 256> t{};
        for (std::uint32_t n = 0; n < 256; ++n) {
            std::uint32_t c = n;
            for (int k = 0; k < 8; ++k) c = c & 1 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            t[n] = c;
        }
        return t;
    }();
    std::uint32_t crc = 0xFFFFFFFFu;
    for (std::size_t i = 0; i < size; ++i) crc = table[(crc ^ image[i]) & 0xFFu] ^ (crc >> 8);
    crc ^= 0xFFFFFFFFu;
    char text[32];
    std::snprintf(text, sizeof text, "%08X_%08X", base, crc);
    return text;
}

// ---------------------------------------------------------------------------------------------------------------- live

StaticProgram::StaticProgram(const std::string &elf_path, const std::vector<std::uint32_t> &entries)
    : StaticProgram(Image::load(elf_path), entries) {}

StaticProgram::StaticProgram(Image image, const std::vector<std::uint32_t> &entries) : image_(std::move(image)) {
    const Links imports = snr2_imports(image_);
    program_ = analyse(image_, entries, dynamic_sites(imports));
}

std::vector<std::uint32_t> StaticProgram::calls_into(std::uint32_t base, std::uint32_t size) const {
    return window_entries(image_, program_, base, size);
}

std::pair<std::uint32_t, std::uint32_t> StaticProgram::code_range() const {
    std::uint32_t first = program_.end, last = program_.base;
    for (std::uint32_t pc = program_.base; pc < program_.end; pc += 4)
        if (program_.is_code(pc)) {
            first = std::min(first, pc);
            last = pc + 4;
        }
    if (image_.text().second > image_.text().first) {
        first = std::min(first, image_.text().first);
        last = std::max(last, image_.text().second);
    }
    return first < last ? std::pair<std::uint32_t, std::uint32_t>{first, last} : std::pair<std::uint32_t, std::uint32_t>{0, 0};
}

LiveResult generate_live(const LiveRequest &request, const std::filesystem::path &out_dir) {
    LiveResult result;
    try {
        const std::uint32_t size = static_cast<std::uint32_t>(request.image.size());
        if (size < 0x400u || (size & 3u)) {
            result.error = "the window image is too small or not a whole number of words";
            return result;
        }
        // The same steps as eerecomp takes for an image of overlays/: analyse it from its entry points, check every word of it that is
        // code, translate it as a module that sits at a fixed base.
        // The text range is the whole window: with {0, size}, which is right for a module that sits at address 0, the search for function
        // starts stopped at the last place the entries reached, and a window's other functions were each found by a pause of their own.
        const bool code_only = request.text_end > request.text_begin;
        const Image image = Image::raw(request.base, request.image, code_only ? std::pair{request.text_begin, request.text_end} : std::pair{request.base, request.base + size});
        // The first translation of an image looks through all of it (and takes every place after a return as a function start, so that the
        // short functions that only pointer tables name are there too: each missed one used to cost a pause of its own). A later one for an
        // image that is already in place translates just what the missed entry reaches, which is a fraction of the compile time.
        Search search;
        search.whole_image = !request.focused;
        search.after_return = !request.focused;
        search.candidates = request.candidates;
        search.served.insert(request.served.begin(), request.served.end());
        const auto began = std::chrono::steady_clock::now();
        Program program = analyse(image, request.entries, {}, search);
        result.analyse_s = std::chrono::duration<double>(std::chrono::steady_clock::now() - began).count();
        if (request.entries.empty()) {
            // No entry point given: a window translated before the game has called into it (runtime/src/ee_live.cpp, background
            // translation). What the search for function starts found is what there is.
            for (const std::uint32_t entry : program.entries)
                if (program.is_code(entry)) result.accepted.insert(entry);
        }
        for (const std::uint32_t entry : request.entries) {
            if (program.entries.count(entry) && program.is_code(entry)) result.accepted.insert(entry);
            else result.rejected.insert(entry);
        }
        if (result.accepted.empty()) {
            result.error = "none of the entry points is code in the captured image";
            return result;
        }
        Snr2Module o;
        o.bytes = request.image;
        o.size = size;
        o.base = request.base;
        o.name = request.name;
        std::vector<std::pair<std::uint32_t, std::uint32_t>> checks;
        std::vector<std::uint32_t> soft;
        if (request.sparse_checks) {
            HeadChecks heads = entry_head_checks(o, program);
            checks = std::move(heads.hard);
            soft = std::move(heads.soft);
        } else {
            checks = checks_for_window(o, program);
        }
        const std::vector<Translation> translations{{&image, &program, nullptr, request.prefix, false, request.name, size, std::move(checks), true, request.base, std::move(soft)}};
        for (std::uint32_t pc = program.base; pc < program.end; pc += 4) result.code += program.is_code(pc);
        CodegenOptions options;
        options.output = ps2::os::utf8(out_dir);
        options.live_stamp = request.stamp;
        options.quiet = true;
        const auto coding = std::chrono::steady_clock::now();
        generate(translations, options);
        result.codegen_s = std::chrono::duration<double>(std::chrono::steady_clock::now() - coding).count();
        for (const auto &entry : std::filesystem::directory_iterator(out_dir))
            if (entry.path().extension() == ".cpp" && entry.path().filename() != "table.cpp") ++result.units;
        result.ok = true;
    } catch (const std::exception &error) {
        result.error = error.what();
    }
    return result;
}

namespace {

std::size_t code_size(const Program &program) {
    std::size_t code = 0;
    for (std::uint32_t pc = program.base; pc < program.end; pc += 4) code += program.is_code(pc);
    return code;
}

std::uint32_t word_at(const Snr2Module &m, std::uint32_t at) {
    std::uint32_t value;
    std::memcpy(&value, m.bytes.data() + at, 4);
    return value;
}

std::vector<std::pair<std::uint32_t, std::uint32_t>> checks_for(const Snr2Module &m, const Program &program) {
    std::vector<std::uint32_t> words;
    for (std::uint32_t pc = m.code_begin; pc + 4 <= m.code_end; pc += 4)
        if (program.is_code(pc) && !m.links.count(pc) && word_at(m, pc)) words.push_back(pc);
    std::vector<std::pair<std::uint32_t, std::uint32_t>> checks{{0, m.magic}};
    for (std::size_t k = 0; k < 8 && !words.empty(); ++k) {
        const std::uint32_t pc = words[k * words.size() / 8];
        if (checks.back().first != pc) checks.emplace_back(pc, word_at(m, pc));
    }
    return checks;
}

std::vector<Snr2Module> read_modules(const std::string &dir) {
    std::vector<std::filesystem::path> paths;
    for (const auto &entry : std::filesystem::directory_iterator(ps2::os::path(dir)))
        if (entry.is_regular_file()) paths.push_back(entry.path());
    std::sort(paths.begin(), paths.end());
    std::vector<Snr2Module> modules;
    std::map<std::string, int> names;
    for (const auto &path : paths) {
        std::ifstream file(path, std::ios::binary);
        std::vector<std::uint8_t> bytes{std::istreambuf_iterator<char>(file), {}};
        auto module = read_snr2_module(bytes);
        if (!module) module = read_xff2_module(std::move(bytes), ps2::os::utf8(path.filename()));
        if (!module) continue;
        if (std::any_of(modules.begin(), modules.end(), [&](const Snr2Module &m) { return m.bytes == module->bytes; })) continue;
        if (const int n = names[module->name]++) module->name += "_" + std::to_string(n + 1);
        modules.push_back(std::move(*module));
    }
    return modules;
}

// A code window the game rewrites at runtime is a segment of the executable
// with no code in the file (recomp::no_file_code). The pipeline captures what the game unpacks into it
// as files named <base>_<name>.bin, one content per file, and this reads them
// all as images of the one window, each a module to translate for that base.
std::vector<Snr2Module> read_overlays(const std::string &dir) {
    std::vector<Snr2Module> overlays;
    for (const auto &path : std::filesystem::directory_iterator(ps2::os::path(dir))) {
        if (!path.is_regular_file() || path.path().extension() != ".bin") continue;
        const std::string stem = ps2::os::utf8(path.path().stem());
        const auto split = stem.find('_');
        if (split == std::string::npos) continue;
        const std::string base = stem.substr(0, split);
        if (base.empty() || base.find_first_not_of("0123456789abcdefABCDEF") != std::string::npos) continue;
        Snr2Module o;
        std::ifstream file(path.path(), std::ios::binary);
        o.bytes = std::vector<std::uint8_t>{std::istreambuf_iterator<char>(file), {}};
        if (o.bytes.size() < 0x400u || o.bytes.size() & 3u) continue;
        o.size = static_cast<std::uint32_t>(o.bytes.size());
        o.base = static_cast<std::uint32_t>(std::stoul(base, nullptr, 16));
        o.code_begin = 0;
        o.code_end = o.size;
        o.name = stem;
        if (std::any_of(overlays.begin(), overlays.end(), [&](const Snr2Module &m) { return m.base == o.base && m.bytes == o.bytes; })) continue;
        overlays.push_back(std::move(o));
    }
    std::sort(overlays.begin(), overlays.end(), [](const Snr2Module &a, const Snr2Module &b) { return a.name < b.name; });
    return overlays;
}

// One switched instruction per line: ADDRESS WORD COND_ADDRESS VALUE, all hex; '#' starts a comment.
std::map<std::uint32_t, Toggle> read_toggles(const std::string &path) {
    std::ifstream in(ps2::os::path(path));
    if (!in) throw std::runtime_error("cannot read " + path);
    std::map<std::uint32_t, Toggle> toggles;
    for (std::string text; std::getline(in, text);) {
        text = text.substr(0, text.find('#'));
        std::istringstream fields(text);
        std::uint32_t address, word, cond, value;
        if (!(fields >> std::hex >> address >> word >> cond >> value)) continue;
        toggles[address] = {word, cond, static_cast<std::uint16_t>(value)};
    }
    return toggles;
}

}  // namespace

std::string program_line(std::span<const std::uint8_t> elf) {
    std::uint64_t h = 0xcbf29ce484222325ull;
    for (const std::uint8_t b : elf) h = (h ^ b) * 0x100000001b3ull;
    char line[64];
    std::snprintf(line, sizeof line, "# program %zu %016llx", elf.size(), static_cast<unsigned long long>(h));
    return line;
}

void translate_program(std::span<const std::uint8_t> elf, const ProgramRequest &request) {
    std::FILE *const log = request.log;
    const Image image = Image::load(elf);
    const Entries entries = request.entries.empty() ? Entries{} : read_entries(request.entries);
    const Links imports = snr2_imports(image);
    Program program = analyse(image, entries.main, dynamic_sites(imports));
    std::map<Op, std::size_t> histogram;
    for (std::uint32_t pc = program.base; pc < program.end; pc += 4)
        if (program.is_code(pc)) ++histogram[decode(*image.word(pc), pc).op];
    const std::size_t code = code_size(program);
    std::fprintf(log, "code %zu instructions (%zu KiB), functions %zu, entries %zu, rejected seeds %zu\n",
                 code, code * 4 / 1024, program.functions.size(), program.entries.size(), program.rejected.size());
    if (request.stats)
        for (const auto &[op, count] : histogram) std::fprintf(log, "%10zu %s\n", count, name(op));

    std::vector<Translation> translations{{&image, &program, imports.empty() ? nullptr : &imports, "", false, "", 0, {}}};
    const std::vector<Snr2Module> modules = request.modules.empty() ? std::vector<Snr2Module>{} : read_modules(request.modules);
    std::deque<Image> images;
    std::deque<Program> programs;
    std::size_t module_code = 0;
    // Module code that calls the boot program at an address the linker
    // resolved (a jump without a relocation): entry points of the program.
    std::set<std::uint32_t> called_out;
    for (const Snr2Module &m : modules) {
        for (const std::uint32_t t : m.program_entries)
            if (t >= program.base && t < program.end && !program.entries.count(t)) called_out.insert(t);
        for (const std::uint32_t site : dynamic_sites(m.links)) {
            if (site < m.code_begin || site + 4 > m.code_end) continue;
            const std::uint32_t t = (word_at(m, site) & 0x03FFFFFFu) << 2;
            if (m.links.at(site).value == kAbsolute && t >= program.base && t < program.end && !program.entries.count(t)) called_out.insert(t);
        }
        images.push_back(snr2_image(m));
        std::vector<std::uint32_t> seeds = m.seeds;
        if (const auto it = entries.modules.find(m.name); it != entries.modules.end()) seeds.insert(seeds.end(), it->second.begin(), it->second.end());
        programs.push_back(analyse(images.back(), seeds, dynamic_sites(m.links)));
        module_code += code_size(programs.back());
        translations.push_back({&images.back(), &programs.back(), &m.links, "m_" + m.name + "_", true, m.name, m.size, checks_for(m, programs.back())});
    }
    if (!modules.empty())
        std::fprintf(log, "%zu modules, code %zu instructions (%zu KiB), %zu sites in the program linked at run time\n", modules.size(), module_code,
                     module_code * 4 / 1024, imports.size());
    const std::vector<Snr2Module> overlays =
        request.overlays.empty() || !std::filesystem::exists(ps2::os::path(request.overlays)) ? std::vector<Snr2Module>{} : read_overlays(request.overlays);
    // Data in a window lives and dies with the game, so captures of one
    // image differ in bytes it wrote since. The code identifies the image:
    // analyse every capture with the same seeds, group the ones answering
    // to one code, and translate one image per group, so a re-captured
    // image is never served by a translation that has not seen its entry
    // points.
    std::size_t overlay_code = 0;
    std::map<std::uint32_t, std::vector<std::uint32_t>> window_seeds;
    std::map<std::uint32_t, std::set<std::uint32_t>> window_tokens;
    std::map<std::string, std::string> variant_of;
    std::map<std::string, std::set<std::uint32_t>> window_offsets;
    std::map<std::uint32_t, std::vector<std::pair<std::string, std::vector<std::pair<std::uint32_t, std::uint32_t>>>>> code_signatures;
    std::set<std::string> representatives;
    for (const Snr2Module &o : overlays) {
        if (!window_seeds.count(o.base)) window_seeds[o.base] = window_entries(image, program, o.base, o.size);
        if (const auto it = entries.modules.find(o.name); it != entries.modules.end())
            for (const std::uint32_t entry : it->second) window_tokens[o.base].insert(entry);
    }
    // The text range of an image is all of it, at its real address (as generate_live does): with {0, size} the search for function
    // starts stopped at the last place the entries reached, and found nothing in an image no entry point reached (FFX's battle
    // modules at 0x01B00000, which the program calls only through pointers).
    for (const Snr2Module &o : overlays) {
        Image candidate = Image::raw(o.base, o.bytes, {o.base, o.base + o.size});
        std::vector<std::uint32_t> seeds = window_seeds[o.base];
        for (const std::uint32_t entry : window_tokens[o.base]) seeds.push_back(o.base + entry);
        const Program signature_program = analyse(candidate, seeds, {});
        std::vector<std::pair<std::uint32_t, std::uint32_t>> signature;
        for (std::uint32_t at = 0; at + 4 <= o.size; at += 4)
            if (signature_program.is_code(o.base + at)) {
                std::uint32_t word = 0;
                std::memcpy(&word, o.bytes.data() + at, 4);
                signature.emplace_back(at, word);
            }
        bool found = false;
        for (const auto &[name, sig] : code_signatures[o.base])
            if (sig == signature) { found = true; variant_of[o.name] = name; break; }
        if (!found) {
            code_signatures[o.base].push_back({o.name, signature});
            variant_of[o.name] = o.name;
            representatives.insert(o.name);
        }
        if (const auto it = entries.modules.find(o.name); it != entries.modules.end())
            for (const std::uint32_t entry : it->second) window_offsets[variant_of[o.name]].insert(entry);
    }
    for (const Snr2Module &o : overlays) {
        if (!representatives.count(o.name)) continue;
        images.push_back(Image::raw(o.base, o.bytes, {o.base, o.base + o.size}));
        std::vector<std::uint32_t> seeds = window_seeds[o.base];
        // Entry tokens name module positions, and unlike a relocatable
        // module this image occupies a real address.
        for (const std::uint32_t entry : window_offsets[o.name]) seeds.push_back(o.base + entry);
        programs.push_back(analyse(images.back(), seeds, {}));
        overlay_code += code_size(programs.back());
        translations.push_back({&images.back(), &programs.back(), nullptr, "m_" + o.name + "_", false, o.name, o.size,
                                checks_for_window(o, programs.back()), true, o.base});
        for (std::uint32_t pc = o.base; pc < o.base + o.size; pc += 4) {
            if (!programs.back().is_code(pc)) continue;
            const Insn i = decode(*images.back().word(pc), pc);
            const Flow f = flow(i.op);
            const std::uint32_t t = i.jump_target();
            if ((f == Flow::Jump || f == Flow::Call) && t >= program.base && t < program.end && !program.entries.count(t)) called_out.insert(t);
        }
    }
    // Window code jumps into the program at places the program may reach
    // only through pointers, if at all: entry points of it all the same.
    std::vector<std::uint32_t> seeds = entries.main;
    if (!called_out.empty()) {
        seeds.insert(seeds.end(), called_out.begin(), called_out.end());
        program = analyse(image, seeds, dynamic_sites(imports));
        std::fprintf(log, "%zu entry points of the program called from modules and code windows\n", called_out.size());
    }
    if (!overlays.empty()) {
        std::size_t called_entries = 0;
        for (const auto &[base, window] : window_seeds) called_entries += window.size();
        std::fprintf(log, "%zu distinct code window images of %zu captured, code %zu instructions (%zu KiB), %zu entry points called from the program\n",
                     static_cast<std::size_t>(std::count_if(overlays.begin(), overlays.end(), [&](const Snr2Module &o) { return representatives.count(o.name) != 0; })),
                     overlays.size(), overlay_code, overlay_code * 4 / 1024, called_entries);
    }

    if (!request.entries_out.empty()) {
        std::ofstream out(ps2::os::path(request.entries_out), std::ios::binary | std::ios::trunc);
        out << program_line(elf) << '\n';
        char token[32];
        for (const std::uint32_t entry : seeds) {
            std::snprintf(token, sizeof token, "%x\n", entry);
            out << token;
        }
        for (const auto &[module, offsets] : entries.modules)
            for (const std::uint32_t offset : offsets) {
                std::snprintf(token, sizeof token, ":%x\n", offset);
                out << module << token;
            }
        out.close();
        if (!out) throw std::runtime_error("cannot write " + request.entries_out);
    }

    if (!request.out.empty()) {
        CodegenOptions options;
        options.output = request.out;
        if (!request.probes.empty())
            for (std::uint32_t a : read_entries(request.probes).main) options.probes.insert(a);
        if (!request.toggles.empty()) options.toggles = read_toggles(request.toggles);
        generate(translations, options);
    }
}

}  // namespace recomp

"""Makes the compiler the disc-only APK carries (android/build_apk.ps1 -ExtraLibs <out>/libs -CompilerFiles <out>/files).

    python android/make_compiler.py --debs <folder> --out <folder> [--ndk <NDK folder>] [--download]

The app compiles the game's code on the device (host/android_main.cpp, build_game_code), with Termux's clang 21 and lld for
Android on ARM64 and what they read:
  <out>/libs           clang and lld under lib*.so names, so that Android installs them with the app's libraries, and the libraries
                       they need. The versioned names they ask for (libz.so.1 ...) are renamed in place inside the files, so that
                       NEEDED, SONAME and the version-need file names agree (bionic matches version needs by soname).
  <out>/libs/licenses  the license texts of everything in libs and files; build_apk.ps1 puts them in the APK's assets/licenses.
  <out>/files          resource/ (clang's own headers from Termux; the builtins and libunwind of the NDK's clang 21) and sysroot/
                       (the NDK's headers, and the crt files and libc/libdl/libm stubs for API level 33).

--debs is a folder with the nine Termux packages below, checked against their SHA-256. With --download, the ones missing are
fetched from packages.termux.dev first. Termux keeps only the newest version of each package there, so keep a copy of these
files: a newer clang needs new hashes here, and a test of the app with it.
--ndk defaults to the newest NDK in <Android SDK>/ndk (ANDROID_HOME, else F:/Android/Sdk); its clang must be 21 as well.
"""
import argparse
import hashlib
import io
import os
import shutil
import struct
import sys
import tarfile
import urllib.request

TERMUX = "https://packages.termux.dev/apt/termux-main/"
# name: (path in the repository, SHA-256, size), from Termux's package index (dists/stable/main/binary-aarch64/Packages)
PACKAGES = {
    "clang": ("pool/main/c/clang/clang_21.1.8-3_aarch64.deb", "9fb565013b96ce10abd8f8f217aaebb48f72873f53acbf8886329bcea841a21c", 30740228),
    "libllvm": ("pool/main/libl/libllvm/libllvm_21.1.8-3_aarch64.deb", "5056a73f2645fc9c0759e6f94a1bd6edcf36305acaef58dc685211ced9cc2a02", 30733892),
    "lld": ("pool/main/l/lld/lld_21.1.8-3_aarch64.deb", "6299c8fdff59dcff972f6b444805bcdb211c2bd797a64d2ddb3875e699f30630", 2812212),
    "libc++": ("pool/main/libc/libc++/libc++_30_aarch64.deb", "53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca", 341604),
    "libffi": ("pool/main/libf/libffi/libffi_3.8.3_aarch64.deb", "b02d4d1ce52c70c621f2c550d4b79b465b5ab4b89a0f29719657ccef946de73b", 38160),
    "libiconv": ("pool/main/libi/libiconv/libiconv_1.19.1_aarch64.deb", "a1c6323eff4f660e16ae6f5832356444b3269c19a4f61146355a49e7c4be5ed1", 562252),
    "libxml2": ("pool/main/libx/libxml2/libxml2_2.15.4-1_aarch64.deb", "d315861bbcf716cfb088f53cddab9fb6a96430cc66769f79774cc69c2f53bcff", 442652),
    "zlib": ("pool/main/z/zlib/zlib_1.4_aarch64.deb", "e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e", 63780),
    "zstd": ("pool/main/z/zstd/zstd_1.6.0_aarch64.deb", "c487af7d68664585cc5187330acc7a7a054614cb742fcbb1d8a62e214bb3368a", 321312),
}
CLANG = "21"
PREFIX = "data/data/com.termux/files/usr/"
# Termux path -> name in the APK's lib folder
LIBS = {
    "bin/clang-21": "libffxcc_clang.so",
    "bin/lld": "libffxcc_lld.so",
    "lib/libLLVM.so": "libLLVM.so",
    "lib/libclang-cpp.so": "libclang-cpp.so",
    "lib/libc++_shared.so": "libc++_shared.so",
    "lib/libffi.so": "libffi.so",
    "lib/libiconv.so": "libiconv.so",
    "lib/libz.so.1.4": "libzz.so",
    "lib/libzstd.so.1.6.0": "libzstd.so",
    "lib/libxml2.so.16.1.4": "libxml2.so",
}
# libz.so would be the system's zlib (Android has one in /system/lib64), hence libzz.so
RENAME = {b"libz.so.1": b"libzz.so", b"libzstd.so.1": b"libzstd.so", b"libxml2.so.16": b"libxml2.so"}
# license texts: from the packages, from android/licenses (what the packages do not carry), from the NDK
PACKAGE_LICENSES = {
    "share/doc/libllvm/LICENSE.TXT": "LLVM.txt",
    "share/doc/libffi/copyright": "libffi.txt",
    "share/doc/libxml2/copyright": "libxml2.txt",
    "share/doc/zlib/copyright": "zlib.txt",
}
REPO_LICENSES = ["zstd.txt", "libiconv.txt"]
SYSROOT_LIB = "usr/lib/aarch64-linux-android/33"
SYSROOT_FILES = ["crtbegin_so.o", "crtend_so.o", "libc.so", "libdl.so", "libm.so"]
MARKER = "made-by-make_compiler.txt"
README = """What the compiler carried by this app is made of, and the license of each part:

  libffxcc_clang.so, libffxcc_lld.so, libLLVM.so, libclang-cpp.so  clang, lld and LLVM {clang} (Termux packages clang, lld, libllvm)
  libc++_shared.so                                                 libc++ (Termux package libc++, from the Android NDK)
  clang's headers (resource/include)                               LLVM {clang}
      -> LLVM.txt: Apache License 2.0 with LLVM Exceptions
  builtins and libunwind (resource/lib), from the Android NDK {ndk}
      -> android-ndk-toolchain-NOTICE.txt
  the NDK's headers, crt files and libc/libdl/libm stubs (sysroot), from the Android NDK {ndk}
      -> android-ndk-sysroot-NOTICE.txt
  libffi.so    -> libffi.txt (MIT)
  libxml2.so   -> libxml2.txt (MIT)
  libzz.so     -> zlib.txt (zlib License)
  libzstd.so   -> zstd.txt (BSD; zstd is BSD or GPLv2 licensed, used here under BSD)
  libiconv.so  -> libiconv.txt (GNU LGPL 2.1 or later; source: https://www.gnu.org/software/libiconv/ and Termux's build
                  recipe, https://github.com/termux/termux-packages/tree/master/packages/libiconv)

The Termux packages are built from the projects' sources by https://github.com/termux/termux-packages.
"""


def fail(message):
    sys.exit("make_compiler: " + message)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch_packages(debs, download):
    os.makedirs(debs, exist_ok=True)
    paths = {}
    for name, (pool, digest, size) in PACKAGES.items():
        path = os.path.join(debs, os.path.basename(pool))
        if not os.path.exists(path):
            if not download:
                fail(f"{path} is missing (--download fetches it from {TERMUX})")
            print(f"downloading {TERMUX}{pool} ({size} bytes)")
            request = urllib.request.Request(TERMUX + pool, headers={"User-Agent": "make_compiler"})
            try:
                with urllib.request.urlopen(request) as response:
                    data = response.read()
            except Exception as error:
                fail(f"{pool}: {error} (Termux keeps only the newest version of a package: use a copy of this one)")
            if hashlib.sha256(data).hexdigest() != digest:
                fail(f"{pool}: the download is not the expected file (SHA-256 differs)")
            with open(path + ".part", "wb") as f:
                f.write(data)
            os.replace(path + ".part", path)
        if sha256(path) != digest:
            fail(f"{path} is not the expected file (SHA-256 differs from {digest})")
        paths[name] = path
    return paths


def ar_members(blob, what):
    if blob[:8] != b"!<arch>\n":
        fail(f"{what} is not a .deb (ar archive)")
    pos = 8
    while pos + 60 <= len(blob):
        header = blob[pos:pos + 60]
        name = header[:16].decode().strip().rstrip("/")
        size = int(header[48:58].decode().strip())
        yield name, blob[pos + 60:pos + 60 + size]
        pos += 60 + size + (size & 1)


def read_packages(paths):
    """Every file and symbolic link of the packages, by its path under Termux's usr/."""
    files, links = {}, {}
    for name, path in paths.items():
        with open(path, "rb") as f:
            blob = f.read()
        data = [d for n, d in ar_members(blob, path) if n.startswith("data.tar")]
        if len(data) != 1:
            fail(f"{path} has no data.tar")
        with tarfile.open(fileobj=io.BytesIO(data[0]), mode="r:*") as tar:
            for member in tar.getmembers():
                rel = member.name.lstrip("./")
                if not rel.startswith(PREFIX):
                    continue
                rel = rel[len(PREFIX):]
                if not rel or ".." in rel.split("/"):
                    continue
                if member.issym():
                    links[rel] = member.linkname
                elif member.isfile():
                    with tar.extractfile(member) as source:
                        files[rel] = source.read()
    return files, links


def lookup(files, links, rel):
    for _ in range(8):
        if rel in files:
            return files[rel]
        if rel not in links:
            break
        target = links[rel]
        rel = os.path.normpath(os.path.join(os.path.dirname(rel), target)).replace("\\", "/") if not target.startswith("/") else target.lstrip("/")
    fail(f"the packages have no {rel}")


def sections(data):
    shoff, = struct.unpack_from("<Q", data, 0x28)
    shentsize, shnum, shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    found = []
    for i in range(shnum):
        name, kind, flags, addr, off, size, link, info, align, entsize = struct.unpack_from("<IIQQQQIIQQ", data, shoff + i * shentsize)
        found.append(dict(type=kind, off=off, size=size, link=link))
    return found


def rename_libraries(data):
    """Renames RENAME's library names in the string tables of the dynamic section and the version needs (same length or
    shorter, NUL padded). Returns how many strings were changed."""
    if data[:4] != b"\x7fELF" or data[4] != 2:
        fail("not a 64-bit ELF file")
    found = sections(data)
    tables = {found[s["link"]]["off"]: found[s["link"]] for s in found if s["type"] in (6, 0x6FFFFFFE)}  # SHT_DYNAMIC, SHT_GNU_verneed
    changed = 0
    for table in tables.values():
        lo, hi = table["off"], table["off"] + table["size"]
        for old, new in RENAME.items():
            pattern = old + b"\0"
            i = data.find(pattern, lo, hi)
            while i >= 0:
                if i == lo or data[i - 1] == 0:  # a whole string, not the end of a longer one
                    data[i:i + len(pattern)] = new + b"\0" * (len(pattern) - len(new))
                    changed += 1
                i = data.find(pattern, i + 1, hi)
    return changed


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)


def default_ndk():
    sdk = os.environ.get("ANDROID_HOME") or "F:/Android/Sdk"
    root = os.path.join(sdk, "ndk")
    versions = sorted((d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d))),
                      key=lambda v: [int(p) if p.isdigit() else 0 for p in v.split(".")]) if os.path.isdir(root) else []
    if not versions:
        fail(f"no NDK in {root}: give --ndk")
    return os.path.join(root, versions[-1])


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--debs", required=True, help="folder with the Termux packages")
    parser.add_argument("--out", required=True, help="folder to make libs/ and files/ in")
    parser.add_argument("--ndk", help="Android NDK folder (default: the newest in the SDK)")
    parser.add_argument("--download", action="store_true", help="fetch missing packages from packages.termux.dev")
    args = parser.parse_args()

    ndk = args.ndk or default_ndk()
    prebuilt = os.path.join(ndk, "toolchains", "llvm", "prebuilt")
    hosts = os.listdir(prebuilt) if os.path.isdir(prebuilt) else []
    if len(hosts) != 1:
        fail(f"{prebuilt}: expected one host folder, found {hosts}")
    toolchain = os.path.join(prebuilt, hosts[0])
    sysroot = os.path.join(toolchain, "sysroot")
    ndk_resource = os.path.join(toolchain, "lib", "clang", CLANG)
    if not os.path.isdir(ndk_resource):
        fail(f"the NDK's clang is not {CLANG} ({ndk_resource} is missing): Termux's clang {CLANG} needs builtins of the same version")
    ndk_version = os.path.basename(os.path.normpath(ndk))

    if os.path.exists(args.out) and os.listdir(args.out):
        if not os.path.exists(os.path.join(args.out, MARKER)):
            fail(f"{args.out} is not empty and was not made by this script")
        shutil.rmtree(args.out)
    libs = os.path.join(args.out, "libs")
    files_dir = os.path.join(args.out, "files")
    licenses = os.path.join(libs, "licenses")

    files, links = read_packages(fetch_packages(args.debs, args.download))

    for rel, name in LIBS.items():
        data = bytearray(lookup(files, links, rel))
        changed = rename_libraries(data)
        write(os.path.join(libs, name), bytes(data))
        print(f"{name:20s} {len(data):>10d} bytes, {changed} library names renamed")

    include = f"lib/clang/{CLANG}/include/"
    headers = [rel for rel in files if rel.startswith(include)]
    if not headers:
        fail(f"the packages have no {include}")
    for rel in headers:
        write(os.path.join(files_dir, "resource", "include", rel[len(include):]), files[rel])
    for rel in ("lib/linux/libclang_rt.builtins-aarch64-android.a", "lib/linux/aarch64/libunwind.a"):
        source = os.path.join(ndk_resource, rel)
        if not os.path.exists(source):
            fail(f"{source} is missing")
        os.makedirs(os.path.dirname(os.path.join(files_dir, "resource", rel)), exist_ok=True)
        shutil.copyfile(source, os.path.join(files_dir, "resource", rel))
    shutil.copytree(os.path.join(sysroot, "usr", "include"), os.path.join(files_dir, "sysroot", "usr", "include"))
    for name in SYSROOT_FILES:
        source = os.path.join(sysroot, SYSROOT_LIB, name)
        if not os.path.exists(source):
            fail(f"{source} is missing")
        os.makedirs(os.path.join(files_dir, "sysroot", SYSROOT_LIB), exist_ok=True)
        shutil.copyfile(source, os.path.join(files_dir, "sysroot", SYSROOT_LIB, name))

    for rel, name in PACKAGE_LICENSES.items():
        write(os.path.join(licenses, name), lookup(files, links, rel))
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "licenses")
    for name in REPO_LICENSES:
        shutil.copyfile(os.path.join(here, name), os.path.join(licenses, name))
    for source, name in ((os.path.join(toolchain, "NOTICE"), "android-ndk-toolchain-NOTICE.txt"),
                         (os.path.join(sysroot, "NOTICE"), "android-ndk-sysroot-NOTICE.txt")):
        if not os.path.exists(source):
            fail(f"{source} is missing")
        shutil.copyfile(source, os.path.join(licenses, name))
    write(os.path.join(licenses, "README.txt"), README.format(clang=CLANG, ndk=ndk_version).encode())

    count = sum(len(f) for _, _, f in os.walk(files_dir))
    with open(os.path.join(args.out, MARKER), "w", newline="\n") as f:
        f.write(f"python android/make_compiler.py, NDK {ndk_version}\n")
    print(f"made {libs} ({len(LIBS)} libraries, {len(os.listdir(licenses))} license files) and {files_dir} ({count} files)")


if __name__ == "__main__":
    main()

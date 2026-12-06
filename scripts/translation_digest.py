#!/usr/bin/env python3
"""The digest of a folder of translated code, as the Android app logs it after it translates the game's program from the disc
(host/android_main.cpp, translate_from_disc: "[game] translated ... digest <hex>"): FNV-1a 64 over each file's name, a zero byte
and its bytes, the files by name. The app's translation is port.sh's for the program alone, so this gives the same number for

    eerecomp <elf> --entries <the APK's src/game/entries.txt> --toggles games/<game>/toggles.txt --out <folder>

usage: translation_digest.py <folder>
"""
import os
import sys


def digest(folder):
    h = 0xCBF29CE484222325
    files = 0
    size = 0
    for name in sorted(os.listdir(folder)):
        if name.startswith('.'):
            continue
        with open(os.path.join(folder, name), 'rb') as f:
            data = f.read()
        for b in name.encode() + b'\0' + data:
            h = ((h ^ b) * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
        files += 1
        size += len(data)
    return h, files, size


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    h, files, size = digest(sys.argv[1])
    print(f'{files} files, {size / 1e6:.1f} MB, digest {h:016x}')

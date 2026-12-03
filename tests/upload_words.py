"""Uploads into graphics memory in every pixel format (tests/upload_words.cpp), no game needed.

Runs the test program with the software renderer (the answer) and with the drawing program: as it is, with the uploads a word per thread
(PS2_GPU_UPLOAD_WORDS) and the joined commands (PS2_GPU_UPLOAD_JOIN) each turned off, with non-atomic memory access (PS2_GPU_NONATOMIC=1, as on
Android), and at twice the resolution. Every run must print the software renderer's lines. Prints "upload words: 0 failed" when all is well.

    python tests/upload_words.py [build/native-ffx/ps2uploadwordstest.exe]
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUNS = [
    ('software', {'PS2_GS': 'software'}),
    ('gpu', {}),
    ('gpu, one thread per pixel', {'PS2_GPU_UPLOAD_WORDS': '0'}),
    ('gpu, not joined', {'PS2_GPU_UPLOAD_JOIN': '0'}),
    ('gpu, non-atomic', {'PS2_GPU_NONATOMIC': '1'}),
    ('gpu, non-atomic, one thread per pixel', {'PS2_GPU_NONATOMIC': '1', 'PS2_GPU_UPLOAD_WORDS': '0'}),
    ('gpu, non-atomic, scale 2', {'PS2_GPU_NONATOMIC': '1', 'PS2_SCALE': '2'}),
    ('gpu, pixels in arrival order', {'PS2_GPU_UPLOAD_BLOCKS': '0'}),
]


def main():
    exe = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, 'build', 'native-ffx', 'ps2uploadwordstest.exe')
    answer = None
    failed = 0
    for name, extra in RUNS:
        env = dict(os.environ)
        for key in ('PS2_GS', 'PS2_GPU_UPLOAD_WORDS', 'PS2_GPU_UPLOAD_JOIN', 'PS2_GPU_NONATOMIC', 'PS2_SCALE', 'PS2_GPU_UPLOAD_BLOCKS'):
            env.pop(key, None)
        env.update(extra)
        r = subprocess.run([exe], capture_output=True, text=True, env=env, timeout=600)
        lines = r.stdout.splitlines()
        if r.returncode or not lines:
            print(f'{name}: exit {r.returncode}, {len(lines)} lines\n' + r.stderr[-3000:])
            failed += 1
            continue
        if answer is None:
            answer = lines
            print(f'{name}: {len(lines)} cases')
            continue
        wrong = [f'  {a}  !=  {b}' for a, b in zip(answer, lines) if a != b]
        if len(lines) != len(answer):
            wrong.append(f'  {len(lines)} lines, not {len(answer)}')
        failed += 1 if wrong else 0
        print(f'{name}: ' + ('same' if not wrong else f'{len(wrong)} different\n' + '\n'.join(wrong[:12])))
    print(f'upload words: {failed} failed')
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())

"""FFX-2 Dual's placeholder launcher icon: "X-2" and "DUAL" in white on deep blue, drawn here (no art from the game).

    python -I android/games/ffx2/make_icon.py

Writes android/games/ffx2/res: mipmap-*/ic_launcher_foreground.png (the adaptive icon's 108 dp layer, the text inside the 66 dp
safe circle), mipmap-*/ic_launcher.png (a rounded square, for launchers without adaptive icons), and values/icon.xml (the
background colour). android/build_apk.ps1 -Game ffx2 lays this folder over android/res. The font is Pillow's own (Aileron).
"""
import os

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "res")
BG = (27, 20, 64)
TEXT = (255, 255, 255)
SUB = (190, 180, 240)
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def draw_text(img, box, scale):
    """The two lines centred in box (left, top, right, bottom); scale: pixels per dp."""
    d = ImageDraw.Draw(img)
    left, top, right, bottom = box
    width, height = right - left, bottom - top
    big = ImageFont.load_default(round(height * 0.46))
    small = ImageFont.load_default(round(height * 0.16))
    stroke = max(1, round(scale * 0.9))
    b1 = d.textbbox((0, 0), "X-2", font=big, stroke_width=stroke)
    b2 = d.textbbox((0, 0), "D U A L", font=small)
    gap = height * 0.06
    total = (b1[3] - b1[1]) + gap + (b2[3] - b2[1])
    y = top + (height - total) / 2
    d.text((left + (width - (b1[2] - b1[0])) / 2 - b1[0], y - b1[1]), "X-2", font=big, fill=TEXT, stroke_width=stroke, stroke_fill=TEXT)
    y += (b1[3] - b1[1]) + gap
    d.text((left + (width - (b2[2] - b2[0])) / 2 - b2[0], y - b2[1]), "D U A L", font=small, fill=SUB)


def main():
    for name, scale in DENSITIES.items():
        folder = os.path.join(RES, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        # the adaptive layer: 108 dp, the text in the middle 66 dp (the safe circle), drawn at 4x and scaled down for smooth edges
        size = round(108 * scale)
        big = Image.new("RGBA", (size * 4, size * 4), (0, 0, 0, 0))
        safe = 66 * scale * 4
        inset = (size * 4 - safe) / 2 + safe * 0.12
        draw_text(big, (inset, inset, size * 4 - inset, size * 4 - inset), scale * 4)
        big.resize((size, size), Image.LANCZOS).save(os.path.join(folder, "ic_launcher_foreground.png"))
        # the plain icon: 48 dp, a rounded square
        size = round(48 * scale)
        big = Image.new("RGBA", (size * 4, size * 4), (0, 0, 0, 0))
        ImageDraw.Draw(big).rounded_rectangle((0, 0, size * 4 - 1, size * 4 - 1), radius=size * 4 * 0.18, fill=BG + (255,))
        pad = size * 4 * 0.16
        draw_text(big, (pad, pad, size * 4 - pad, size * 4 - pad), scale * 4 * 48 / 108)
        big.resize((size, size), Image.LANCZOS).save(os.path.join(folder, "ic_launcher.png"))
    os.makedirs(os.path.join(RES, "mipmap-anydpi-v26"), exist_ok=True)
    with open(os.path.join(RES, "mipmap-anydpi-v26", "ic_launcher.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<!-- FFX-2 Dual\'s launcher icon (android/games/ffx2/make_icon.py): the text on the background colour -->\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@color/ffx2_icon_background" />\n'
                '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
                '</adaptive-icon>\n')
    os.makedirs(os.path.join(RES, "values"), exist_ok=True)
    with open(os.path.join(RES, "values", "icon.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
                '    <color name="ffx2_icon_background">#%02X%02X%02X</color>\n</resources>\n' % BG)
    print("wrote", RES)


main()

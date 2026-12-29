"""Render synthetic inspection forms locally. No external documents."""

import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont
from scenario import DOCS, SCANS


def render(text, target, font, size):
    image = Image.new("RGB", (1600, 1400), "white")
    face = ImageFont.truetype(str(font), size)
    for i, line in enumerate(text.splitlines()):
        ImageDraw.Draw(image).text((100, 110 + i * 180), line, font=face, fill="black")
    image.save(target)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--font", default="C:/Windows/Fonts/msyh.ttc")
    p.add_argument("--output", type=Path, default=Path(".m2/m20"))
    args = p.parse_args()
    args.output.mkdir(exist_ok=True, parents=True)
    for name in sorted(SCANS):
        for size in (44, 50, 56, 62):
            render(DOCS[name][1], args.output / f"{name}{size}.png", args.font, size)

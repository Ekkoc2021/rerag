"""Generate synthetic, reproducible image fixtures. Run with the parser's dev dependencies."""

import argparse
from pathlib import Path

from fpdf import FPDF
from PIL import Image, ImageDraw, ImageFont


def generate(folder, font):
    folder.mkdir(parents=True, exist_ok=True)
    page = Image.new("RGB", (1550, 1900), "white")
    draw = ImageDraw.Draw(page)
    face = ImageFont.truetype(str(font), 62)
    for i, line in enumerate(
        ["星桥设备巡检记录", "设备编号 ZX702", "维护周期 45 天", "维护费用 350 GEL"]
    ):
        draw.text((130, 146 + 160 * i), line, font=face, fill="black")
    page.save(folder / "device.png")
    page.save(folder / "device.jpg", quality=92)
    empty = Image.new("RGB", (900, 1200), "white")
    empty.save(folder / "blank.png")
    for name in ("scan", "mixed", "native", "blank-last"):
        pdf = FPDF(unit="pt")
        pdf.set_font("Helvetica", size=12)
        if name != "scan":
            pdf.add_page()
            pdf.text(60, 85, "Maintenance notice. Ticket AB912.")
        if name != "native":
            pdf.add_page()
            pdf.image(empty if name == "blank-last" else page, 24, 32, 545, 688)
            if name == "mixed":
                pdf.text(200, 800, "Page 2")
        pdf.output(folder / (name + ".pdf"))


def relation(folder, font, size):
    folder.mkdir(parents=True, exist_ok=True)
    image = Image.new("RGB", (1600, 680), "white")
    face = ImageFont.truetype(str(font), size)
    for i, sentence in enumerate(
        ["远帆阅览室配备海棠打印机。", "海棠打印机归属文印中心。"]
    ):
        ImageDraw.Draw(image).text(
            (90, 100 + i * 158), sentence, font=face, fill="black"
        )
    image.save(folder / "relation.png")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--font", default="C:/Windows/Fonts/msyh.ttc")
    parser.add_argument("--folder", type=Path, default=Path(".m2/s19/fixtures"))
    parser.add_argument("--relation", action="store_true")
    parser.add_argument("--size", type=int, default=60)
    args = parser.parse_args()
    if args.relation:
        relation(args.folder, args.font, args.size)
    else:
        generate(args.folder, args.font)

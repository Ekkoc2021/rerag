"""Render deterministic OCR/line-detection test inputs. No labels are embedded in filenames or metadata."""

from PIL import Image, ImageDraw, ImageFont


def draw(number, swap_relay, swap_team, fault):
    image = Image.new("RGB", (1000, 456), "white")
    pen = ImageDraw.Draw(image)
    font = ImageFont.truetype("/fonts/NotoSansCJK-Regular.ttc", 54)
    for col, left in enumerate((46, 410, 774)):
        flip = (False, swap_relay, swap_team)[col]
        for j in (0, 1):
            y = 110 + 226 * j + ((0, 34, -10)[col])
            label = (1000, 3000, 8000)[col] + 1 + (1 - j if flip else j)
            pen.rectangle(
                (left, y - 56, left + 180, y + 56), outline="#086889", width=5
            )
            pen.text((left + 90, y), str(label), font=font, fill="black", anchor="mm")
            if col < 2:
                end = y + (34, -44)[col]
                x = left + 180
                pts = [(x, y), (x + 90, y), (x + 90, end), (left + 364, end)]
                if fault == "broken" and col == 0 and j == 0:
                    pts = pts[:2]
                pen.line(pts, fill="#bb3820", width=5)
    if fault == "joined":
        pen.line(((680, 123), (680, 328)), fill="#bb3820", width=5)
    image.save(f"/output/p{number}.png")


if __name__ == "__main__":
    for n, config in enumerate(
        [
            (0, 0, None),
            (0, 1, None),
            (1, 0, None),
            (1, 1, None),
            (0, 0, "broken"),
            (0, 0, "joined"),
        ]
    ):
        draw(n, *config)

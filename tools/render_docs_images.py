#!/usr/bin/env python3
"""Draw the LuxStride README banner with Pillow and local TrueType fonts."""

import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

from icons import ROOT, render_icon

BANNER = ROOT / "docs/images/banner.png"
WIDTH, HEIGHT = 1280, 420
SCALE = 2


def load_font(path, default, size):
    try:
        return ImageFont.truetype(str(path or default), size * SCALE)
    except OSError as error:
        raise SystemExit(f"Install DejaVu Sans or supply a font file for {path or default}.") from error


def render(sans=None, bold=None):
    image = Image.new("RGBA", (WIDTH * SCALE, HEIGHT * SCALE), "#0b0e1d")
    accents = Image.new("RGBA", image.size)
    glow = ImageDraw.Draw(accents)

    def bounds(x1, y1, x2, y2):
        return tuple(round(n * SCALE) for n in (x1, y1, x2, y2))

    glow.ellipse(bounds(-100, 20, 380, 440), fill=(134, 68, 27, 92))
    glow.ellipse(bounds(115, -135, 525, 280), fill=(25, 104, 147, 103))
    glow.ellipse(bounds(1080, 175, 1450, 525), fill=(26, 94, 133, 81))
    image.alpha_composite(accents.filter(ImageFilter.GaussianBlur(72 * SCALE)))
    draw = ImageDraw.Draw(image)

    def line(coords, fill):
        draw.line([(round(x * SCALE), round(y * SCALE)) for x, y in coords], fill=fill, width=SCALE)

    def text(x, y, value, face, fill):
        draw.text((x * SCALE, y * SCALE), value, font=face, fill=fill, anchor="lt")

    for inset in range(0, 121, 30):
        line([(0, 127 + inset), (135 + inset, 127 + inset), (262 + inset, 0)], "#20293e")
        line([(1063 + inset, HEIGHT), (WIDTH, 203 + inset)], "#1e344a")
    line([(0, 301), (96, 301), (204, 193)], "#453349")
    line([(0, 325), (115, 325), (230, 210)], "#362e44")
    line([(372, 48), (372, 372)], "#283246")

    emblem = render_icon(272 * SCALE)
    image.alpha_composite(emblem, dest=(52 * SCALE, 74 * SCALE))

    hero = load_font(bold, "DejaVuSans-Bold.ttf", 88)
    subtitle = load_font(sans, "DejaVuSans.ttf", 24)
    number = load_font(bold, "DejaVuSans-Bold.ttf", 27)
    caption = load_font(sans, "DejaVuSans.ttf", 15)
    text(421, 88, "LuxStride", hero, "#f8f5ef")
    draw.rounded_rectangle(bounds(422, 190, 455, 193), radius=2 * SCALE, fill="#ffbd62")
    draw.rounded_rectangle(bounds(461, 190, 477, 193), radius=2 * SCALE, fill="#81ddeb")
    text(421, 211, "Bit-Exact Lighting Engine Optimizer for Minecraft 26.3", subtitle, "#c3cede")

    metrics = (
        ("1.66×", "Cold Chunk Lighting", "#ffd28b"),
        ("1.65×", "Sky Flood", "#9ce9f4"),
        ("100%", "Vanilla Parity", "#e1e8f8"),
    )
    for i, (value, label, color) in enumerate(metrics):
        x = 421 + i * 212
        draw.rounded_rectangle(bounds(x, 268, x + 196, 343), radius=9 * SCALE,
                               fill="#141d30", outline="#2d3a51", width=SCALE)
        text(x + 15, 280, value, number, color)
        text(x + 15, 314, label, caption, "#b6c4d8")

    draw.rectangle(bounds(0, 0, WIDTH - 0.5, HEIGHT - 0.5), outline="#283549", width=SCALE)
    return image.convert("RGB").resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sans-font", type=Path)
    parser.add_argument("--bold-font", type=Path)
    args = parser.parse_args()
    BANNER.parent.mkdir(parents=True, exist_ok=True)
    render(args.sans_font, args.bold_font).save(BANNER, optimize=True)
    print(BANNER.relative_to(ROOT))


if __name__ == "__main__":
    main()

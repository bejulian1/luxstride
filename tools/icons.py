#!/usr/bin/env python3
"""Draw the LuxStride prism icon with Pillow."""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parents[1]
ICON = ROOT / "src/main/resources/assets/luxstride/icon.png"


def render_icon(size=512):
    # Compose in a 256-unit coordinate system and downsample the hard edges.
    scale = 4
    width = 256 * scale
    image = Image.new("RGBA", (width, width), "#0a0d1c")
    draw = ImageDraw.Draw(image)

    def point(x, y):
        return round(x * scale), round(y * scale)

    def polygon(points, color):
        draw.polygon([point(x, y) for x, y in points], fill=color)

    def line(points, color, weight=1):
        draw.line([point(x, y) for x, y in points], fill=color, width=round(weight * scale))

    # A soft pool of color behind the hard edges of the optical path.
    bloom = Image.new("RGBA", image.size)
    glow = ImageDraw.Draw(bloom)
    glow.ellipse((*point(22, 86), *point(147, 189)), fill=(179, 81, 21, 102))
    glow.ellipse((*point(103, 70), *point(228, 174)), fill=(19, 112, 157, 112))
    image.alpha_composite(bloom.filter(ImageFilter.GaussianBlur(35 * scale)))

    draw.rounded_rectangle((*point(3, 3), *point(253, 253)), radius=36 * scale,
                           outline="#30374d", width=scale)
    line([(19, 196), (71, 196), (171, 96), (236, 96)], "#222940")
    line([(19, 214), (80, 214), (158, 136), (236, 136)], "#1d2940")
    line([(20, 95), (76, 95), (95, 76)], "#25293b")
    line([(166, 188), (185, 169), (236, 169)], "#203047")

    # Incoming amber light and the two refracted paths.
    polygon([(19, 142), (44, 127), (105, 127), (88, 151), (19, 151)], "#ed9e3d")
    polygon([(19, 142), (44, 127), (105, 127), (94, 137), (36, 137)], "#ffe3a0")
    polygon([(40, 167), (49, 160), (86, 160), (80, 167)], "#b46e3b")
    polygon([(137, 114), (174, 76), (237, 76), (219, 94), (178, 94), (157, 115)], "#3bcade")
    polygon([(170, 80), (174, 76), (237, 76), (230, 83), (177, 83), (146, 114), (137, 114)],
            "#bafaff")
    polygon([(156, 128), (184, 111), (225, 111), (211, 125), (188, 125), (163, 147)], "#2d8fb3")

    # A single faceted prism silhouette keeps the mark legible at menu sizes.
    nose, shoulder, heel, tip = (143, 47), (181, 128), (83, 203), (75, 141)
    ridge = (126, 130)
    polygon([nose, shoulder, heel, tip], "#ffd482")
    polygon([nose, ridge, tip], "#fff1be")
    polygon([tip, ridge, heel], "#ffb74f")
    polygon([nose, shoulder, ridge], "#cffcff")
    polygon([ridge, shoulder, heel], "#38bfd1")
    polygon([ridge, heel, (122, 169), (154, 143)], "#2795b6")
    line([nose, shoulder, heel, tip, nose], "#bff8f8", 1.4)
    line([nose, ridge, tip], "#ffffff", 1.6)

    mask = Image.new("L", image.size)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, width - 1, width - 1), radius=41 * scale, fill=255)
    image.putalpha(mask)
    return image.resize((size, size), Image.Resampling.LANCZOS)


def main():
    ICON.parent.mkdir(parents=True, exist_ok=True)
    render_icon().save(ICON, optimize=True)
    print(ICON.relative_to(ROOT))


if __name__ == "__main__":
    main()

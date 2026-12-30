"""Generates KOY SHARE high-resolution application icon (.ico and .png)."""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw


def generate_icons(out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    size = 512
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    # Rounded gradient-like blue squircle
    for y in range(size):
        t = y / (size - 1)
        r = int(56 * (1 - t) + 28 * t)
        g = int(163 * (1 - t) + 108 * t)
        b = int(241 * (1 - t) + 224 * t)
        draw.line([(0, y), (size, y)], fill=(r, g, b, 255))

    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle([16, 16, size - 16, size - 16], radius=128, fill=255)
    base = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    base.paste(img, (0, 0), mask)

    # Paper-plane emblem
    d = ImageDraw.Draw(base)
    plane = [
        (int(size * 0.20), int(size * 0.50)),
        (int(size * 0.80), int(size * 0.24)),
        (int(size * 0.58), int(size * 0.80)),
        (int(size * 0.44), int(size * 0.56)),
    ]
    d.polygon(plane, fill=(255, 255, 255, 255))

    png_path = out_dir / "koy_share.png"
    ico_path = out_dir / "koy_share.ico"
    base.save(png_path, format="PNG")
    base.save(
        ico_path,
        format="ICO",
        sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )
    print(f"Generated {png_path} and {ico_path}")


if __name__ == "__main__":
    here = Path(__file__).resolve().parent
    generate_icons(here / "assets")

"""Compose Blender's two case illustrations into one annotated preview."""

import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parent / "output")
    args = parser.parse_args()
    output = args.output.resolve()
    canvas = Image.new("RGB", (1600, 1030), "#f6f5f1")
    draw = ImageDraw.Draw(canvas)
    font_dir = Path("C:/Windows/Fonts")

    def font(size, bold=False):
        path = font_dir / ("segoeuib.ttf" if bold else "segoeui.ttf")
        if path.is_file():
            return ImageFont.truetype(str(path), size)
        return ImageFont.load_default()

    draw.text((65, 28), "Raspberry AC wall case", font=font(40, True), fill="#202c31")
    draw.text((65, 84), "Pi 3 B+ + Adafruit 5990  |  104 × 108 × 42.4 mm", font=font(25), fill="#4b585b")
    positions = [("assembled-render.png", 0, "Mounted on the wall"),
                 ("interior-render.png", 800, "Cover removed")]
    for file, x, title in positions:
        source = Image.open(output / file).convert("RGBA").resize((800, 800), Image.Resampling.LANCZOS)
        canvas.paste(source, (x, 155), source)
        draw.text((x+65, 145), title, font=font(27, True), fill="#202c31")
    draw.text((65, 970), "Front + side IR openings · Vented cover · Rear wall keyholes", font=font(23), fill="#334b52")
    draw.text((865, 970), "M2 transceiver posts · M2.5 Pi posts · M3 cover screws", font=font(23), fill="#334b52")
    canvas.save(output / "case-preview.png")
    # Keep the uncomposited images available for closer inspection.
    print(output / "case-preview.png")


if __name__ == "__main__":
    main()

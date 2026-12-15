"""Lay out the Blender CAD views and labels on one preview sheet."""
import argparse
import json
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter

HERE = Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("folder", type=Path, help="Blender image folder")
parser.add_argument("--fonts", type=Path, default=Path("C:/Windows/Fonts"))
args = parser.parse_args()
model = json.loads((HERE / "output" / "validation.json").read_text(encoding="utf-8"))["dimensions"]
w, h, d = model["size"]

ink = "#142e34"
muted = "#455e64"
teal = "#006963"
canvas = Image.new("RGB", (1920, 1180), "#fafaf7")
draw = ImageDraw.Draw(canvas)
draw.rectangle((0, 0, 1040, 1180), fill="#e1e9e9")
for y in range(1180):
    t = min(1., (y / 920) ** 2)
    draw.line((0, y, 1040, y), fill=(223 + round(11 * t), 233 + round(6 * t), 234 + round(3 * t)))


def label(x, y, caption, size=30, color=ink, face="seguisb", anchor="lt"):
    font = ImageFont.truetype(str(args.fonts / (face + ".ttf")), size)
    draw.text((x, y), caption, fill=color, font=font, anchor=anchor)


def view(name, x, y, width):
    photo = Image.open(args.folder / (name + ".png")).convert("RGBA")
    photo = photo.resize((width, round(width * photo.height / photo.width)), Image.Resampling.LANCZOS)
    canvas.paste(photo, (x, y), photo)


def shadow(points, blur, strength):
    mask = Image.new("L", canvas.size)
    ImageDraw.Draw(mask).polygon(points, fill=strength)
    canvas.paste("#233739", (0, 0, *canvas.size), mask.filter(ImageFilter.GaussianBlur(blur)))


def leader(x, y, end, text):
    draw.line((x, y, end, y), fill=teal, width=3)
    draw.ellipse((x - 8, y - 8, x + 8, y + 8), fill=teal, outline="#fffefa", width=3)
    label(end + 16, y, text, 28, ink, anchor="lm")


label(69, 58, "ESP32 AC shelf case", 72, ink, "segoeuib")
label(73, 155, f"{w} mm wide   ×   {h} mm high   ×   {d} mm deep", 33, muted, "segoeui")
shadow([(173, 892), (458, 788), (913, 944), (637, 1041)], 48, 62)
shadow([(221, 909), (439, 852), (886, 957), (625, 1031)], 14, 86)
view("shelf", 0, 163, 1090)

# The +X axis projects slightly downward in this view.
draw.line((860, 850, 973, 888), fill=teal, width=7)
draw.polygon([(994, 895), (965, 869), (955, 900)], fill=teal)
label(72, 1082, "Point the teal side toward the AC unit.", 38, teal)

label(1100, 70, "Inside the case", 46)
view("open", 1065, 135, 572)
leader(1458, 318, 1646, "ESP32")
leader(1251, 494, 1646, "DHT22 sensor")
leader(1540, 555, 1646, "IR slide")
draw.line((1100, 700, 1858, 700), fill="#cad6d6", width=2)
label(1100, 749, "Snap-fit lid and IR slide", 43)
view("clips", 1081, 799, 378)
view("slide", 1488, 797, 383)
label(1265, 1112, "Four concealed clips", 27, muted, anchor="mt")
label(1680, 1112, "Two M2 × 8 mm screws", 27, muted, anchor="mt")
canvas.save(HERE / "preview.png")

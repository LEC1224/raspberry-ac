"""Compose actual mesh renders and the measured-height budget into a preview."""
import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont


def preview_font(size, bold=False):
    """Find a scalable UI font on Windows, Linux or macOS."""
    candidates = [
        "C:/Windows/Fonts/" + ("segoeuib.ttf" if bold else "segoeui.ttf"),
        "/usr/share/fonts/truetype/dejavu/" + ("DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"),
        "/System/Library/Fonts/Supplemental/" + ("Arial Bold.ttf" if bold else "Arial.ttf"),
        "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf",
    ]
    for candidate in candidates:
        try:
            return ImageFont.truetype(candidate, size)
        except OSError:
            continue
    # Pillow 10.1+ supports scalable default text even in a minimal container.
    try:
        return ImageFont.load_default(size=size)
    except TypeError:
        return ImageFont.load_default()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parent/"output")
    args = parser.parse_args()
    out = args.output.resolve()
    meta = json.loads((out/"validation.json").read_text(encoding="utf-8"))
    width,height,depth = meta["assembled_dimensions_mm"]
    wire_height = meta["gpio_wire_height_measured_mm"]
    change = meta["comparison_to_v1"]
    canvas = Image.new("RGB",(1600,1260),"#f5f5f1")
    draw = ImageDraw.Draw(canvas)
    font = preview_font
    ink,muted,accent = "#203b42","#50636a","#267a7a"
    draw.text((55,28),"Raspberry AC · compact revision 2",font=font(40,True),fill=ink)
    draw.text((55,88),f"{width:g} × {height:g} × {depth:g} mm  |  Pi 3 B+ + Adafruit 5990  |  Existing Dupont connections",font=font(24),fill=muted)
    panels = [("assembled-render.png","Closed case","Front IR window faces the heat pump"),
              ("interior-render.png","Inside the base","Pi, heatsink allowance and shorter posts"),
              ("lid-interior-render.png","Inside the lid","IR board screws onto two lid bosses")]
    for i,(filename,title,note) in enumerate(panels):
        x = 20+i*530
        draw.text((x+30,158),title,font=font(26,True),fill=ink)
        if i == 2:
            draw.rectangle((x,198,x+525,723),fill="#e4e8e6")
        source = Image.open(out/filename).convert("RGBA")
        source.thumbnail((525,525),Image.Resampling.LANCZOS)
        canvas.paste(source,(x,198),source)
        draw.text((x+30,736),note,font=font(20),fill=muted)
    draw.line((55,770,1545,770),fill="#cbd6d2",width=2)
    draw.text((55,797),"Smaller in every direction",font=font(30,True),fill=ink)
    draw.text((55,842),f"{change['footprint_reduction_percent']:.0f}% less wall area · {change['bounding_volume_reduction_percent']:.0f}% less box volume",font=font(23),fill=accent)
    # Equal-scale front outlines, both aligned at their bottom-left.
    scale,bottom,left = 2.1,1160,75
    draw.rounded_rectangle((left,bottom-108*scale,left+104*scale,bottom),radius=12,
                           fill="#e3e7e4",outline="#9baaa8",width=2)
    draw.rounded_rectangle((left,bottom-height*scale,left+width*scale,bottom),radius=10,
                           fill="#a6d2cb",outline=accent,width=3)
    draw.text((left+18,bottom-height*scale+16),"V2",font=font(26,True),fill=ink)
    draw.text((left+18,bottom-108*scale+12),"V1",font=font(24),fill=muted)
    y = 943
    for label,old,new in zip(["Width","Height","Depth"],[104,108,42.4],[width,height,depth]):
        draw.text((340,y),label,font=font(22,True),fill=ink)
        draw.text((455,y),f"{old:g} → {new:g} mm",font=font(23),fill=muted)
        y += 56
    draw.text((340,1120),"Same-scale front outlines",font=font(19),fill=muted)
    draw.text((850,797),f"Depth allows a {wire_height:g} mm wire envelope",font=font(27,True),fill=ink)
    # Height diagram: rear face = zero; the lid inner face is the height limit.
    sx0,sx1,zb,sz = 880,1490,1160,8
    def z(value):
        return zb-value*sz
    pcb_top = meta["pi_pcb_top_mm"]
    body = meta["body_depth_mm"]
    wt = pcb_top+meta["gpio_wire_height_measured_mm"]
    draw.rectangle((sx0,z(depth),sx1,z(body)),fill="#b4c7c4",outline=ink,width=2)
    draw.rectangle((sx0,z(meta["back_mm"]),sx1,zb),fill="#b4c7c4",outline=ink,width=2)
    draw.rectangle((sx0,z(body),sx0+14,z(meta["back_mm"])),fill="#b4c7c4",outline=ink,width=2)
    draw.rectangle((sx1-14,z(body),sx1,z(meta["back_mm"])),fill="#b4c7c4",outline=ink,width=2)
    draw.rectangle((920,z(pcb_top),1450,z(meta["pi_origin_mm"][2])),fill="#69a88b",outline="#23694c",width=2)
    draw.rectangle((940,z(pcb_top),958,z(meta["back_mm"])),fill="#b4c7c4")
    draw.rectangle((1410,z(pcb_top),1428,z(meta["back_mm"])),fill="#b4c7c4")
    draw.rectangle((985,z(pcb_top+12.5),1010,z(pcb_top)),fill="#303d42")
    draw.line([(997,z(pcb_top+12.5)),(997,z(wt-2)),(1010,z(wt)),(1060,z(wt))],
              fill="#b39135",width=7,joint="curve")
    draw.line((1073,z(wt),1073,z(pcb_top)),fill=accent,width=2)
    for level in [wt,pcb_top]:
        draw.line((1066,z(level),1080,z(level)),fill=accent,width=2)
    draw.text((1090,z(wt)+48),f"{wire_height:g} mm",font=font(25,True),fill=accent)
    draw.text((1090,z(wt)+81),"PCB to highest wire",font=font(19),fill=muted)
    draw.line((1125,z(body),1125,z(wt)),fill=accent,width=2)
    for level in [body,wt]:
        draw.line((1118,z(level),1132,z(level)),fill=accent,width=2)
    draw.text((1150,z(body)-4),f"{meta['gpio_lid_clearance_mm']:g} mm spare",font=font(22,True),fill=accent)
    draw.text((1030,z(depth)-32),f"{depth:g} mm total, excluding screw heads",font=font(19),fill=muted)
    draw.text((1000,z(pcb_top)+23),f"PCB top: {pcb_top:g} mm from rear",font=font(19),fill=muted)
    draw.text((850,1182),"Height diagram is schematic; flexible wires omitted in open views.",font=font(17),fill=muted)
    draw.text((55,1220),"Actual CAD meshes shown. Revision 2 print fit, cooling and mounted IR range still require a physical check.",font=font(20),fill=muted)
    canvas.save(out/"case-preview.png")
    print(out/"case-preview.png")


if __name__ == "__main__":
    main()

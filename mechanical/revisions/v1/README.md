# Raspberry AC wall case — revision 1

A configurable FDM enclosure for the project's **Raspberry Pi 3 Model B+** and
**Adafruit 5990 IR transceiver**. The rear sits against the wall; the front faces
the heat pump. Dimensions are millimetres.

![Case assembled and with its cover removed](output/case-preview.png)

## Files

- `raspberry_ac_case.scad`: editable, parametric OpenSCAD source. Select
  `assembly` or `exploded` for inspection; `base` and `lid` for printable parts.
- `output/base.stl`: rear shell, Pi standoffs, tall transceiver screw posts,
  connector openings, vents and wall keyholes.
- `output/lid.stl`: front cover, broad open IR window and locating lip. Already
  oriented with its outer face on the print bed.
- `output/fit_coupon.stl`: optional small trial of the transceiver hole pattern
  and all three screw pilot sizes.
- `wall-drilling-template.svg`: actual-size mounting template, viewed from the
  room with the top upwards. Print at **100%**, then check the **47 mm** spacing.
- `output/validation.json`: mesh and model-intersection results. Electronics
  shown in previews are reference envelopes; `hardware-reference.stl` is **not**
  a print part.

The assembled enclosure is **104 wide × 108 high × 42.4 deep**. The body is
40 mm deep, with a 2.4 mm cover, 2.4 mm walls and a 2.8 mm back. Its locating lip
has 0.30 mm clearance per side.

## Hardware

| Location | Quantity | Screw | Mounting arrangement |
| --- | ---: | --- | --- |
| Pi | 4 | M2.5 × 8 mm, pan/button head | 2.15 mm printed blind pilots; 7 mm standoffs |
| Adafruit 5990 | 2 | M2 × 8 mm, head no wider than 4 mm | 1.70 mm printed blind pilots; board underside 31 mm above the rear face |
| Front cover | 4 | M3 × 10 mm, pan/button head | 3.4 mm cover clearance holes; 2.60 mm blind pilots in the body |
| Wall | 2 | Approximately 4 mm shank, pan/button head ≤ 8.5 mm | Rear keyholes; choose length and plugs for the actual wall |
| Optional lift-off restraint | 1 | Same wall screw type | Round hole near the lower centre of the back |

Use ordinary metric machine screws. Tap the printed pilots with the matching
M2, M2.5 and M3 taps, or form the thread gently by hand if your material permits.
Do not use a power driver. The pilots are adjustable in the SCAD source, and
their fit depends on the printer. No nuts or heat-set inserts are required by
this version. Screw lengths above assume a 1.6 mm PCB and no extra washers.

The Adafruit holes are drilled **2.5 mm**, so M2 screws give clearance without
drilling the board. Their centres, relative to the PCB's lower-left origin, are
**(22.733, 2.921)** and **(22.860, 15.240)**. Preserve that small X offset.
The Pi hole pattern is **58 × 49 mm**, with nominal 2.75 mm PCB holes.

## Printing

- Suggested starting point: **PETG**, 0.4 mm nozzle, 0.20 mm layers, four
  perimeters, at least five top/bottom layers and 20–30% infill. These are design
  recommendations, not a tested printer profile.
- Print `base.stl` with its flat rear on the bed and the posts upwards. Small
  supports under the connector-opening roofs may be useful; their spans range
  up to 24 mm. Keep support out of the blind screw holes.
- Print `lid.stl` in its supplied orientation, outer face down and lip up. Its
  main geometry needs no support. The cover holes and slots extend through it.
- Print the coupon first if the printer's hole sizing is uncertain. The two
  posts on its left match the Adafruit board; the three posts on its right are
  M2, M2.5 and M3 pilots, from left to right. Trial the threads a few turns rather
  than driving long screws to the bottom without a PCB in place.
- Remove support and burrs, especially at the connector openings and locating
  lip. Keep all ventilation and optical openings clear.

There is room for the normal GPIO header and jumper connectors. Extra HATs,
tall heatsinks, unusual power-plug mouldings and additional sensors have not
been dimensioned into this revision. The side connector faces are recessed;
check your actual plugs before wall installation.

## Assembly and wall mounting

1. Before handling the existing wiring, run `sudo poweroff`, wait about
   20 seconds, then unplug the Pi's power.
2. Trial the cover, screw pilots and connector access. The matching code is
   `body_depth`, `fit_clearance`, and the three `*_pilot` parameters if adjustment
   is needed. Do not force the board to fit the posts.
3. If using the drilling template, confirm that its upper crosses are **47 mm
   apart**. Fix two suitable wall screws level at that spacing. Leave about
   **3.0–3.2 mm between the wall and the underside of each screw head**.
4. With the cover removed, pass the screw heads through the large keyhole entries
   and slide the body **down 6 mm**. The smaller upper ends then engage the screw
   shanks. If desired, install the lower screw to prevent lift-off. Final screw
   locations on the body are **(18, 98)** and **(65, 98)**; the optional lower
   screw is **(52, 6)**, measured from the lower-left rear-face origin as viewed
   from the room. Mount before fitting the boards so access is clear.
5. Screw the Pi to its four posts, components towards the room. The power/HDMI/
   audio edge goes down; USB/Ethernet goes right. Fit the microSD card and confirm
   that the left-hand access opening is usable.
6. Screw the Adafruit board to the two tall posts in the upper-right bay,
   components towards the room and its JST connector to the left. The two-hole
   edge goes right. Its front emitter and receiver align with the open front
   window; its edge emitter aligns with the right-side opening.
7. Route the four existing wires clear of screw heads and the lid lip, preserving
   the project's 3.3 V wiring. Check for pinched wires before closing the cover.
   Attach the lid with the four M3 screws.
8. Connect power. Mount with a clear line of sight, ideally around the height of
   the indoor unit's IR receiver, with the **front IR window facing that receiver**.
   Leave the top, bottom and front vents unobstructed.

Ordinary printed plastic is not assumed transparent to 940 nm IR; the optical
windows are open. The case provides no aiming joint. A different mounting height
or a wall that does not face the receiver directly may require a tilted mount
or repositioning after a range check.

## Verification limits

The exported print parts are checked for closed meshes, consistent winding,
positive volume and one connected component. The builder also checks for solid
intersections between body and cover, and between the case and the nominal
electronics envelopes. These checks do **not** verify a physical printed fit,
all solder joints, cable bends, every plug moulding, operating temperature or IR
reliability after wall mounting. A print fit and final mounted heat-pump response
remain pending. Designing the case does not change the project's existing
hardware verification status or send IR commands.

## Rebuild

Requires OpenSCAD and Python with `numpy` and `trimesh`:

```powershell
python -m pip install numpy trimesh
python mechanical/build_case.py
```

Use `--openscad PATH` if OpenSCAD is installed elsewhere. Use `--skip-mesh-check`
to export without the optional mesh library; the SCAD intersection checks still
run. Rebuilding after dimensional edits is essential. `build_case.py` reports
the default dimensions; update its dimension metadata if changing the envelope
or mounting coordinates. `render_case.py` makes the illustrations using Blender
and the same exported meshes.

## Dimension sources

- [Raspberry Pi 3 Model B+ mechanical drawing](https://datasheets.raspberrypi.com/rpi3/raspberry-pi-3-b-plus-mechanical-drawing.pdf):
  85 × 56 mm PCB, hole pattern, connector centre positions and nominal heights.
- [Adafruit 5990 Eagle PCB source](https://github.com/adafruit/Adafruit-Infrared-IR-Remote-Transceiver/blob/main/Adafruit%20Infrared%20IR%20Remote%20Transceiver.brd):
  25.4 × 17.78 mm PCB, actual mounting-hole coordinates and 2.5 mm drills,
  emitter and receiver positions. Designed by Limor Fried/Ladyada for Adafruit
  Industries; the upstream design is CC BY-SA. No upstream CAD file is bundled.
- [Adafruit 5990 product details](https://www.adafruit.com/product/5990):
  25.5 × 17.7 × 7.2 mm overall nominal product envelope, front- and side-facing
  emitters. The case uses the PCB coordinates for posts and the overall height
  for clearance.

These sources were inspected on 2026-10-12. See the current project README for
hardware and wiring. This historical revision has different screw lengths and
board placement from V2; do not mix parts from the two revisions.

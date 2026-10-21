# Raspberry AC wall case — compact revision 2

**94 wide × 72 high × 31 deep mm**, excluding protruding screw heads. This revision
uses prototype V1 photos and an **18 mm measurement from the Pi PCB top to
the highest Dupont connector/wire bend**. It retains standard FDM printing,
metric screws, the Pi 3 B+ and Adafruit 5990, and the existing headers and wires.

![Actual CAD meshes and height budget](output/case-preview.png)

## What changed

| | V1 | V2 | Reduction |
| --- | ---: | ---: | ---: |
| Width | 104 mm | 94 mm | 9.6% |
| Height | 108 mm | 72 mm | 33.3% |
| Depth | 42.4 mm | 31 mm | 26.9% |
| Wall footprint | 112.3 cm² | 67.7 cm² | 39.7% |
| Bounding box volume | 476.2 cm³ | 209.8 cm³ | 55.9% |

The **IR board screws onto two bosses inside the removable lid**, over a low
component area of the Pi. That eliminates the separate bay and its tall posts.
The IR components face the room through an open optical window. The side emitter
points left, above the heatsink, towards a second opening. A clear centre path
does not establish a full unobstructed beam angle or installed IR range.

The Pi sits on 4.5 mm posts above a 2.4 mm back. Its PCB top is 8.5 mm from the
rear face; the lid's inner face is at 29 mm. This leaves **20.5 mm above the PCB:
18 mm for the measured connectors/wires plus 2.5 mm nominal clearance**. Route
wires gently along the GPIO edge. The depth does not require different headers
or sharply folding wires at their sockets.

The supplied model includes a **20 × 21 × 12 mm heatsink keepout** above the Pi,
estimated conservatively from the prototype photos; it is not a measured
heatsink. The IR board is beside that keepout, with at least 2 mm horizontal
separation. Top/bottom/front vents remain; the smaller enclosure still needs a
temperature check in use. Two small cable-tie loops sit beyond the GPIO edge for
optional cable tidying. Do not pull the service loop tight.

## Print files

- **`raspberry-ac-wall-case-v2.zip`**: complete print bundle and editable source.
- **`output/base.stl`**: compact rear shell, Pi posts, wall keyholes and tie loops.
- **`output/lid.stl`**: matching ventilated cover with two IR mounting bosses.
  Already oriented with its outer face on the bed.
- **`output/pi_screw_spacers.stl`**: four separate 2 mm spacers to reuse the
  original M2.5 × 8 Pi screws. Print all four if using those screws.
- `output/fit_coupon.stl`: optional trial of the IR pattern and M2/M2.5/M3 pilots.
- `wall-drilling-template.svg`: actual size; print at 100% and check 47 mm spacing.
- `raspberry_ac_case.scad`: editable source; `assembly` and `exploded` show how
  the IR board travels with the lid. Dimensions are millimetres.
- `output/validation.json`: dimensions, source/mesh hashes and CAD check results.
  The `*-reference.stl` files are electronics envelopes, **not print parts**.
- `LICENSE` and `THIRD_PARTY_NOTICES.md` in the ZIP: license and reference credits.

The root-level `base.stl`, `lid.stl`, `pi_screw_spacers.stl` and `fit_coupon.stl`
are identical convenience copies of the current output. V1 is preserved in
`raspberry-ac-wall-case-v1.zip`, with its original source/tools/guide also under
`revisions/v1/`. **V1 and V2 lids and bodies are not interchangeable.**

## Screws and printing

| Location | Quantity | Screw | Notes |
| --- | ---: | --- | --- |
| Pi, reusing V1 screws | 4 | M2.5 × 8 mm | Put one supplied 2 mm spacer **above the PCB, under each screw head** |
| Pi, alternative | 4 | M2.5 × 6 mm | No spacer needed |
| IR board | 2 | M2 × 8 mm, head ≤ 4 mm | Insert from the back of the PCB into the lid bosses; components face lid |
| Lid | 4 | M3 × 10 mm | Same length as V1 |
| Wall | 2, plus optional lower restraint | About 4 mm shank | Head ≤ 8.5 mm diameter **and ≤ 3 mm high**; wall-appropriate length/plugs |

**Do not use the old 8 mm Pi screws without the spacers:** the shorter posts
make those screws too long. The spacers go above the Pi, so the PCB stays at
the designed height. Do not put them under the PCB. Use pan/button heads and
avoid countersunk heads against the boards.

Blind pilots are 2.15 mm for M2.5, 1.70 mm for M2 and 2.60 mm for M3. Test the
coupon; tap or form the threads gently by hand. Avoid a power driver and stop
when snug. No nuts or heat-set inserts are required. The Adafruit PCB has 2.5 mm
drills at **(22.733, 2.921)** and **(22.860, 15.240)**; the small X offset is
preserved. The Pi pattern remains 58 × 49 mm. Do not drill either board to fit.

Suggested starting settings: PETG, 0.4 mm nozzle, 0.20 mm layers, four perimeters,
five or more top/bottom layers and 20–30% infill. These are starting settings,
not a tested profile for every printer.

- Base: flat rear down, posts up. Connector roofs span up to 22 mm; use local
  support if your printer cannot bridge them cleanly. Keep support out of pilots.
- Lid: use the supplied orientation, outer face down, lip and IR bosses up.
  The main lid geometry needs no support. Leave the optical opening uncovered.
- Spacers: supplied flat, four separate small pieces. A brim can help adhesion;
  remove it completely from the bores and bearing faces.
- Coupon: the left pair matches the Adafruit holes; the right three pilots are
  M2, M2.5 and M3 from left to right. To check the lid mount, offer the IR board
  with its components towards the coupon base and screws entering its back.
  Use the three standalone test pilots for a few turns only; do not bottom long
  screws without a PCB/spacer in place.

Clean burrs from the locating lip, posts, openings and spacers before assembly.
The lip has 0.30 mm clearance per side. A 2 mm cover and 2.4 mm walls keep the
case compact; avoid overtightening its small corner bosses.

## Assembly and wall mounting

1. Follow the project's handling rule: `sudo poweroff`, wait about 20 seconds,
   then unplug power before moving boards or wiring.
2. Trial the empty base and lid. Mount the base on the wall **before fitting the
   Pi**, because the two wall screw heads sit behind its PCB. The original pair
   of V1 wall holes can be reused if level and 47 mm apart; the smaller case's
   position around those holes changes. Its optional lower restraint is in a
   different location, so use the V2 template for that hole.
3. Use wall screw heads no more than 8.5 mm across and 3 mm high. Set **2.6–2.7 mm
   from the wall to the underside of each head**, allowing the 2.4 mm back to
   slide beneath. Engage the entries and slide the base **down 6 mm**. Installed
   screw centres are **(18, 49)** and **(65, 49)** from the lower-left case origin,
   viewed from the room. The optional lift-off restraint is **(47, 7)**.
   Choose screw length/plugs for the actual wall.
4. Check heads sit low and clear of the Pi underside. The CAD includes a 1 mm
   allowance below the PCB near the heads; inspect actual solder and fasteners.
   Fit the Pi with USB/Ethernet right and power/HDMI/audio down. Use the four
   2 mm spacers **under screw heads on top of the PCB** with M2.5 × 8 screws,
   or use M2.5 × 6 without them. Confirm the microSD opening and actual plugs fit.
5. Fit the IR board to the **lid**, components towards the lid/room and screws
   entering from its plain back. In the closed case, viewed from the room, its
   JST connector is right, the two-hole edge is left and the horizontal Dupont
   plugs exit upwards. The two front mounting pads rest on the printed bosses;
   do not put a boss against a component. Use the existing M2 × 8 screws gently.
6. Preserve the existing 3.3 V pin mapping. Route excess lead length along the
   GPIO edge and leave a loose service loop so the lid can be lifted. The two
   rear tie loops are optional; do not pull on the connector contacts. Keep wires
   off the heatsink and clear of the locating lip and IR openings.
7. Lower the lid without forcing it. The reference wire height has 2.5 mm nominal
   headroom; check your actual connectors and wire bends. Secure with four M3 × 10
   screws. The IR board stays attached to the lid during servicing, so open it
   slowly to avoid pulling the wires.
8. Position the **front optical opening towards the indoor unit's receiver**.
   Keep vents open. Check cooling and IR performance after the physical build;
   the side opening is supplementary and the case has no adjustable aiming joint.

## What has been checked

V1 photos establish that the existing board posts accepted the hardware and show
the real heatsink and horizontal IR connectors. They do not prove V1 lid fit or
mounted IR performance. **V2 has been checked digitally, not physically printed.**

The builder checks closed meshes, consistent winding, positive volume and one
connected component for each main part/coupon. The spacer set deliberately has
four closed positive-volume components. Separate CSG checks cover body/lid fit,
Pi/case, IR/case, Pi/IR overlap, installed wall heads and optical centre paths.
Full bearing rings on all six board posts are also checked. The reference
includes the measured GPIO height, horizontal IR sockets, heatsink
keepout, screw heads and underside allowances. A 0.02 mm offset excludes intended
PCB/pillar and body/lid contact faces.

These checks cannot establish printer fit, actual solder/plug dimensions, all
flexible cable routes, cooling, a full optical field of view or mounted range.
The narrower IR window is intended to face the receiver directly. Printing and
one final mounted hardware check remain necessary. Successful commands with an
open prototype do not establish performance after enclosing and wall mounting it.

## Rebuild

Requires [OpenSCAD](https://openscad.org/downloads.html), Python 3.10+ with NumPy,
trimesh and Pillow, and Blender 4.2+ for the illustrations. The supplied meshes
were built with OpenSCAD 2021.01. Run these commands from the repository root,
with `openscad` and `blender` available on your PATH:

```sh
python -m venv .venv
# Activate with: source .venv/bin/activate (Linux/macOS)
# In PowerShell: .venv\Scripts\Activate.ps1
python -m pip install numpy trimesh pillow
python mechanical/build_case.py
blender --factory-startup --background --python mechanical/render_case.py -- --output mechanical/output
python mechanical/compose_preview.py
python mechanical/package_case.py
```

The builder also checks standard Windows/macOS OpenSCAD locations; `--openscad PATH`
overrides discovery. `--define body_depth=30` is an example taller variant. The model
asserts a minimum height based on the measured 18 mm wire envelope plus 2.5 mm
clearance. Export all parts together for a variant; the lid/IR mount height also
depends on `body_depth`. `--skip-mesh-check` omits mesh checks, retaining CSG
checks. Metadata, render dimensions and the wall template are generated from the
SCAD values. Update this guide if changing the defaults or hardware arrangement.

The packager rejects stale source hashes, makes the template/current STL copies
and writes the versioned ZIP. Keep the V1 archive. No Pi deployment, reboot or
hardware transmissions are required for CAD/documentation edits.

## Dimension sources

- [Raspberry Pi 3 B+ mechanical drawing](https://datasheets.raspberrypi.com/rpi3/raspberry-pi-3-b-plus-mechanical-drawing.pdf):
  85 × 56 mm PCB, mounting pattern and nominal connector geometry.
- [Adafruit 5990 Eagle source](https://github.com/adafruit/Adafruit-Infrared-IR-Remote-Transceiver/blob/main/Adafruit%20Infrared%20IR%20Remote%20Transceiver.brd):
  25.4 × 17.78 mm PCB, 2.5 mm drills, exact hole and optical coordinates. Upstream
  design by Limor Fried/Ladyada for Adafruit Industries, CC BY-SA; not bundled.
- [Adafruit 5990 product](https://www.adafruit.com/product/5990): nominal
  25.5 × 17.7 × 7.2 mm product envelope and front/side emitters.
- Five prototype V1 print photos and an **18 mm PCB-to-wire measurement** informed
  this revision. Other cable/heat-sink allowances are explicitly nominal. Check
  the full connector/wire envelope on your own build before printing.

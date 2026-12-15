# ESP32 AC snap-fit shelf case

Four internal clips hold the lid on. **Only the IR board needs screws**, two M2 × 8 mm. The lid captures the IR slide and retains the ESP32 on its corner seats. The DHT22 carrier uses one slim tie. Use a matching snap-fit base and lid together. The old screw-fastened pair is incompatible.

Stand the case on its smooth, unvented bottom. With the broad lid facing you, **point the right-hand window directly at the indoor unit’s IR receiver**. USB-C comes out on the left. The small opening in the broad lid is for the second emitter. The teal colour is optional.

![Closed case, board positions and the two faces of the removable IR mount](preview.png)

The body is **66 mm wide × 64 mm high × 34 mm deep**, excluding the USB cable. The base alone has a 57.6 × 30.5 mm flat contact patch. Compared with the 94 × 72 × 31 mm Pi V2, this saves 37.6% of the broad face area and 31.6% of the bounding volume. The extra 3 mm of depth accommodates rear-facing jumpers.

The front and rear perimeters have 0.95 mm chamfers. Smaller bevels soften the seam, vents, USB-C opening, IR windows, slide, supports and clip edges. The bearing surfaces, shelf contact and sliding guides retain flat lands.

## Print

1. **Print [snap_sample.stl](output/snap_sample.stl) first.** It contains two loose pieces. Print both as supplied, using the same PETG and settings as the case. Turn the piece with the spring over so the spring and wall point toward each other. Align the 15 mm edges with the wall on the outside and the spring on the inside, nose facing the groove. Press together until the base of the spring meets the end of the wall. It should resist a light pull and release when you rock the two flanges apart. Stop if the spring whitens, cracks or requires heavy force. See the tuning notes below.
2. Use [fit_gauge.stl](output/fit_gauge.stl) to check the ESP32 outline and M2 pilot. Hold the frame with the boss up and on the right. With power disconnected, lower the ESP32 onto the four pads, USB-C to the left, pins through the frame. Check for a free fit with no pressure on the headers or buttons. Try the M2 screw in the pilot for just a few turns. The test hole is only 6 mm deep.
3. Measure from the underside of the ESP32 PCB to the furthest point of the plugged-in jumpers, including a relaxed wire bend. Choose **one** plate below. Do not mix the two depths.
4. Use your own slicer profile. Both 3MF files contain three separate parts in millimetres. Keep them at 100% scale in their saved orientations. Both test prints stay out of the assembly.

| Jumper and bend height | Print plate | Space behind ESP32 |
| --- | --- | --- |
| Up to 20 mm | **[Compact, 34 mm deep](output/shelf-case.3mf)** | 21.1 mm |
| Over 20 through 23 mm | [Optional, 37 mm deep](output/optional-37mm/shelf-case.3mf) | 24.1 mm |

Both plates occupy 138 × 93.7 mm on the bed. The deeper option only adds room behind the ESP32. For taller jumpers, use the editable model below. Leave the wires relaxed when checking fit.

For individual prints of the **34 mm case**, use the STLs below. If you have doubts about the IR board, print the slide first and check the holes, sockets and optical alignment.

| Piece | Bed face | Features pointing up |
| --- | --- | --- |
| [Base](output/base.stl) | Flat back with keyholes | Cradle and side rails |
| [Front lid](output/lid.stl) | Flat outside face | Corner pads and four spring clips |
| [IR slide](output/ir_slide.stl) | Flat outside of window | Two round posts |

Use PETG for the flexible clips. Try a 0.4 mm nozzle, 0.20 mm layers, 3 walls, 5 top and bottom layers, and 20% infill. Start with supports off. Check the short bridges over the vents and the recessed tie path in the slicer. Keep the rails, spring tips and catch pockets free of brim, stringing and first-layer flare. Test the empty slide and lid before adding the electronics.

## Hardware

- Two **M2 × 8 mm** low-profile pan-head screws for the IR board. The reference heads are 4 mm across and 1.55 mm high.
- One slim **2.5 × 80 mm** cable tie, up to 1.1 mm thick, for the sensor carrier.
- Existing ESP32, Adafruit 5990, DHT22 carrier, jumper leads and USB-C cable. The ESP32 uses edge supports, so its hole spacing does not matter.

The M2 pilots in the IR slide are 1.70 mm in diameter. Adjust for your printer if necessary. Form threads gently by hand or tap the two printed posts before fitting the board. Stop if a post twists or splits. Clear debris before assembly. Do not drill the PCB.

## Assemble

1. **Unplug USB-C.** Photograph the current connections and keep the jumper plugs in their working positions. Lay the empty base flat on its back with the eight exhaust slots at the top and the port cutout on the left.
2. **Fit the DHT22 in the lower-left bay.** Pass the tie through both narrow slots with its flat length in the recessed channel on the outside back. Set the white end against the left guides, grille toward the lid, three-wire plug to the right. Close the tie gently across the exposed black board neck between the sensor and plug. Keep its lock inside, clear of the white grille. Trim the tail.
3. **Route the sensor leads before fitting the IR board.** Turn them toward the back behind the plug, bring them inward toward the middle, then up through the opening at the right end of the divider. Keep the bend to the left of the lower-right ESP32 support. Check that the plug stays fully seated and the wires pass clear of the slide.
4. **Attach the IR transceiver to the slide.** Face the optics toward the window and align both slightly offset holes. Drive the M2 screws from the plain PCB back into the posts. The four black sockets stick straight into the case. With the white JST connector toward the rear wall, the two-hole edge toward the lid and the row of plugs uppermost, feed the loaded slide into the right-side tracks from the open front. Guide the wires inward as you push it back. The lid captures the slide.
5. **Seat the ESP32 above the divider.** Place the USB-C socket to the left and the metal shield toward the lid. Face the pins and jumpers into the base. Loop excess wire loosely between the two rows of headers, clear of the posts, vents and keyholes. All four board corners should sit flat without force.
6. **Snap on the lid.** Check that no leads cross the four recessed catches along the upper and lower inside walls. Align the narrow IR opening with the two-hole end of the transceiver. Start all four tabs squarely, then press over each opposed pair near the left and right ends. Check the seam is even and the USB-C socket is centred. Stop if the lid bows or a tab binds. Check the wire loops and board seating before trying again.
7. **Place and test.** Leave slack in the USB cable so it cannot pull the case over. Keep the right-hand window clear of the shelf lip, books and glass. Leave the top and sensor vents open. Reconnect USB-C. Check the room reading after it settles and check both the original remote and an app command at the intended location. Confirm the indoor unit actually responds. Move the case if the shelf is too low or the line of sight is blocked.

### Reopen the case

Unplug USB-C and work over a table. Use a fingernail or a thin plastic pick in the shallow seam recess on the left below USB-C or on the right above the IR slide. Lift the lip gently, working toward the closest corner, then free the neighbouring corner. Repeat on the other side. Lift the lid straight away. Keep the ESP32 and slide seated as the cover comes off. Avoid levering against the USB socket, IR window or vents.

The rear keyholes are optional. Their upper centres are 47 mm apart. A compatible pair of existing wall screws can engage with a 6 mm downward slide. The model allows shanks up to 4 mm and heads up to 8.5 mm across × 3 mm high, with 2.6–2.7 mm beneath the heads. Keep the moving heads clear of loose wiring. No wall hardware is needed on a shelf.

## Fit assumptions and checks

Only the ESP32 outline and the direction of the IR sockets were confirmed for this build. The physical case has yet to be printed and fitted.

| Area | Model allowance |
| --- | --- |
| ESP32 | 51 × 29 mm measured outline, 1.6 mm assumed PCB thickness, 0.55 mm edge gap per side and 0.40 mm above the corner seats |
| Jumpers | 21.1 mm behind the ESP32 for a 20 mm plug and wire bend. The IR board allows a 19.5 mm straight rear plug and bend envelope along the header row. |
| USB-C | 17.6 × 11.6 mm opening. Checked with a centred 15.8 × 9.5 mm plug body. Check your cable’s overmould and actual port position. |
| DHT22 | 25.1 × 15.1 × 8.2 mm white housing envelope. The photo-based V182 estimate allows a 13.1 mm wide carrier and 48.9 mm overall from the hanging tab to the end of the fitted plug, before the wire bend. |
| Adafruit 5990 | 25.4 × 17.78 mm board. Hole centres at (22.733, 2.921) and (22.860, 15.240) mm from the original board layout. Nominal slide clearance 0.35 mm. |

The IR layout uses the existing project's 5990 geometry. See [Adafruit's transceiver pinout](https://learn.adafruit.com/adafruit-infrared-ir-remote-transceiver/pinouts) for component identification. The white sensor dimensions include a height allowance over the [DHT22 drawing on page 4](https://datacapturecontrol.com/docs/datasheets/dht22-am2302-datasheet.pdf#page=4). The breakout and plug can vary.

The [34 mm checks](output/validation.json) and [37 mm checks](output/optional-37mm/validation.json) cover single closed solids, the three-object 3MF round trip, mating parts, support pads, fastener bearing rings, plug and wire spaces, optional wall-head travel and slide insertion sampled every millimetre. The closure checks confirm that all four tabs seat, each has 0.60 mm of inward movement available for a 0.50 mm catch, and a 1.5 mm straight pull without flexing encounters all four shoulders. The test pair also seats and engages in CAD. Clip strength and retention after repeated use need physical testing. The three lens openings clear tapered probes with a 15° half-angle in CAD. Real optical coverage depends on the components and room. Generic offline slicing checked for walls on every layer with supports disabled. Print tolerances, cable forces, actual wire bends, installed IR performance and temperature bias remain untested.

## Tune the catches

If the test pair binds, first check for stringing and excess material. In OpenSCAD, reduce `bite` from 0.50 to 0.45 mm to reduce engagement, or increase it to 0.55 mm for a firmer catch if the sample is loose. Reprint the sample after each adjustment. Once satisfied, export the lid with the same setting. The base pocket stays fixed. Avoid changing the scale of the whole case.

## Edit or rebuild

Open [shelf.scad](shelf.scad) in OpenSCAD. Choose `assembly` or `exploded` to inspect placement. For printable geometry select `base`, `lid`, `ir_slide`, `snap_sample` or `fit_gauge` individually and render before exporting. Other views contain reference solids. Increase `extra_depth` by up to 6 mm for taller ESP32 jumpers. Regenerate matching parts together. This moves the PCB and port forward and lengthens the slide. It does not lengthen the DHT22 bay.

The command-line build uses OpenSCAD 2021.01, Python 3.12, NumPy, trimesh 4.12.2, manifold3d 4.0, networkx and lxml. Run in this folder with the dependencies on the Python path. The build uses temporary reference meshes. The second command rebuilds the optional plate. Omit `--plate-only` for separate STLs too.

```powershell
python build.py
python build.py --extra-depth 3 --plate-only --output output/optional-37mm
```

For the optional test slice, pass `--cura` with the full path to a Windows CuraEngine 5.8 executable. The generic toolpaths are discarded. To rebuild the illustrated guide and archive for the default geometry, use Blender 4.2, Pillow and the Windows Segoe UI fonts. The preview uses the exported meshes with illustrative electronics, wire routing and colours.

```powershell
blender --background --factory-startup -t 3 --python-exit-code 1 --python render.py -- --out views --samples 20
python compose.py views
python build.py --package
```

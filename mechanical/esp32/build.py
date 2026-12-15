"""Build the shelf enclosure from OpenSCAD, test it assembled and export print files."""
import argparse
import hashlib
import itertools
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

import numpy as np
import trimesh as tr
from manifold3d import Mesh, Manifold, Error

HERE = Path(__file__).resolve().parent
SOURCE = HERE / "shelf.scad"
PARTS = ("base", "lid", "ir_slide")
PRINTS = (*PARTS, "fit_gauge", "snap_sample")
TESTS = ("esp", "ir", "dht", "wire", "usb", "heads", "rays", "ir_bearings")
PLATE = "shelf-case.3mf"


def require(condition, explanation):
    if not condition:
        raise ValueError(explanation)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def generate(exe, temp, extra_depth):
    for name in ("metadata", *PRINTS, *TESTS):
        print(f"OpenSCAD  {name}", flush=True)
        path = temp / (name + (".echo" if name == "metadata" else ".stl"))
        result = subprocess.run(
            [exe, "-o", str(path), "-D", f'part="{name}"', "-D", f"extra_depth={extra_depth}", str(SOURCE)],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace",
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), timeout=300)
        log = result.stdout
        if name == "metadata" and path.exists():
            log += path.read_text()
        require(result.returncode == 0 and path.exists() and
                not any(w in log for w in ("ERROR:", "WARNING:", "Simple:         no")), name + "\n" + log)


def solid(mesh):
    obj = Manifold(Mesh(np.array(mesh.vertices, dtype=np.float32), np.array(mesh.faces, dtype=np.uint32)))
    require(obj.status() == Error.NoError and obj.volume() > 0, "Invalid manifold")
    return obj


def qualify(mesh, name, count=None):
    require(mesh.is_volume and mesh.is_watertight and mesh.is_winding_consistent, name + " invalid surface")
    pieces = mesh.split(only_watertight=False, repair=False)
    require(all(p.is_volume and p.volume > 0 for p in pieces), name + " invalid component")
    require(count is None or len(pieces) == count, f"{name} has {len(pieces)} components")


def assemble(v, parts):
    w, h, d = v["size"]
    parts["lid"].apply_transform([[1, 0, 0, 0], [0, -1, 0, h], [0, 0, -1, d], [0, 0, 0, 1]])
    parts["ir_slide"].apply_transform([[0, 0, -1, w], [0, 1, 0, v["slide_y"]],
                                       [1, 0, 0, v["slide_z"]], [0, 0, 0, 1]])


def negligible(s, message):
    require(abs(s.volume()) < .0005, f"{message} {s.volume():.5g} mm³ at {s.bounding_box()}")


def check_latches(v, s, sample):
    # A seated cover has no overlap. Pulling it 1.5 mm without bending
    # should encounter four solid shoulders exactly at the tab locations.
    h, b = v["size"][1], v["base_depth"]
    engaged = (s["lid"].translate((0, 0, 1.5)) ^ s["base"]).decompose()
    require(len(engaged) == 4, "Expected four catch shoulders")
    travel = v["clip_engagement"] + .10
    width = v["clip_width"]
    for x, top in itertools.product(v["clip_centers"], (False, True)):
        matches = [p for p in engaged if np.isclose(p.bounding_box()[0], x - width / 2)
                   and (p.bounding_box()[1] > h / 2) == top]
        require(len(matches) == 1 and matches[0].volume() > .35, "Missing snap engagement")
        # A conservative clear strip along the full arm and insertion path.
        # The tapered root stays at the lid, outside this moving section.
        depth = 3.9 + travel
        clearance = Manifold.cube((width, depth - v["wall"] - .02, 15.2))
        clearance = clearance.translate((x - width / 2, h - depth if top else v["wall"] + .02, b - 15.2))
        for fixed in ("base", "ir_slide", "ir", "esp", "wire", "dht", "usb"):
            negligible(clearance ^ s[fixed], f"Blocked clip path at {x}, {top}: {fixed}")

    wall, spring = sorted(sample.split(), key=lambda p: p.bounds[0, 0])
    spring.apply_transform([[-1, 0, 0, 35], [0, 1, 0, 0],
                            [0, 0, -1, 18 + v["size"][2] - b], [0, 0, 0, 1]])
    negligible(solid(wall) ^ solid(spring), "Snap sample cannot seat")
    require((solid(wall) ^ solid(spring).translate((0, 0, 1.5))).volume() > .35,
            "Test snap does not engage")
    return {"engaged_tabs": len(engaged), "free_inward_travel_mm": round(travel, 2),
            "sample_engages": True, "limits": "Geometry only. Verify flexibility and holding force in PETG."}


def check(v, parts):
    assemble(v, parts)
    w, h, d = v["size"]
    bounds = np.vstack([parts[p].bounds for p in PARTS])
    require(np.allclose(bounds.min(axis=0), [0, 0, 0]) and
            np.allclose(bounds.max(axis=0), [w, h, d]), "Outside dimensions")
    base = parts["base"]
    bottom = base.triangles[(abs(base.triangles[:, :, 1]) < 1e-5).all(axis=1)]
    footprint = tr.triangles.area(bottom).sum()
    span = np.ptp(bottom.reshape((-1, 3)), axis=0)[[0, 2]]
    require(footprint > .8 * w * v["base_depth"] and
            abs(np.prod(span) - footprint) < .01, "Shelf bottom is not flat and continuous")

    s = {k: solid(t) for k, t in parts.items() if k in PARTS + TESTS}
    # Extended cases have more space behind the ESP, not behind the IR header.
    # Extend only the two full pin-row envelopes toward the rear wall.
    wire_depth = v["under_board"] - 1.1
    if wire_depth > 20:
        rows = [part for part in s["wire"].decompose()
                if np.isclose(part.bounding_box()[5], v["esp_min"][2])]
        require(len(rows) == 2, "Expected two separate full-length ESP header rows")
        for row in rows:
            s["wire"] += row.translate((0, 0, 20 - wire_depth))
    # Only a harness and its own connected hardware may overlap.
    contacts = {frozenset(pair) for pair in (("esp", "wire"), ("ir", "wire"), ("dht", "wire"), ("esp", "usb"))}
    pairs = []
    for a, b in itertools.combinations((*PARTS, *TESTS[:7]), 2):
        if frozenset((a, b)) not in contacts:
            negligible(s[a] ^ s[b], f"Collision {a} / {b}")
            pairs.append([a, b])
    negligible(s["ir_bearings"] - s["ir_slide"], "Unsupported IR bearing")

    # Check all four pairs of opposed corner pads, inside their edges.
    x, y, z = v["esp_min"]
    px, py = v["esp_pads"]
    for dx, dy in itertools.product((0, v["pcb"][0] - px), (0, v["pcb"][1] - py)):
        for name, level in (("base", z - .12), ("lid", v["esp_top"] + v["cap_clearance"] + .02)):
            pad = Manifold.cube((px - .82, py - .82, .10)).translate((x + dx + .41, y + dy + .41, level))
            negligible(pad - s[name], f"Corner pad missing on {name}")

    # Slide the populated carrier in along the tracks before installing the ESP.
    for dz in range(1, int(np.ceil(d)) + 1):
        for moving in ("ir_slide", "ir"):
            for fixed in ("base", "dht"):
                negligible(s[moving].translate((0, 0, dz)) ^ s[fixed], f"Insertion at {dz} mm")
    return {
        "collision_free_pairs": pairs, "volume_tolerance_mm3": .0005,
        "esp_plug_and_bend_test_mm": round(wire_depth, 2),
        "slide_travel_sample_mm": 1, "supported_boss_rings": 2, "esp_corner_pairs": 4,
        "snap_fit": check_latches(v, s, parts["snap_sample"]),
        "clear_conical_probes": ["side LED", "side receiver", "front LED"],
        "flat_base_contact_mm": span.round(3).tolist(),
        "flat_base_area_mm2": round(float(footprint), 2),
    }


def make_plate(output, prints):
    scene = tr.Scene()
    width, height, _ = prints["base"].extents
    shifts = ((0, 0), (width + 6, 0), (width + 3 - prints["ir_slide"].extents[0] / 2, height + 6))
    for name, (x, y) in zip(PARTS, shifts):
        obj = prints[name].copy()
        obj.units = "mm"
        scene.add_geometry(obj.apply_translation((x, y, 0)), geom_name=name, node_name=name + "_placed")
    file = output / PLATE
    file.write_bytes(tr.exchange.threemf.export_3MF(scene))
    reloaded = tr.load_scene(file)
    objects = reloaded.dump()
    require(len(objects) == 3, "Need three separate models on the plate")
    for part in objects:
        qualify(part, "3MF item", 1)
        matching = [m for m in scene.geometry.values() if np.allclose(m.bounds, part.bounds, atol=.001)]
        require(len(matching) == 1 and np.isclose(matching[0].volume, part.volume, atol=.001),
                "3MF pose or volume mismatch")
    return {"size_mm": reloaded.extents.round(3).tolist(), "objects": 3, "sha256": sha(file)}


def test_slice(output, cura):
    """Smoke test only. Keep all generic toolpaths in a temporary directory."""
    exe = cura.resolve()
    defs = exe.parent / "share" / "cura" / "resources" / "definitions"
    settings = {
        "machine_width": 200, "machine_depth": 200, "machine_height": 200,
        "machine_center_is_zero": "false", "center_object": "true", "machine_extruder_count": 1,
        "layer_height": .2, "layer_height_0": .2, "machine_nozzle_size": .4, "line_width": .4,
        "wall_line_count": 3, "roofing_layer_count": 0, "top_layers": 5, "bottom_layers": 5, "infill_sparse_density": 20,
        "infill_line_distance": 2, "adhesion_type": "none", "support_enable": "false",
        "material_diameter": 1.75, "speed_print": 50, "speed_wall": 30, "speed_layer_0": 20,
    }
    report = {"engine": "CuraEngine", "profile": "generic fdmprinter", "nozzle_mm": .4, "layer_mm": .2,
              "supports": False, "nonempty_layers": {}}
    with TemporaryDirectory() as work:
        for name in PRINTS:
            gcode = Path(work) / (name + ".gcode")
            cmd = [str(exe), "slice", "-m2", "-d", str(defs), "-j", str(defs / "fdmprinter.def.json")]
            for key, value in settings.items():
                cmd.extend(["-s", f"{key}={value}"])
            cmd.extend(["-e0", "-j", str(defs / "fdmextruder.def.json"), "-s", "machine_nozzle_size=0.4",
                        "-s", "material_diameter=1.75", "-l", str(output.resolve() / (name + ".stl")),
                        "-o", str(gcode)])
            result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                    errors="replace", timeout=120, cwd=work,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            require(result.returncode == 0 and gcode.is_file() and "[error]" not in result.stdout.lower(),
                    result.stdout[:530] + result.stdout[-1300:])
            text = gcode.read_text(errors="replace")
            layers = text.split("\n;LAYER:")[1:]
            require(layers and ";TYPE:SUPPORT" not in text and all(";TYPE:WALL" in layer for layer in layers),
                    f"Support, missing walls or empty layers on {name}")
            expected = tr.load_mesh(output / (name + ".stl")).extents[2] / settings["layer_height"]
            require(abs(len(layers) - expected) <= 1, f"{name} sliced to unexpected height")
            report["nonempty_layers"][name] = len(layers)
            print("Sliced", name, len(layers), "layers", flush=True)
    return report


def export(temp, output, cura=None):
    v = dict(json.loads((temp / "metadata.echo").read_text().split(" = ")[1]))
    report = {"model": "ESP32 AC snap-fit shelf case v2", "source_sha256": sha(SOURCE),
              "dimensions": v, "print_files": {}}
    parts = {}
    counts = {"snap_sample": 2, "ir_bearings": 2, "rays": 3, "heads": 2}
    for name in (*PRINTS, *TESTS):
        mesh = tr.load_mesh(temp / (name + ".stl"))
        count = counts.get(name, 1 if name in PRINTS else None)
        qualify(mesh, name, count)
        if name in PRINTS:
            require(abs(mesh.bounds[0, 2]) < 1e-5, name + " is off the bed")
            if name == "fit_gauge":
                mesh.apply_translation(-mesh.bounds[0])
            file = output / (name + ".stl")
            mesh.export(file)
            mesh = tr.load_mesh(file)
            qualify(mesh, name, count)
            report["print_files"][file.name] = {
                "size_mm": mesh.extents.round(3).tolist(), "volume_mm3": round(float(mesh.volume), 2),
                "triangles": len(mesh.faces), "closed_positive_solids": count, "sha256": sha(file)}
        parts[name] = mesh
    report[PLATE] = make_plate(output, parts)
    report["geometry_checks"] = check(v, parts)
    if cura:
        report["test_slice"] = test_slice(output, cura)
    old = (94, 72, 31)
    report["comparison"] = {
        "pi_v2_mm": old,
        "envelope_reduction_pct": round(100 * (1 - np.prod(v["size"]) / np.prod(old)), 2),
        "front_area_reduction_pct": round(100 * (1 - np.prod(v["size"][:2]) / np.prod(old[:2])), 2)}
    report["limits"] = ("Geometry only. Wire and plug envelopes are estimates. Check as-printed fit, "
                        "wire slack, stability, sensor temperature and optical range on the actual unit.")
    (output / "validation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("Validated printed parts and reference envelopes", json.dumps(report["comparison"]))


def package():
    output = HERE / "output"
    report = json.loads((output / "validation.json").read_text(encoding="utf-8"))
    require(report["source_sha256"] == sha(SOURCE), "Regenerate after editing CAD")
    require(report["dimensions"]["size"] == [66, 64, 34], "Package only the documented default size")
    for name, data in {**report["print_files"], PLATE: report[PLATE]}.items():
        require(sha(output / name) == data["sha256"], "Stale file " + name)
    paths = [HERE / p for p in ("shelf.scad", "build.py", "render.py", "compose.py", "README.md", "preview.png")]
    paths.extend(output / p for p in (*report["print_files"], PLATE, "validation.json"))
    alt = output / "optional-37mm"
    deeper = json.loads((alt / "validation.json").read_text(encoding="utf-8"))
    require(deeper["source_sha256"] == sha(SOURCE) and sha(alt / PLATE) == deeper[PLATE]["sha256"]
            and deeper["dimensions"]["size"] == [66, 64, 37], "Rebuild the optional 37 mm plate")
    paths.extend([alt / PLATE, alt / "validation.json"])
    archive = HERE / "esp32-ac-shelf-case.zip"
    with ZipFile(archive, "w", ZIP_DEFLATED) as z:
        for path in paths:
            z.write(path, path.relative_to(HERE).as_posix())
    with ZipFile(archive) as z:
        require(z.testzip() is None and len(z.namelist()) == len(paths), "Damaged ZIP")
        for path in paths:
            require(z.read(path.relative_to(HERE).as_posix()) == path.read_bytes(), "ZIP contents differ")
    print("Checked", archive, sha(archive))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--openscad", default=shutil.which("openscad.com") or shutil.which("openscad")
                        or r"C:\Program Files\OpenSCAD\openscad.com")
    parser.add_argument("--extra-depth", type=float, default=0, help="Increase the wire space by 0 to 6 mm")
    parser.add_argument("--output", type=Path, default=HERE / "output")
    parser.add_argument("--plate-only", action="store_true", help="Save the plate and checks without separate STLs")
    parser.add_argument("--cura", type=Path, help="Optional Windows CuraEngine executable for an offline test slice")
    parser.add_argument("--package", action="store_true", help="Package existing default files after rendering")
    args = parser.parse_args()
    if args.package:
        return package()
    require((args.extra_depth == 0 and not args.plate_only) or args.output.resolve() != (HERE / "output").resolve(),
            "Choose --output for a variant so it stays separate")
    with TemporaryDirectory() as work:
        temp = Path(work)
        generate(args.openscad, temp, args.extra_depth)
        (temp / "print").mkdir()
        export(temp, temp / "print", args.cura)
        args.output.mkdir(parents=True, exist_ok=True)
        for path in (temp / "print").iterdir():
            if args.plate_only and path.suffix == ".stl":
                continue
            shutil.copyfile(path, args.output / path.name)
    print("Saved", args.output)


if __name__ == "__main__":
    main()

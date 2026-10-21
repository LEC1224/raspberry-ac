"""Export and check the OpenSCAD enclosure with argument-list subprocess calls.

Usage: python mechanical/build_case.py
Mesh checks additionally need numpy and trimesh (see README.md).
"""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys


def find_openscad(explicit):
    if explicit:
        return explicit
    found = shutil.which("openscad")
    if found:
        return found
    for candidate in (
        Path("C:/Program Files/OpenSCAD/openscad.com"),
        Path("/Applications/OpenSCAD.app/Contents/MacOS/OpenSCAD"),
    ):
        if candidate.is_file():
            return str(candidate)
    raise SystemExit("OpenSCAD was not found. Supply --openscad PATH.")


def run_scad(exe, source, out, part):
    result = subprocess.run(
        [exe, "-o", str(out), "-D", 'part="{}"'.format(part), str(source)],
        capture_output=True, text=True, check=False,
    )
    log = result.stdout + result.stderr
    if "WARNING:" in log or "ERROR:" in log:
        raise RuntimeError(log)
    return result, log


def connected_components(mesh):
    """Count connected vertices without adding a graph-library dependency."""
    parent = list(range(len(mesh.vertices)))

    def root(v):
        while parent[v] != v:
            parent[v] = parent[parent[v]]
            v = parent[v]
        return v

    for a, b, c in mesh.faces:
        ra = root(int(a))
        parent[root(int(b))] = ra
        parent[root(int(c))] = ra
    return len({root(i) for i in range(len(parent))})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--openscad")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--skip-mesh-check", action="store_true")
    args = parser.parse_args()
    source = Path(__file__).resolve().with_name("raspberry_ac_case.scad")
    output = (args.output or source.parent / "output").resolve()
    output.mkdir(parents=True, exist_ok=True)
    exe = find_openscad(args.openscad)
    version = subprocess.run([exe, "--version"], capture_output=True, text=True, check=True)
    report = {
        "revision": 1,
        "openscad": (version.stdout+version.stderr).strip(),
        "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "units": "mm",
        "assembled_dimensions_mm": [104, 108, 42.4],
        "wall_screw_centres_mm": [[18, 98], [65, 98]],
        "pi_hole_pitch_mm": [58, 49],
        "ir_hole_centres_relative_to_pcb_mm": [[22.733, 2.921], [22.860, 15.240]],
        "physical_fit_verified": False,
        "installed_ir_range_verified": False,
        "parts": {},
    }
    if not args.skip_mesh_check:
        try:
            import trimesh
        except ImportError as exc:
            raise SystemExit("Install numpy and trimesh, or pass --skip-mesh-check.") from exc
    for part in ("base", "lid", "fit_coupon"):
        path = output / (part + ".stl")
        print("Exporting {}".format(path.name), flush=True)
        result, log = run_scad(exe, source, path, part)
        if result.returncode or not path.is_file():
            raise RuntimeError(log)
        entry = {"sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
        if not args.skip_mesh_check:
            mesh = trimesh.load_mesh(str(path))
            entry.update({
                "watertight": bool(mesh.is_watertight),
                "winding_consistent": bool(mesh.is_winding_consistent),
                "connected_components": connected_components(mesh),
                "dimensions_mm": mesh.extents.round(4).tolist(),
                "volume_mm3": round(float(mesh.volume), 2),
                "triangle_count": len(mesh.faces),
            })
            if not entry["watertight"] or not entry["winding_consistent"]:
                raise RuntimeError("{} is not a closed, consistently oriented mesh".format(part))
            if entry["connected_components"] != 1 or mesh.volume <= 0:
                raise RuntimeError("{} must be one solid printable part".format(part))
        report["parts"][part] = entry
    for part in ("check_case", "check_hardware"):
        path = output / (part + ".stl")
        if path.exists():
            path.unlink()
        print("Checking {}".format(part), flush=True)
        result, log = run_scad(exe, source, path, part)
        if "Current top level object is empty" not in log:
            raise RuntimeError("Unexpected material intersection in {}:\n{}".format(part, log))
        report[part] = "no intersection in model"
    # Export electronics only for a faithful assembly illustration, never for printing.
    reference = output / "hardware-reference.stl"
    result, log = run_scad(exe, source, reference, "hardware")
    if result.returncode:
        raise RuntimeError(log)
    report["notes"] = [
        "0.02 mm excludes intentional contact faces from solid-intersection checks.",
        "Reference connectors and optical component heights are conservative envelopes.",
        "The collision check does not include every cable, solder joint or connector moulding.",
        "Pilot diameters and fit allowance require a printer-specific trial.",
    ]
    (output / "validation.json").write_text(json.dumps(report, indent=2)+"\n", encoding="utf-8")
    print("Exports and CAD checks completed. Physical print fit remains unverified.", flush=True)


if __name__ == "__main__":
    main()

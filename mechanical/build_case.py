"""Export and check the OpenSCAD enclosure with argument-list subprocess calls.

Usage: python mechanical/build_case.py
Mesh checks additionally need numpy and trimesh (see README.md).
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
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


def run_scad(exe, source, out, part, defines=()):
    command = [exe, "-o", str(out), "-D", 'part="{}"'.format(part)]
    for define in defines:
        command.extend(["-D", define])
    command.append(str(source))
    result = subprocess.run(
        command,
        capture_output=True, text=True, check=False,
    )
    log = result.stdout + result.stderr
    if "WARNING:" in log or "ERROR:" in log:
        raise RuntimeError(log)
    return result, log


def connected_components(mesh, return_meshes=False):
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
    if not return_meshes:
        return len({root(i) for i in range(len(parent))})
    import trimesh
    face_groups = {}
    for face_index, face in enumerate(mesh.faces):
        face_groups.setdefault(root(int(face[0])), []).append(face_index)
    return [trimesh.Trimesh(vertices=mesh.vertices.copy(), faces=mesh.faces[indices],
                            process=True) for indices in face_groups.values()]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--openscad")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--skip-mesh-check", action="store_true")
    parser.add_argument("--jobs", type=int, default=3,
                        help="Independent OpenSCAD checks to run together (default: 3)")
    parser.add_argument("--define", action="append", default=[], metavar="NAME=VALUE",
                        help="OpenSCAD override, e.g. body_depth=30; repeat as needed")
    args = parser.parse_args()
    source = Path(__file__).resolve().with_name("raspberry_ac_case.scad")
    output = (args.output or source.parent / "output").resolve()
    output.mkdir(parents=True, exist_ok=True)
    exe = find_openscad(args.openscad)
    version = subprocess.run([exe, "--version"], capture_output=True, text=True, check=True)
    metadata_path = output / "model-metadata.echo"
    result, log = run_scad(exe, source, metadata_path, "metadata", args.define)
    if result.returncode:
        raise RuntimeError(log)
    metadata_lines = metadata_path.read_text(encoding="utf-8").splitlines()
    metadata = next((line.split("CAD_METADATA = ", 1)[1] for line in metadata_lines
                     if "CAD_METADATA = " in line), None)
    if metadata is None:
        raise RuntimeError("OpenSCAD did not emit model metadata")
    report = dict(json.loads(metadata))
    report.update({
        "openscad": (version.stdout+version.stderr).strip(),
        "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "parameter_overrides": args.define,
        "physical_fit_verified": False,
        "installed_ir_range_verified": False,
        "measurement_evidence": "User measured 18 mm from Pi PCB top to highest Dupont/wire bend.",
        "parts": {},
    })
    old = [104, 108, 42.4]
    new = report["assembled_dimensions_mm"]
    report["comparison_to_v1"] = {
        "dimensions_mm": old,
        "axis_reduction_percent": [round(100*(1-n/o), 2) for n,o in zip(new,old)],
        "footprint_reduction_percent": round(100*(1-new[0]*new[1]/(old[0]*old[1])),2),
        "bounding_volume_reduction_percent": round(100*(1-new[0]*new[1]*new[2]/(old[0]*old[1]*old[2])),2),
    }
    if not args.skip_mesh_check:
        try:
            import trimesh
        except ImportError as exc:
            raise SystemExit("Install numpy and trimesh, or pass --skip-mesh-check.") from exc
    for part in ("base", "lid", "pi_screw_spacers", "fit_coupon"):
        path = output / (part + ".stl")
        print("Exporting {}".format(path.name), flush=True)
        result, log = run_scad(exe, source, path, part, args.define)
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
            expected = 4 if part == "pi_screw_spacers" else 1
            if entry["connected_components"] != expected or mesh.volume <= 0:
                raise RuntimeError("{} must contain {} solid component(s)".format(part,expected))
            if part == "pi_screw_spacers":
                for component in connected_components(mesh, return_meshes=True):
                    if not component.is_watertight or component.volume <= 0:
                        raise RuntimeError("A screw spacer is not a closed positive-volume solid")
        report["parts"][part] = entry
    if args.jobs < 1:
        raise SystemExit("--jobs must be positive")

    def check_geometry(part):
        path = output / (part + ".stl")
        if path.exists():
            path.unlink()
        print("Checking {}".format(part), flush=True)
        result, log = run_scad(exe, source, path, part, args.define)
        if "Current top level object is empty" not in log:
            raise RuntimeError("Unexpected material intersection in {}:\n{}".format(part, log))
        return part, ("all six board bearing rings intact" if part == "check_supports"
                      else "no intersection in model")

    checks = ("check_case", "check_pi_case", "check_ir_case", "check_electronics",
              "check_wall_mount", "check_optical_paths", "check_supports")
    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        for part, result_text in pool.map(check_geometry, checks):
            report[part] = result_text
    # Export electronics only for a faithful assembly illustration, never for printing.
    for part, file in (("hardware","hardware-reference.stl"),
                       ("pi_hardware","pi-reference.stl"),
                       ("ir_hardware","ir-reference.stl")):
        result, log = run_scad(exe, source, output / file, part, args.define)
        if result.returncode:
            raise RuntimeError(log)
    report["notes"] = [
        "0.02 mm excludes intentional contact faces from solid-intersection checks.",
        "Reference includes Pi heatsink keepout, upright Pi Duponts, horizontal IR Duponts and screw heads.",
        "Measured GPIO wire height has 2.5 mm lid clearance at the default dimensions.",
        "1 mm rear component allowance is included above the installed wall screw heads.",
        "Optical checks verify centre paths only, not full emission/receiver angles or IR range.",
        "Checks do not model every flexible cable, solder joint or external plug moulding.",
        "Pilot diameters and fit allowance require a printer-specific trial.",
    ]
    (output / "validation.json").write_text(json.dumps(report, indent=2)+"\n", encoding="utf-8")
    print("Revision {}: {} mm; CAD checks passed. Physical fit remains unverified.".format(
          report["revision"], " x ".join(str(v) for v in new)), flush=True)


if __name__ == "__main__":
    main()

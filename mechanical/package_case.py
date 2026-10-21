"""Make the dimensioned wall template, convenience STLs and versioned print ZIP.

Run after build_case.py, render_case.py and compose_preview.py.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import zipfile


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def wall_template(meta):
    width,height,_ = meta["assembled_dimensions_mm"]
    centres = meta["wall_screw_centres_mm"]
    pitch = centres[1][0]-centres[0][0]
    xs = [p[0] for p in centres]
    cy = height-centres[0][1]
    lx,ly = meta["wall_lock_centre_mm"]
    ly = height-ly
    marks = []
    for x,y in [(xs[0],cy),(xs[1],cy),(lx,ly)]:
        marks.append(f'<circle cx="{x:g}" cy="{y:g}" r="2.3"/>'
                     f'<path d="M{x-4:g} {y:g}H{x+4:g} M{x:g} {y-4:g}V{y+4:g}"/>')
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{width:g}mm" height="{height:g}mm" viewBox="0 0 {width:g} {height:g}">
<title>Raspberry AC revision {meta['revision']} wall drilling template — actual size</title>
<desc>Viewed from the room, top upwards. Main centres are {pitch:g} mm apart, {cy:g} mm below the top. Optional lower restraint at X {lx:g}, {ly:g} mm below top.</desc>
<g fill="none" stroke="#222" stroke-width="0.25">
<rect x="0.3" y="0.3" width="{width-0.6:g}" height="{height-0.6:g}" rx="4.2" stroke-dasharray="2 1"/>
{''.join(marks)}
<path d="M{xs[0]:g} {cy+7:g}H{xs[1]:g} M{xs[0]:g} {cy+5:g}V{cy+9:g} M{xs[1]:g} {cy+5:g}V{cy+9:g}"/>
<path d="M82 15V5 M79 8L82 5L85 8"/>
<path d="M8 60H28 M8 58V62 M28 58V62"/>
</g>
<g fill="#222" font-family="Arial, sans-serif" font-size="2.7" text-anchor="middle">
<text x="{sum(xs)/2:g}" y="{cy+13:g}">{pitch:g} mm — confirm after printing</text>
<text x="82" y="20">TOP</text>
<text x="47" y="9">Raspberry AC — V{meta['revision']}</text>
<text x="47" y="14">{width:g} × {height:g} mm outline</text>
<text x="47" y="45">Viewed from the room · print at 100%</text>
<text x="47" y="50">Slide body down {meta['wall_keyhole_travel_mm']:g} mm to engage</text>
<text x="18" y="66">20 mm</text>
<text x="72" y="59">Optional lower</text>
<text x="72" y="63">restraint screw</text>
</g>
</svg>
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent
    out = (args.output or root/"output").resolve()
    report = json.loads((out/"validation.json").read_text(encoding="utf-8"))
    if report["source_sha256"] != sha256(root/"raspberry_ac_case.scad"):
        raise SystemExit("Source changed after validation. Rebuild before packaging.")
    for part,entry in report["parts"].items():
        path = out/(part+".stl")
        if sha256(path) != entry["sha256"]:
            raise SystemExit(f"Mesh changed after validation: {path}")
        if not entry.get("watertight"):
            raise SystemExit("Package requires the full mesh checks; rebuild without --skip-mesh-check.")
    for check in ["check_case","check_pi_case","check_ir_case","check_electronics",
                  "check_wall_mount","check_optical_paths","check_supports"]:
        if check not in report:
            raise SystemExit(f"Missing CAD check: {check}")
    template = root/"wall-drilling-template.svg"
    template.write_text(wall_template(report),encoding="utf-8")
    files = [(root/name,name) for name in ["README.md","raspberry_ac_case.scad",
              "build_case.py","render_case.py","compose_preview.py","package_case.py",
              "wall-drilling-template.svg"]]
    for name in ["LICENSE", "THIRD_PARTY_NOTICES.md"]:
        # Support both the repository tree and an extracted standalone bundle.
        source = root/name if (root/name).is_file() else root.parent/name
        if not source.is_file():
            raise SystemExit(f"Missing distribution notice: {name}")
        files.append((source,name))
    for part in report["parts"]:
        path = out/(part+".stl")
        shutil.copyfile(path,root/path.name)
        files.append((path,path.name))
    for name in ["case-preview.png","assembled-render.png","interior-render.png",
                 "lid-interior-render.png","validation.json","model-metadata.echo",
                 "hardware-reference.stl","pi-reference.stl","ir-reference.stl"]:
        path = out/name
        if not path.is_file():
            raise SystemExit(f"Missing output: {path}. Finish rendering before packaging.")
        files.append((path,"output/"+name))
    # Guide paths remain valid when the ZIP is extracted.
    files.extend((out/(p+".stl"),"output/"+p+".stl") for p in report["parts"])
    archive = root/f"raspberry-ac-wall-case-v{report['revision']}.zip"
    if report["revision"] != 2:
        raise SystemExit("This packager creates V2 only; preserve the original V1 archive.")
    with zipfile.ZipFile(archive,"w",compression=zipfile.ZIP_DEFLATED) as bundle:
        for path,arcname in files:
            bundle.write(path,arcname)
        manifest = {arcname:sha256(path) for path,arcname in files}
        bundle.writestr("manifest-sha256.json",json.dumps(manifest,indent=2)+"\n")
    with zipfile.ZipFile(archive) as bundle:
        if bundle.testzip() is not None:
            raise SystemExit("ZIP integrity test failed")
        for filename,digest in manifest.items():
            if hashlib.sha256(bundle.read(filename)).hexdigest() != digest:
                raise SystemExit(f"ZIP hash mismatch: {filename}")
    print(f"{archive} ({archive.stat().st_size:,} bytes); {len(files)} files verified")


if __name__ == "__main__":
    main()

"""Native C++ comparison against the Pi codec, planner and sanitized fixtures."""
import argparse
from pathlib import Path
import random
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pi"))
import ac_ir
import toshiba
import energy_planner as planner


def line(*parts):
    return " ".join(map(str, parts))


def cases(captures):
    for path in sorted(captures.glob("*.mode2")):
        try:
            events = ac_ir.parse_capture(path.read_text())
        except ValueError:
            # Noise shorter than a frame. Keep the Pi capture rejection intact.
            continue
        try:
            packets = toshiba.decode_events(events)
        except ValueError:
            yield line("reject", len(events), *(e[1] for e in events))
            continue
        yield line("capture", len(events), *(e[1] for e in events))
        for p in packets:
            packet = bytes.fromhex(p["hex"])
            wave = toshiba.waveform([packet])
            yield line("packet", len(packet), *packet, len(wave), *(e[1] for e in wave))


def plans():
    rng = random.Random(1709)
    for i in range(84):
        n = (92, 96, 100)[i % 3]
        prices = [rng.randrange(-5, 65) * 3125 for _ in range(n)]
        opts = dict(normal_hours=rng.randint(1, 16)/4, normal_consecutive_hours=rng.randint(1, 12)/4,
                    min_recovery_hours=rng.randint(1, 24)/4, minimum_price=.25,
                    minimum_price_difference=0 if i%2 else .3)
        if i in (0,1,2):
            opts = {}
            prices = [200000 if 6<=k<22 or 40<=k<56 else 10000 for k in range(n)]
        if i==3:
            prices = [200000]*n
            opts.update(normal_hours=24, normal_consecutive_hours=12, minimum_price_difference=0)
        cfg = dict(planner.DEFAULT_CONFIG, **opts)
        weekly = .1 if i%5==4 else 3
        rows = [dict(start=k*900,end=k*900+900,price=p/100000) for k,p in enumerate(prices)]
        if "minimum_price_difference" in planner.DEFAULT_CONFIG:
            expected = planner.plan_day(rows, cfg, weekly)
        else:
            # Older Pi releases only expose an absolute floor. Apply the
            # spread to eligibility without changing the mean or ranking.
            import math
            legacy = dict(cfg)
            spread = legacy.pop("minimum_price_difference", 0)
            if spread:
                cut = math.fsum(r["price"]/n for r in rows) + spread
                legacy["minimum_price"] = max(legacy["minimum_price"], cut - 1e-12)
            expected = planner.plan_day(rows, legacy, weekly)
            cfg.setdefault("minimum_price_difference", 0)
        mask = "".join("1" if row["off"] else "0" for row in expected["intervals"])
        yield line("plan",n,weekly,*(int(4*cfg[k]) for k in ("normal_hours","normal_consecutive_hours",
                  "min_recovery_hours")),cfg["minimum_price"],cfg["minimum_price_difference"],
                  *prices, expected["policy"], mask)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--captures", type=Path, default=ROOT/"tests/fixtures")
    options = args.parse_args()
    checks = list(cases(options.captures)) + list(plans())
    assert any(v.startswith("capture ") for v in checks)
    with tempfile.TemporaryDirectory() as work:
        exe = Path(work)/"checks.exe"
        subprocess.run(["g++", "-std=c++11","-Wall","-Wextra","-Werror","-O1",
                        str(Path(__file__).with_name("native.cpp")), "-o", str(exe)],check=True)
        subprocess.run([str(exe)],input="\n".join(checks)+"\n",text=True,check=True)
    print("Passing comparisons", {key:sum(c.startswith(key+" ") for c in checks)
                                  for key in ("capture","reject","packet","plan")})

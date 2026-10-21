"""Open a pairing window over SSH and save its code to a private local file."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seconds", type=int, default=900, metavar="SECONDS",
                        help="Pairing window length, 60..86400 seconds (default: 900)")
    parser.add_argument("--host", default="raspberry-ac",
                        help="SSH host or user@host (default: raspberry-ac)")
    parser.add_argument("--project", default="~/raspberry-ac",
                        help="Installed project directory on the Pi")
    parser.add_argument("--output", type=Path, default=ROOT / ".local/android-pairing.txt",
                        help="Private local destination; never commit this file")
    args = parser.parse_args()
    if not 60 <= args.seconds <= 86400:
        parser.error("--seconds must be between 60 and 86400")
    if args.host.startswith("-") or not args.host.strip():
        parser.error("Supply an SSH host, not an option")
    # Send Python through stdin: SSH joins remote arguments using a shell.
    # Neither project paths nor private codes become shell command text.
    script = """
from pathlib import Path
import subprocess
import sys
project = Path(%r).expanduser()
state = Path.home() / ".local/state/raspberry-ac"
output = state / "network/pairing-code.txt"
subprocess.run([sys.executable, str(project / "ac_api.py"), "--state-dir", str(state),
                "pair", "--seconds", %r, "--output", str(output)], check=True)
""" % (args.project, str(args.seconds))
    subprocess.run(["ssh", "-4", "-o", "BatchMode=yes", args.host, "python3", "-"],
                   input=script, text=True, check=True)
    output = args.output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="pairing-", dir=str(output.parent)) as temporary:
        private_file = Path(temporary) / "code.txt"
        subprocess.run(["scp", "-4", "-o", "BatchMode=yes",
                        args.host + ":.local/state/raspberry-ac/network/pairing-code.txt",
                        str(private_file)], check=True)
        os.chmod(private_file, 0o600)
        os.replace(str(private_file), str(output))
    print("Private pairing instructions saved to " + str(output))


if __name__ == "__main__":
    main()

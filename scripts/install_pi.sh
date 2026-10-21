#!/bin/sh
# Run from a Git checkout or the extracted Raspberry AC Pi release bundle.
set -eu
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec python3 "$script_dir/install_pi.py" "$@"

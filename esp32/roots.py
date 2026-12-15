"""Embed a small TLS root set from PlatformIO's Mozilla bundle. Never disable verification."""
from pathlib import Path
import ssl
import certifi

Import("env")
roots = ssl.create_default_context(cafile=certifi.where())
wanted = {"GTS Root R1", "GTS Root R3", "GTS Root R4", "ISRG Root X1", "ISRG Root X2"}
selected = []
for desc, der in zip(roots.get_ca_certs(), roots.get_ca_certs(binary_form=True)):
    name = dict(kv for entries in desc["subject"] for kv in entries).get("commonName")
    if name in wanted:
        selected.append(ssl.DER_cert_to_PEM_cert(der))
        wanted.remove(name)
if wanted:
    raise RuntimeError("Missing TLS roots: " + repr(wanted))
directory = Path(env.subst("$BUILD_DIR")) / "certs"
directory.mkdir(parents=True, exist_ok=True)
target = directory / "roots.h"
content = '#pragma once\nstatic const char tlsRoots[] = R"PEM(' + "".join(selected) + ')PEM";\n'
if not target.exists() or target.read_text() != content:
    target.write_text(content)
env.Append(CPPPATH=[str(directory)])

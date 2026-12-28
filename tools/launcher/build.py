"""Builds ArcSim.app/Contents/MacOS/ArcSim, for Apple silicon and Intel in one file, on any system.

    pip install ziglang
    python tools/launcher/build.py
"""
import os
import struct
import subprocess
import sys
import tempfile

here = os.path.dirname(os.path.abspath(__file__))
out = os.path.join(here, "../../ArcSim.app/Contents/MacOS/ArcSim")
parts = []
with tempfile.TemporaryDirectory() as tmp:
    for target, cpu, sub in (("x86_64-macos.11.0", 0x01000007, 3), ("aarch64-macos.11.0", 0x0100000C, 0)):
        f = os.path.join(tmp, target)
        subprocess.run([sys.executable, "-m", "ziglang", "cc", "-target", target, "-O2", "-Wall", "-o", f, os.path.join(here, "arcsim.c")], check=True)
        parts.append((cpu, sub, open(f, "rb").read()))
# A "fat" file: a table of the two programs, each starting on a 16 KB boundary.
table, body, at = struct.pack(">II", 0xCAFEBABE, len(parts)), b"", 0x4000
for cpu, sub, data in parts:
    table += struct.pack(">IIIII", cpu, sub, at, len(data), 14)
    data += b"\0" * (-len(data) % 0x4000)
    body += data
    at += len(data)
with open(out, "wb") as f:
    f.write(table.ljust(0x4000, b"\0") + body)
os.chmod(out, 0o755)
print(os.path.getsize(out), "bytes")

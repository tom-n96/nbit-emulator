"""Produce Kbuild DEFINE markers using the actual nBit Clang AST layout."""
import re
import subprocess
import sys
from pathlib import Path

compiler, source, dest = sys.argv[1:]
text = Path(source).read_text()
start = text.index("int main(void)")
markers = []
for line in text[start:].splitlines():
    if "asm volatile" not in line:
        continue
    m = re.search(r'"(\w+)" .*"i" \(([\w()\[\], ]+)\)\);', line)
    if not m:
        sys.exit("Unexpected offset marker: " + line)
    markers.append("const unsigned int nbit_offset_" + m[1] + " = " + m[2] + ";")
if not markers:
    sys.exit("No offset markers")
unit = Path(source).with_suffix(".offsets.c")
unit.write_text(text[:start] + "\n".join(markers))
try:
    ir = subprocess.check_output([compiler, unit], text=True)
finally:
    unit.unlink()
values = re.findall(r"^@nbit_offset_(\w+) = .*constant i32 (\d+),", ir, re.M)
if len(values) != len(markers):
    sys.exit("Missing offset markers")
Path(dest).write_text(''.join(f'.ascii "->{key} {value} nbit"\n' for key, value in values))

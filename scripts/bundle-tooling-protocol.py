#!/usr/bin/env python3
"""Bundles the Deder Tooling Protocol's JSON Schemas (one file per type) into one file with all types under $defs,
for tools that read a single schema over HTTP. Usage: bundle-tooling-protocol.py <schema dir> <output file>"""
import json
import pathlib
import re
import sys

src, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
defs = {}
for file in sorted(src.glob("*.json")):
    schema = json.loads(file.read_text())
    for key in ("$schema", "$id"):
        schema.pop(key, None)
    defs[file.stem] = schema
bundle = {
    "$schema": "https://json-schema.org/draft/2020-12/schema",
    "title": "Deder Tooling Protocol",
    "$defs": defs,
}
text = json.dumps(bundle, indent=2)
text = re.sub(r'"\$ref": "(\w+)\.json"', r'"$ref": "#/$defs/\1"', text)
out.write_text(text + "\n")

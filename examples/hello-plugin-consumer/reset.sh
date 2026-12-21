#!/usr/bin/env bash
set -euo pipefail

echo "=== Setting up hello-plugin-usage ==="

# Clean
rm -rf .metals/ .bsp/ .deder/out/ .deder/logs/ .deder/server.jar

# First publish the hello plugins to ~/.m2
(cd ../hello-plugin && deder exec -t publishLocal)
(cd ../hello-plugin2 && deder exec -t publishLocal)

# Install BSP
mkdir -p .metals
touch .metals/bsp.trace.json
deder bsp install

echo "=== Ready! Try: deder exec -m app -t hello ==="

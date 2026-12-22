#!/bin/sh
# Spustenie bez Dockera na Linuxe a macOS: ./start.sh
set -e
cd "$(dirname "$0")"
[ -d .venv ] || python3 -m venv .venv
.venv/bin/python -m pip install -q --disable-pip-version-check -c constraints.txt -e backend -e mcp
exec .venv/bin/python -m firn

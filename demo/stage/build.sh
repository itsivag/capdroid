#!/bin/bash
# Builds the programs that the takes use, from the Swift files next to this one.
set -e
cd "$(dirname "$0")"
for each in hand backdrop profile; do swiftc -O "$each.swift" -o "$each" & built+=($!); done
for one in "${built[@]}"; do wait "$one"; done

#!/bin/sh
# Renders the Play store PNGs from gen.py's SVGs. Runs inside the image built from ./Dockerfile.
set -eu
cd "$(dirname "$0")"

rsvg-convert -w 512 -h 512 icon.svg -o icon-512.raw.png
# 32-bit sRGB PNG, no timestamps so re-renders are byte-identical.
magick icon-512.raw.png -define png:color-type=6 -define png:exclude-chunks=date,time,tIME icon-512.png
rsvg-convert -w 1024 -h 500 feature-graphic.svg -o feature-graphic.raw.png
# 24-bit PNG, no alpha.
magick feature-graphic.raw.png -alpha off -define png:color-type=2 \
  -define png:exclude-chunks=date,time,tIME feature-graphic.png
rm icon-512.raw.png feature-graphic.raw.png

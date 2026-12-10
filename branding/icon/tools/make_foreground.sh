#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Makes the colour foreground from the operator's 2048 px source by cropping and resizing
# only: the whole source is scaled to 342 px (the mark's farthest point is 33 dp from the
# centre, so it sits inside the 66 dp safe circle), centred on a 432 px transparent canvas
# (108 dp at 4 px per dp), and its outer 8 px are faded to alpha so the background layer
# shows through without a seam. Glow and highlights are kept as they are in the source.
# usage: branding/icon/tools/make_foreground.sh <out.png>   (needs ImageMagick)
set -eu
if [ "$#" -ne 1 ]; then
  echo "usage: make_foreground.sh <out.png>" >&2
  exit 2
fi
TOOLS=$(cd "$(dirname "$0")" && pwd)
SRC=$TOOLS/../source/ferride-logo-2048.png
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
magick -size 342x342 xc: -fx "min(1,min(min(i,j),min(341-i,341-j))/8)" -colorspace gray "$tmp/ramp.png"
magick "$SRC" -resize 342x342 +repage "$tmp/src.png"
magick "$tmp/src.png" "$tmp/ramp.png" -alpha off -compose CopyOpacity -composite "$tmp/faded.png"
magick "$tmp/faded.png" -gravity center -background none -extent 432x432 +repage -strip "$1"

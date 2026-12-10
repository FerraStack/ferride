#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Composes the 512 px store icon from the shipped adaptive-icon drawables: the background
# VectorDrawable and the colour foreground over the 72 dp visible window (the window is
# 288 px of the 432 px foreground, resized to 512 px). verify.sh checks icon-512.png
# against this output.
# usage: branding/icon/tools/store_icon.sh <out.png>   (RES as in build.sh; needs python3,
# rsvg-convert and ImageMagick)
set -eu
if [ "$#" -ne 1 ]; then
  echo "usage: store_icon.sh <out.png>" >&2
  exit 2
fi
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
python3 "$TOOLS/vd2svg.py" "$tmp/bg.svg" 18 18 72 72 "$RES/drawable/ic_launcher_background.xml"
rsvg-convert -w 512 -h 512 "$tmp/bg.svg" -o "$tmp/bg.png"
magick "$RES/drawable-nodpi/ic_launcher_foreground.png" -crop 288x288+72+72 +repage -resize 512x512 "$tmp/fg.png"
magick "$tmp/bg.png" "$tmp/fg.png" -composite -strip "$1"

#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Regenerates the Android drawables from branding/icon/. The background and monochrome
# layers are VectorDrawables converted from their SVG masters. The colour foreground is a
# raster (ic_launcher_foreground.png, made by tools/make_foreground.sh from the operator's
# source) copied to drawable-nodpi, where it is used at its 432 px size (108 dp at 4 px/dp).
# Needs python3. usage (from anywhere): branding/icon/tools/build.sh
set -eu
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
for layer in background monochrome; do
  python3 "$TOOLS/svg2vd.py" "$ICON/ic_launcher_$layer.svg" "$RES/drawable/ic_launcher_$layer.xml" \
    "Generated from branding/icon/ic_launcher_$layer.svg by branding/icon/tools/build.sh; edit the SVG, not this file."
done
mkdir -p "$RES/drawable-nodpi"
cp "$ICON/ic_launcher_foreground.png" "$RES/drawable-nodpi/ic_launcher_foreground.png"

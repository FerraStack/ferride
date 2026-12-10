#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Checks the launcher icon and the Android resources that ship it:
#  1. the colour foreground is the operator's source cropped and resized (make_foreground.sh);
#  2. the shipped foreground is 432 x 432 px and identical to branding/icon/ic_launcher_foreground.png;
#  3. the store icon composed from the shipped drawables (store_icon.sh) matches icon-512.png;
#  4. the monochrome vector's silhouette matches the mark in the colour foreground (AA edges);
#  5. the safe circle: no mark pixel lies beyond 33 dp (132 px) from the centre (checked before 1);
#  6. the background layer is the source background colour (the store window never shows it).
# Needs python3, rsvg-convert and ImageMagick (`magick`, `compare`).
# usage: branding/icon/tools/verify.sh   (no arguments; the limits are fixed below)
set -eu
if [ "$#" -ne 0 ]; then
  echo "usage: verify.sh (takes no arguments; the limits are fixed)" >&2
  exit 2
fi
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
MAX=0.01
# Monochrome: a vector outline against the raster mark. The raster's anti-aliased edges
# (about 1,100 partial pixels at 432 px) give RMSE 0.031 on the approved art; 0.04 leaves
# room for resampler differences between ImageMagick and librsvg versions.
MONO_MAX=0.04
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fail() {
  echo "FAIL: $*" >&2
  exit 1
}
# compare exits 0 (identical), 1 (differ) or 2 (error: missing/unreadable image);
# only 0 and 1 with an output that is exactly one numeric normalised metric count as a
# measurement.
# The images are compared as copies under fixed names inside $tmp, from $tmp, so no
# caller-controlled path (a directory name with parentheses or newlines) can reach
# compare's text, where its warnings quote the file name and could pose as a metric.
# usage: metric <a.png> <b.png>; sets RAW (compare's text) and FRAC (fraction).
NUM='[0-9]+(\.[0-9]+)?([eE][-+]?[0-9]+)?'
metric() {
  if ! cp -- "$1" "$tmp/cmp-a.png" 2>/dev/null || ! cp -- "$2" "$tmp/cmp-b.png" 2>/dev/null; then
    fail "image comparison error: cannot read an input image"
  fi
  status=0
  # compare prints its metric on stderr; -quiet drops libpng/decoder warnings, which
  # compare would otherwise glue onto the metric with no separator.
  RAW=$(cd "$tmp" && magick compare -quiet -metric RMSE cmp-a.png cmp-b.png null: 2>&1) || status=$?
  if [ "$status" -gt 1 ]; then
    fail "image comparison error (exit $status): $RAW"
  fi
  # The whole output must be exactly one "<raw> (<fraction>)" record, with nothing but
  # white space before or after it: a number prepended or appended to the real metric
  # (a wrapper, a warning quoting a pair) is no measurement, so refuse instead of
  # choosing a number. Line breaks are flattened first, so two records stay two records.
  flat=$(printf '%s' "$RAW" | tr '\n\r\t' '   ')
  if ! printf '%s' "$flat" | grep -Eq "^ *$NUM \\($NUM\\) *$"; then
    fail "expected exactly one numeric metric from compare, nothing else: $RAW"
  fi
  FRAC=$(printf '%s' "$flat" | sed 's/.*(\(.*\)) *$/\1/')
}
within() {
  awk -v a="$1" -v m="$2" 'BEGIN { exit !(a <= m) }'
}

FG=$RES/drawable-nodpi/ic_launcher_foreground.png
# 2. size and identity of the shipped raster
size=$(magick identify -format '%w %h' "$FG" 2>/dev/null) || fail "foreground missing or unreadable: $FG"
[ "$size" = "432 432" ] || fail "foreground must be 432 x 432 px, is $size"
cmp -s "$FG" "$ICON/ic_launcher_foreground.png" \
  || fail "shipped foreground differs from branding/icon/ic_launcher_foreground.png"
echo "Foreground: 432 x 432 px, identical to the master"
# 5. safe circle: the mark must not reach beyond 132 px (33 dp) from (216, 216). The mark
# is the colour foreground's pixels that differ from the background (threshold 20 % luma).
magick "$FG" -background black -alpha remove -colorspace gray -threshold 20% "$tmp/mask.png"
beyond=$(magick "$tmp/mask.png" \( -size 432x432 xc:white -fill black -draw "circle 216,216 348,216" \) \
  -compose Multiply -composite -format '%[fx:mean*432*432]' info:)
within "$beyond" 0.5 || fail "$beyond mark pixels lie beyond the 66 dp safe circle"
echo "Safe circle (33 dp): 0 mark pixels beyond it"

# 1. the raster is the source cropped and resized, as make_foreground.sh makes it
sh "$TOOLS/make_foreground.sh" "$tmp/fg-from-source.png"
metric "$tmp/fg-from-source.png" "$FG"
within "$FRAC" "$MAX" || fail "foreground differs from the source by RMSE $RAW (limit $MAX)"
echo "Foreground vs the source resized: RMSE $RAW"

# 3. the store icon
sh "$TOOLS/store_icon.sh" "$tmp/store.png"
metric "$tmp/store.png" "$ICON/icon-512.png"
within "$FRAC" "$MAX" || fail "render differs: store icon composed from the shipped drawables vs icon-512.png, RMSE $RAW (limit $MAX)"
echo "Store icon (drawables composed) vs icon-512.png: RMSE $RAW"

# 4. the monochrome silhouette against the mark in the colour foreground (threshold 20 %
# of luma, which sits between the background and the dark rust faces)
python3 "$TOOLS/vd2svg.py" "$tmp/mono.svg" 0 0 108 108 "$RES/drawable/ic_launcher_monochrome.xml"
rsvg-convert -w 432 -h 432 "$tmp/mono.svg" -o "$tmp/mono.png"
magick "$tmp/mono.png" -alpha extract "$tmp/mono-a.png"
metric "$tmp/mask.png" "$tmp/mono-a.png"
within "$FRAC" "$MONO_MAX" || fail "monochrome silhouette differs from the mark by RMSE $RAW (limit $MONO_MAX)"
echo "Monochrome silhouette vs the mark: RMSE $RAW"

# 6. the background layer is the source's background colour everywhere. The store window
# is covered by the foreground square, so the launcher's mask (outside the square, and the
# faded edge) is where the background shows; compare the whole layer with the flat colour.
python3 "$TOOLS/vd2svg.py" "$tmp/bg-vd.svg" 0 0 108 108 "$RES/drawable/ic_launcher_background.xml"
rsvg-convert -w 108 -h 108 "$tmp/bg-vd.svg" -o "$tmp/bg-vd.png"
magick -size 108x108 xc:'#0D1318' "$tmp/bg-flat.png"
metric "$tmp/bg-vd.png" "$tmp/bg-flat.png"
within "$FRAC" "$MAX" || fail "render differs: background layer is not the source background #0D1318, RMSE $RAW (limit $MAX)"
echo "Background layer vs the source background #0D1318: RMSE $RAW"
echo "OK (limits: RMSE $MAX; monochrome $MONO_MAX)"

# Ferride launcher icon

An origami-ribbon "F" inside an octagonal ribbon ring, drawn in flat colours with no
gradients and no glow. Adaptive icon, 108 dp canvas, artwork inside the 66 dp safe circle
(every vertex within 33 dp of the centre).

| Role | Colour |
| --- | --- |
| Background tile | `#0C1216` |
| Light orange | `#FA7019` |
| Mid orange | `#E8540B` |
| Dark rust | `#A03412` |

| File | What it is |
| --- | --- |
| `icon.svg` | Background and foreground composed (108 x 108). |
| `ic_launcher_background.svg`, `ic_launcher_foreground.svg`, `ic_launcher_monochrome.svg` | The three adaptive-icon layers. Masters for the VectorDrawables. |
| `icon-512.png` | The 72 dp visible window, full-bleed at 512 px (store/listing icon). |
| `preview.png` | Circle, squircle and rounded-square masks, plus 48 px light/dark/themed checks. |

## Provenance

The mark is the operator-supplied ferride logo (December 2026; the chosen final design of
the two logo images supplied for ferride). It is traced as flat vectors in this repository:
the coordinates map from the 2048 px source with `X = 54 + (px - 1024) * 0.0420` and
`Y = 54 + (py - 1024) * 0.0420`. `icon-512.png` is rendered from `icon.svg`:

```
rsvg-convert -w 512 -h 512 window.svg -o branding/icon/icon-512.png   # window.svg = icon.svg with viewBox="18 18 72 72"
```

`preview.png` is built with ImageMagick from `icon-512.png`: three masks (circle, 30 %
rounded square, 12 % rounded square) on top, and 48 px renders on light, dark and the
themed monochrome on `#E8DEF8` below.

## Android resources

`android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml`
are generated from the three layer SVGs (108 x 108 dp viewport, solid fills). `mipmap-anydpi/ic_launcher.xml` wires them as adaptive icon
plus monochrome (themed icon) layer. minSdk is 30, so there are no legacy bitmap mipmaps.

```
branding/icon/tools/build.sh    # SVG layers -> VectorDrawables (python3)
branding/icon/tools/verify.sh   # (no arguments) VectorDrawables -> SVG -> PNG, compared with icon-512.png
```

`tools/svg2vd.py` converts the layers (it accepts only what they use: `<path>` and
`<rect>`, solid or gradient fills and strokes, `stop-opacity`) and refuses anything else:
an unsupported element or attribute (`opacity`, `fill-opacity`, `transform`, `style`, ...)
is an error rather than being dropped, and so is a stroke width of zero or less.
`tools/vd2svg.py` is its independent inverse, so `verify.sh` renders the shipped
VectorDrawables rather than the masters: it rasterises background plus foreground over
the 72 dp window at 512 px with `rsvg-convert`, compares the result with `icon-512.png`
with ImageMagick (limit: RMSE 1 % of full scale, currently about 0.1 %, at most 2 of
255 on any channel from 8-bit alpha rounding) and checks that the monochrome layer has the
same alpha silhouette as the foreground. `vd2svg.py` renders `fillAlpha`, `strokeAlpha`,
`fillType`, stroke width, cap and join, and solid or linear/radial gradient paints. It
decodes all four Android colour literals (`#RGB`, `#ARGB`, `#RRGGBB`, `#AARRGGBB`) and
rejects any other form. Anything it does not render is an error rather than ignored: any
attribute on `<vector>` other than the size and viewport (so `alpha`, `tint`, `tintMode`,
`autoMirrored`, ...), any element other than `<path>`, and any path or gradient attribute
outside the list above (`tools:` design-time attributes are allowed). It also rejects what
Android itself cannot draw or inflate, so the SVG render never stands in for a different
result: a painted stroke whose `strokeWidth` is zero or omitted (Android draws a hairline,
SVG draws nothing), a radial gradient with a radius of zero or less, a gradient with fewer
than two `<item>` stops, and an `<item>` that has child elements. `verify.sh` takes no
arguments (the limit is fixed at RMSE 0.01) and fails when the reference is missing or
unreadable or the comparison gives no numeric result.

The tools are the same files as in the Ferrux repository.

```
python3 -I branding/icon/tools/test_verify.py   # probes: hostile variants must be rejected
```

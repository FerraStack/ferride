# Ferride launcher icon

The operator-supplied ferride logo, carried over as it is: an origami-ribbon "F" inside an
octagonal ribbon ring, with its glow and highlights. The colour foreground is the source
raster itself, cropped and resized only (no redrawing). The background is the source's own
background colour. Adaptive icon, 108 dp canvas (4 px per dp), artwork inside the 66 dp
safe circle (the mark's farthest point is 32.8 dp from the centre).

| Layer | File | Form |
| --- | --- | --- |
| Background | `ic_launcher_background.svg` | flat `#0D1318` (the source's border colour) |
| Foreground | `ic_launcher_foreground.png` | 432 x 432 px raster: the source resized to 342 px, centred, outer 8 px faded to alpha |
| Monochrome | `ic_launcher_monochrome.svg` | one path, the union of the mark outline (themed icon) |

| File | What it is |
| --- | --- |
| `source/ferride-logo-2048.png` | The operator's 2048 px source, byte for byte. |
| `ic_launcher_{background,foreground,monochrome}` | The three adaptive-icon layers (masters for the drawables). |
| `icon.svg` | Background and foreground composed (108 x 108). |
| `icon-512.png` | The 72 dp visible window at 512 px, composed by `tools/store_icon.sh`. |
| `preview.png` | Circle, 30 % and 12 % rounded masks on the store icon, plus 48 px light, dark and themed checks. |

## How the files are made

```
branding/icon/tools/make_foreground.sh branding/icon/ic_launcher_foreground.png  # raster, from source/
branding/icon/tools/build.sh                                                     # drawables
branding/icon/tools/store_icon.sh branding/icon/icon-512.png                     # store icon
```

`make_foreground.sh` scales the 2048 px source to 342 px and centres it on a 432 px
transparent canvas (the mark's radius, 786 source px, becomes 131 px, inside the 132 px safe
circle). The outer 8 px are faded to alpha so the background layer shows through without a
seam (the source's border varies by up to 3 levels). `preview.png` is built with ImageMagick
from `icon-512.png`: masks on top, and 48 px renders on white, black and the themed
monochrome on `#E8DEF8` below.

## Android resources

- `drawable/ic_launcher_background.xml` and `drawable/ic_launcher_monochrome.xml`: VectorDrawables
  generated from the SVG masters by `tools/build.sh`.
- `drawable-nodpi/ic_launcher_foreground.png`: the raster, copied by `tools/build.sh`.
  The adaptive-icon layer draws it at the 108 dp layer size, so it needs no density
  variants (the density qualifier only selects the resource).
- `mipmap-anydpi/ic_launcher.xml` wires them as adaptive icon plus monochrome (themed icon)
  layer. minSdk is 30, so there are no legacy bitmap mipmaps.

## Checks

`tools/verify.sh` (no arguments) checks the shipped files:

1. The foreground is 432 x 432 px and identical to `ic_launcher_foreground.png`.
2. No mark pixel lies beyond the 66 dp safe circle (132 px from the centre).
3. The foreground equals the source resized by `make_foreground.sh` (RMSE limit 0.01).
4. The store icon, composed from the shipped drawables, equals `icon-512.png` (RMSE limit 0.01).
5. The monochrome silhouette matches the mark in the foreground (RMSE limit 0.04). This is
   a vector outline against the raster's anti-aliased edges (about 1,100 partial pixels at
   432 px). The approved art measures 0.031.
6. The background layer is `#0D1318` everywhere (RMSE limit 0.01). The 72 dp window is
   covered by the foreground square, so the store icon never shows the background.

The VectorDrawables are converted back to SVG by `tools/vd2svg.py` for the background and
monochrome checks, and `tools/svg2vd.py` converts the SVG masters, so the verifier renders
what the app ships.

`tools/svg2vd.py` converts the SVG masters (it accepts only what they use: `<path>` and
`<rect>`, solid fills and strokes) and refuses anything else: an unsupported element or
attribute (`opacity`, `fill-opacity`, `transform`, `style`, ...) is an error rather than being
dropped, and so is a stroke width of zero or less. `tools/vd2svg.py` is its independent inverse.
It renders `fillAlpha`, `strokeAlpha`, `fillType`, stroke width, cap and join, and solid or
linear/radial gradient paints. It decodes all four Android colour literals (`#RGB`, `#ARGB`,
`#RRGGBB`, `#AARRGGBB`) and rejects any other form. Anything it does not render is an error
rather than ignored: any attribute on `<vector>` other than the size and viewport, any element
other than `<path>`, and any path or gradient attribute outside the list above (`tools:`
design-time attributes are allowed). It also rejects what Android itself cannot draw or inflate,
so the SVG render never stands in for a different result.

The tools differ from the Ferrux copy: the foreground is a raster, and `verify.sh` checks
it against its source.

```
python3 -I branding/icon/tools/test_verify.py   # probes: hostile variants must be rejected
```

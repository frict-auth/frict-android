"""Writes the Frict artwork: the launcher icon's vector drawables and the Play store SVGs.

The icon is drawn in the 108x108 dp adaptive-icon space. Launchers show the
central 72 dp and only the 66 dp circle around (54, 54) is safe from masks.
"""

from pathlib import Path

STORE = Path(__file__).parent
RES = STORE.parent.parent / "app/src/main/res"

AMBER = "#F2A541"
INK = "#1B1F3B"
NIGHT = "#14213D"
RIDGE = "#24365F"
EMBER = "#F28C28"
CORE = "#FFD166"

# Flame in a 100-unit box: base at y=0, tip at y=-100. The core is cut out.
MARK = (
    "M6 -100 C2 -80 42 -64 42 -32 A42 38 0 0 1 -42 -32 "
    "C-42 -56 -26 -66 -18 -80 C-12 -68 -6 -64 -2 -64 "
    "C-6 -78 -2 -92 6 -100 Z"
)
MARK_CORE = (
    "M9 -66 C8 -54 22 -46 22 -28 A20 18 0 0 1 -18 -28 "
    "C-18 -42 -6 -46 0 -52 C4 -56 8 -60 9 -66 Z"
)
MARK_X, MARK_Y, MARK_SCALE = 54, 80, 0.54

# Feature-graphic flame: an outer flame with a filled core.
FLAME = (
    "M0 -100 C5 -82 40 -60 40 -30 A40 30 0 0 1 -40 -30 "
    "C-40 -48 -30 -60 -22 -72 C-16 -60 -10 -54 -4 -52 "
    "C-6 -70 -6 -84 0 -100 Z"
)
FLAME_CORE = "M0 -60 C10 -46 20 -38 20 -24 A20 18 0 0 1 -20 -24 C-20 -36 -10 -46 0 -60 Z"

FEATURE_W, FEATURE_H = 1024, 500
FEATURE_RIDGE = (
    "M0 430 L150 392 L280 352 L350 386 L470 318 L560 362 L680 262 L780 300 "
    "L880 280 L1024 330 V500 H0 Z"
)
# Three beacons relaying across the peaks, each larger than the last.
FEATURE_RELAY = [(280, 356, 0.95), (470, 322, 1.35), (680, 266, 1.9)]


def vector(body):
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="108dp"\n'
        '    android:height="108dp"\n'
        '    android:viewportWidth="108"\n'
        '    android:viewportHeight="108">\n'
        f"{body}"
        "</vector>\n"
    )


def mark_vector(fill):
    return vector(
        "    <group\n"
        f'        android:scaleX="{MARK_SCALE}"\n'
        f'        android:scaleY="{MARK_SCALE}"\n'
        f'        android:translateX="{MARK_X}"\n'
        f'        android:translateY="{MARK_Y}">\n'
        "        <path\n"
        f'            android:fillColor="{fill}"\n'
        '            android:fillType="evenOdd"\n'
        f'            android:pathData="{MARK} {MARK_CORE}" />\n'
        "    </group>\n"
    )


def mark_svg(fill):
    t = f'transform="translate({MARK_X} {MARK_Y}) scale({MARK_SCALE})"'
    return f'<path {t} fill="{fill}" fill-rule="evenodd" d="{MARK} {MARK_CORE}"/>'


def flame_svg(x, y, scale):
    t = f'transform="translate({x} {y}) scale({scale})"'
    return f'<g {t}><path fill="{EMBER}" d="{FLAME}"/><path fill="{CORE}" d="{FLAME_CORE}"/></g>'


def svg(view_box, width, height, body):
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{view_box}" '
        f'width="{width}" height="{height}">{body}</svg>\n'
    )


def main():
    (RES / "drawable/ic_launcher_foreground.xml").write_text(mark_vector(INK))
    (RES / "drawable/ic_launcher_monochrome.xml").write_text(mark_vector("#FF000000"))
    (RES / "values/ic_launcher.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<resources>\n"
        f'    <color name="ic_launcher_background">{AMBER}</color>\n'
        "</resources>\n"
    )
    # Play masks and shadows the icon itself: a full square of the central 72 dp.
    (STORE / "icon.svg").write_text(
        svg("18 18 72 72", 512, 512, f'<rect width="108" height="108" fill="{AMBER}"/>{mark_svg(INK)}')
    )
    (STORE / "feature-graphic.svg").write_text(
        svg(
            f"0 0 {FEATURE_W} {FEATURE_H}",
            FEATURE_W,
            FEATURE_H,
            f'<rect width="{FEATURE_W}" height="{FEATURE_H}" fill="{NIGHT}"/>'
            f'<path fill="{RIDGE}" d="{FEATURE_RIDGE}"/>'
            + "".join(flame_svg(*f) for f in FEATURE_RELAY),
        )
    )


if __name__ == "__main__":
    main()

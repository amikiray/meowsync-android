#!/usr/bin/env python3
"""gen_pixel_icons.py — pixelarticons svg -> ui/pixel/PixelIcons.kt generator.

Usage:
    python tools/gen_pixel_icons.py --svg-dir /path/to/pixelarticons/svg \
        --out app/src/commonMain/kotlin/io/github/aimkiray/meowsync/ui/pixel/PixelIcons.kt

- Every `<path d="…">` in each listed svg is transcribed verbatim (pixelarticons
  paths are axis-aligned M/h/v/H/V/z rect walks — Compose PathParser eats them
  as-is). Multi-path svgs emit several path args.
- SkipNext/SkipPrevious are self-drawn per DESIGN.md §7.2: the `play` glyph plus
  a 2dp bar; SkipPrevious is the mirror image (x -> 24 - x).
"""
import argparse
import re
import sys
import xml.etree.ElementTree as ET

VIEWBOX = 24.0

# (svg filename, Kotlin property name) — DESIGN.md §7.2 subset
ICON_MAP = [
    ("play", "Play"),
    ("pause", "Pause"),
    ("pause-solid", "PauseSolid"),
    ("stop", "Stop"),
    ("shuffle", "Shuffle"),
    ("repeat", "Repeat"),
    ("repeat-1", "RepeatOne"),
    ("bulletlist", "BulletList"),
    ("badge-captions", "BadgeCaptions"),
    ("download", "Download"),
    ("check", "Check"),
    ("check-double", "CheckDouble"),
    ("loader", "Loader"),
    ("search", "Search"),
    ("sliders", "Sliders"),
    ("clock", "Clock"),
    ("arrow-left", "ArrowLeft"),
    ("chevron-down", "ChevronDown"),
    ("chevron-right", "ChevronRight"),
    ("more-vertical", "MoreVertical"),
    ("close", "Close"),
    ("drag-and-drop", "DragDrop"),
    ("plus", "Plus"),
    ("minus", "Minus"),
    ("warning-diamond", "WarningDiamond"),
    ("square-alert", "SquareAlert"),
    ("info-box", "InfoBox"),
    ("user", "User"),
    ("logout", "Logout"),
    ("login", "Login"),
    ("server", "Server"),
    ("wifi", "Wifi"),
    ("cloud", "Cloud"),
    ("speed-slow", "SpeedSlow"),
    ("speed-medium", "SpeedMedium"),
    ("speed-fast", "SpeedFast"),
    ("badge-hd", "BadgeHd"),
    ("list-box", "ListBox"),
    ("archive", "Archive"),
    ("music", "Music"),
    ("note", "Note"),
    ("image", "Image"),
    ("audio-waveform", "Waveform"),
    ("home", "Home"),
    ("grid-2x2-2", "Grid2x2"),
    ("sort-horizontal", "SortHorizontal"),
    ("filter", "Filter"),
    ("refresh", "Refresh"),
    ("undo", "Undo"),
    ("trash", "Trash"),
    ("pencil", "Pencil"),
    ("eye", "Eye"),
    ("eye-off", "EyeOff"),
    ("lock", "Lock"),
    ("external-link", "ExternalLink"),
    ("heart", "Heart"),
]

PATH_D = re.compile(r'<path[^>]*\sd="([^"]+)"')
TOKEN = re.compile(r"([MmLlHhVvCcSsQqTtAaZz])|(-?\d*\.?\d+(?:e-?\d+)?)")


def extract_paths(svg_file):
    text = open(svg_file, encoding="utf-8").read()
    return PATH_D.findall(text)


def tokenize(d):
    """Yield (command, [numbers]) groups."""
    parts = TOKEN.findall(d)
    i = 0
    while i < len(parts):
        cmd = parts[i][0]
        assert cmd, f"parse error in {d!r}"
        nums = []
        i += 1
        while i < len(parts) and parts[i][1] != "":
            nums.append(float(parts[i][1]))
            i += 1
        yield cmd, nums


def mirror_x(d, width=VIEWBOX):
    """Mirror a path horizontally. Supports the M/m/L/l/H/h/V/v/Z/z command
    subset used by pixelarticons (raises on anything else)."""
    out = []
    for cmd, nums in tokenize(d):
        if cmd in "Zz":
            out.append(cmd)
            continue
        flip = {
            "M": 2, "L": 2, "T": 2,          # absolute pairs
            "m": 2, "l": 2, "t": 2,          # relative pairs
            "H": 1, "V": 0,                  # absolute single coord
            "h": 1, "v": 0,                  # relative single coord
        }.get(cmd)
        if flip is None:
            raise ValueError(f"unsupported command {cmd!r} in {d!r}")
        res = []
        if cmd in "MLTmlt":
            for j in range(0, len(nums), 2):
                x, y = nums[j], nums[j + 1]
                x = (width - x) if cmd.isupper() else -x
                res += [x, y]
        elif cmd == "H":
            res = [width - n for n in nums]
        elif cmd == "h":
            res = [-n for n in nums]
        else:  # V / v
            res = nums
        out.append(cmd + " ".join(f"{n:g}" for n in res))
    return "".join(out)


def fmt_arg(d):
    return '"%s"' % d


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--svg-dir", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    paths = {}
    for svg_name, kotlin_name in ICON_MAP:
        ds = extract_paths(f"{args.svg_dir}/{svg_name}.svg")
        if not ds:
            sys.exit(f"missing svg or path: {svg_name}.svg")
        paths[kotlin_name] = ds

    # Self-drawn transport icons (DESIGN.md §7.2): play + 2px bar.
    play_d = paths["Play"][0]
    paths["SkipNext"] = [play_d, "M18 4h2v16h-2V4z"]
    paths["SkipPrevious"] = ["M4 4h2v16H4V4z", mirror_x(play_d)]

    order = [k for _, k in ICON_MAP] + ["SkipNext", "SkipPrevious"]

    lines = [
        "// GENERATED FILE — tools/gen_pixel_icons.py; do not edit by hand.",
        "// Sources: pixelarticons@2.4.2 (MIT © Gerrit Halfmann). svg `d` strings",
        "// are transcribed verbatim; SkipNext/SkipPrevious are self-drawn",
        "// (play glyph + 2dp bar, mirrored) per DESIGN.md §7.2.",
        "package io.github.aimkiray.meowsync.ui.pixel",
        "",
        "import androidx.compose.ui.graphics.Color",
        "import androidx.compose.ui.graphics.SolidColor",
        "import androidx.compose.ui.graphics.vector.ImageVector",
        "import androidx.compose.ui.graphics.vector.PathParser",
        "import androidx.compose.ui.unit.dp",
        "",
        "/** 24×24 pixel icon set (pixelarticons subset + self-drawn skip keys). */",
        "object PixelIcons {",
    ]
    for name in order:
        ds = paths[name]
        args_str = ",\n    ".join(fmt_arg(d) for d in ds)
        lines.append(
            f'    val {name}: ImageVector by lazy(LazyThreadSafetyMode.NONE) {{\n'
            f'        pixelIcon("{name}", {args_str})\n'
            f'    }}'
        )
    lines += [
        "}",
        "",
        "private fun pixelIcon(name: String, vararg paths: String): ImageVector {",
        "    val builder = ImageVector.Builder(",
        "        name = name,",
        "        defaultWidth = 24.dp,",
        "        defaultHeight = 24.dp,",
        "        viewportWidth = 24f,",
        "        viewportHeight = 24f,",
        "    )",
        "    for (d in paths) {",
        "        builder.addPath(",
        "            pathData = PathParser().parsePathString(d).toNodes(),",
        "            fill = SolidColor(Color.Black),",
        "        )",
        "    }",
        "    return builder.build()",
        "}",
        "",
    ]
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))
    print(f"wrote {args.out}: {len(order)} icons")


if __name__ == "__main__":
    main()

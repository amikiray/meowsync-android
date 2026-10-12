#!/usr/bin/env bash
# subset_font.sh — Fusion Pixel 12px monospaced GB2312 子集化（REDESIGN-SPEC §3.1）。
#
#   1) 下载 release zip:
#      curl -L -o /tmp/fusion-pixel.zip \
#        https://github.com/TakWolf/fusion-pixel-font/releases/download/2026.02.27/fusion-pixel-font-12px-monospaced-ttf-v2026.02.27.zip
#      unzip -o /tmp/fusion-pixel.zip -d /tmp/fusion-pixel
#   2) 运行本脚本（fonttools 需已安装：pip install fonttools）。
#
# Windows 注：pyftsubset 不在 PATH 时用 `python -m fontTools.subset`；
# /tmp 与 Windows Python 路径解析不一致，参数一律给绝对盘符路径。

set -euo pipefail

SRC=${1:-/tmp/fusion-pixel/fusion-pixel-12px-monospaced-zh_hans.ttf}
OUT=${2:-app/src/commonMain/composeResources/font/fusion_pixel_12.ttf}
CHARSET=${3:-/tmp/gb2312.txt}

python - <<'PY' > "$CHARSET"
import sys
chars = [chr(c) for c in range(0x20, 0x7F)]          # ASCII
chars += [chr(c) for c in range(0x3000, 0x303F)]     # CJK 标点
chars += [chr(c) for c in range(0xFF00, 0xFFEF)]     # 全角
chars += '—…·€“”‘’《》【】、。，！？：；（）〈〉「」『』'  # 常用标点兜底
seen = set()
for hi in range(0xA1, 0xF8):
    for lo in range(0xA1, 0xFF):
        try:
            ch = bytes([hi, lo]).decode('gb2312')
            if ch not in seen:
                seen.add(ch)
                chars.append(ch)
        except Exception:
            pass
sys.stdout.write(''.join(chars))
PY

python -m fontTools.subset "$SRC" \
  --text-file="$CHARSET" \
  --output-file="$OUT" \
  --layout-features='*' --glyph-names --no-hinting

echo "subset done: $OUT ($(wc -c < "$OUT") bytes, expected ~1.5-4MB)"

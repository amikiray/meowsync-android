#!/usr/bin/env bash
# subset_font.sh — Fusion Pixel 12px monospaced 白名单码点子集化（REDESIGN-SPEC §3.1）。
#
# 码面口径：不再现场生成 GB2312——f804dae 起打包字体是 21,770 码点大字面
# （全 CJK 统一表意文字块、假名、全半角、Latin/Greek/Cyrillic/Thai/Hebrew 扩展），
# 白名单 tools/pixel_font_charset.txt 即该字面完整码点清单（自打包产物
# fusion_pixel_12.ttf 的 cmap 反生成，UTF-8、无尾换行：--text-file 逐字符读入，
# 混入 \n 会被当成码点）。改字面 = 先改白名单文件，再重跑本脚本。
#
# 白名单重生成（字面变更后收口用，勿追加尾换行）：
#   python3 -c "
#   from fontTools.ttLib import TTFont
#   cps = sorted(TTFont('app/src/commonMain/composeResources/font/fusion_pixel_12.ttf').getBestCmap())
#   open('tools/pixel_font_charset.txt','wb').write(''.join(map(chr, cps)).encode('utf-8'))
#   "
#
# 注：silkfusion_merged_* 另含 15 个码点（NBSP/软连字符/ˆ ˜/组合音符/‹ ›/€/CR），
# 来自与拉丁像素字体的合并步骤，非本脚本字面；CR 经 --text-file 文本读入也保不住
# （universal newlines 会译成 U+000A）。白名单只覆盖 fusion 侧 21,770 码点。
#
#   1) 下载 release zip:
#      curl -L -o /tmp/fusion-pixel.zip \
#        https://github.com/TakWolf/fusion-pixel-font/releases/download/2026.02.27/fusion-pixel-font-12px-monospaced-ttf-v2026.02.27.zip
#      unzip -o /tmp/fusion-pixel.zip -d /tmp/fusion-pixel
#   2) 在仓库根目录运行本脚本（fonttools 需已安装：pip install fonttools）。
#
# Windows 注：pyftsubset / python3 不在 PATH 时用 `python -m fontTools.subset`；
# /tmp 与 Windows Python 路径解析不一致，参数一律给绝对盘符路径。

set -euo pipefail

SRC=${1:-/tmp/fusion-pixel/fusion-pixel-12px-monospaced-zh_hans.ttf}
OUT=${2:-app/src/commonMain/composeResources/font/fusion_pixel_12.ttf}
CHARSET=${3:-tools/pixel_font_charset.txt}

[ -f "$CHARSET" ] || {
  echo "charset whitelist not found: $CHARSET" >&2
  echo "run from repo root, or pass an explicit path as arg 3 (see header comments)" >&2
  exit 1
}

python3 -m fontTools.subset "$SRC" \
  --text-file="$CHARSET" \
  --output-file="$OUT" \
  --layout-features='*' --glyph-names --no-hinting

echo "subset done: $OUT ($(wc -c < "$OUT") bytes, expected ~4.4MB / 21770 cps)"

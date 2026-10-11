#!/usr/bin/env python3
"""merge_font.py — S3 spike 合并字体探针（规格 §6 S3 选项③）。

产出单个 ttf：覆盖集 = Silkscreen cmap ∪ (Fusion Pixel 独占 codepoint)，
即 Android `Typeface.CustomFallbackBuilder` 串 Silkscreen→FusionPixel 的
链式语义的静态固化版——交集 codepoint 取 Silkscreen（=链首字体），
Silkscreen 缺的 CJK/kana 落 Fusion Pixel 字形。系统回退尾巴不在本文件内
（两边都没的 codepoint 仍交给平台回退，与链语义一致）。

两字体 upm 不同（Silkscreen 1000 / Fusion Pixel 1200）——Fusion 侧
glyph 轮廓与 hmtx 一律乘 1000/1200 缩放进 Silkscreen 坐标系，
保证同字号下混排视觉尺度一致。

用法:
  python3 merge_font.py <base.ttf> <fallback.ttf> <out.ttf> <family_name>

依赖: fontTools (pip install fontTools)
"""
import sys

from fontTools import ttLib
from fontTools.misc.transform import Transform
from fontTools.pens.recordingPen import DecomposingRecordingPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.ttGlyphPen import TTGlyphPen


def merge(base_path: str, fb_path: str, out_path: str, family: str) -> None:
    base = ttLib.TTFont(base_path)
    fb = ttLib.TTFont(fb_path)
    scale = base["head"].unitsPerEm / fb["head"].unitsPerEm

    base_cmap = base.getBestCmap()
    fb_cmap = fb.getBestCmap()
    base_names = set(base.getGlyphOrder())
    fb_glyph_set = fb.getGlyphSet()
    fb_glyf = fb["glyf"]

    # 只拿 base 没有的 codepoint —— 交集永远归 base（链首优先）。
    wanted = sorted(cp for cp in fb_cmap if cp not in base_cmap)

    new_glyphs = {}        # cp -> 新 glyph 名
    copied_components = {} # fusion glyph 名 -> base 内新名（组件引用随主 glyph 展开后不再需要）
    xform = Transform(scale, 0, 0, scale, 0, 0)

    for i, cp in enumerate(wanted):
        src_name = fb_cmap[cp]
        # 防名撞：全加 fp_ 前缀 + 序号（base 名表若撞名 glyphOrder 会冲突）
        new_name = f"fp_{i:05d}"
        while new_name in base_names:
            new_name += "_"
        base_names.add(new_name)

        # 解复合 + 缩放：DecomposingRecordingPen 把组件引用展开为轮廓，
        # TransformPen 套 upm 缩放，replay 进 TTGlyphPen 得纯轮廓 glyph。
        rec = DecomposingRecordingPen(fb_glyph_set)
        tp = TransformPen(rec, xform)
        fb_glyph_set[src_name].draw(tp)
        pen = TTGlyphPen(None)
        rec.replay(pen)
        base["glyf"][new_name] = pen.glyph()

        adv, lsb = fb["hmtx"][src_name]
        base["hmtx"][new_name] = (round(adv * scale), round(lsb * scale))
        new_glyphs[cp] = new_name

    # glyphOrder 已由 glyf.__setitem__ 逐 glyph 追加（glyf.glyphOrder 与
    # font.glyphOrder 是同一 list 对象）；maxp.numGlyphs 在 save 时 recalc。
    order = base.getGlyphOrder()
    assert len(order) == len(base["glyf"].glyphs)

    # cmap：所有 unicode 子表补齐新映射
    for table in base["cmap"].tables:
        if table.isUnicode():
            for cp, gname in new_glyphs.items():
                table.cmap[cp] = gname

    # post 3.0：不带 glyph 名（省掉名表维护）
    base["post"].formatType = 3.0
    base["post"].extraNames = []

    # name 表重命名（便于截图对拍时确认加载的是合并体）
    name = base["name"]
    for nid, val in (
        (1, family),
        (2, "Regular"),
        (3, f"{family}-S3spike-merge"),
        (4, f"{family} Regular"),
        (6, f"{family}-Regular"),
    ):
        name.setName(val, nid, 3, 1, 0x409)
        name.setName(val, nid, 1, 0, 0)
    # 去掉 16/17（typographic family）防系统侧拿旧名匹配
    for nid in (16, 17):
        name.removeNames(nameID=nid)

    # head.macStyle 依 base 保持（reg=0 / bold=1 已随 base 文件带入）
    base.save(out_path)

    # 复读校验
    check = ttLib.TTFont(out_path)
    cm = check.getBestCmap()
    missing = [cp for cp in wanted if cp not in cm]
    print(f"merged: {out_path}")
    print(f"  base={base_path} upm={check['head'].unitsPerEm}")
    print(f"  added {len(new_glyphs)} fusion-only cps (missing-after-save={missing[:8]})")
    print(f"  total cmap={len(cm)} glyphs={check['maxp'].numGlyphs}")
    # 交集归属校验：'A' 必须仍指 Silkscreen 原 glyph
    print(f"  sanity 'A' glyph -> {cm.get(0x41)!r} (base kept)")
    check.close()
    base.close()
    fb.close()


if __name__ == "__main__":
    merge(sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4])

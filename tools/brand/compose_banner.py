#!/usr/bin/env python3
"""用真实应用图标合成 1280x720 电视 banner。

banner 结构与原来一致：左侧品牌记号 + 右侧文字。原来左侧是矢量星芒，现在换成真正的
应用图标（圆角方块），文字区域从旧 banner 原样搬过来，保证字形、位置、颜色完全不变。

用法：
  python3 tools/brand/compose_banner.py \\
      <纯背景.png> <应用图标.png> <旧banner.png> <旧背景.png> <输出.png>

依赖：ffmpeg（负责 PNG 与 rgb24 裸数据互转 + 图标缩放），本文件自身只用标准库。
"""
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_art import write_png  # noqa: E402

W, H = 1280, 720
ICON_BOX = 300          # 图标在 banner 上的边长
ICON_CX, ICON_CY = 318, 360   # 与原来星芒记号同中心
CORNER = 0.22           # 圆角半径占边长的比例
TEXT_DIFF = 2           # 判定「文字像素」的色差阈值


def to_raw(png, out):
    subprocess.run(
        ["ffmpeg", "-v", "error", "-i", png, "-f", "rawvideo", "-pix_fmt", "rgb24", out, "-y"],
        check=True)
    return open(out, "rb").read()


def scale_icon(png, size, out):
    subprocess.run(
        ["ffmpeg", "-v", "error", "-i", png, "-vf",
         "scale=%d:%d:flags=lanczos" % (size, size), "-f", "rawvideo", "-pix_fmt", "rgb24",
         out, "-y"], check=True)
    return open(out, "rb").read()


def rounded_mask(n, corner_ratio):
    """返回 n*n 的覆盖率列表（0..1），四角圆角，4x4 超采样抗锯齿。"""
    r = n * corner_ratio
    cov = [0.0] * (n * n)
    SUB = 4
    for y in range(n):
        for x in range(n):
            inside = 0
            for sy in range(SUB):
                for sx in range(SUB):
                    px = x + (sx + 0.5) / SUB
                    py = y + (sy + 0.5) / SUB
                    # 到最近圆角圆心的距离
                    cx = r if px < r else (n - r if px > n - r else px)
                    cy = r if py < r else (n - r if py > n - r else py)
                    if (px - cx) ** 2 + (py - cy) ** 2 <= r * r:
                        inside += 1
            cov[y * n + x] = inside / (SUB * SUB)
    return cov


def main():
    if len(sys.argv) != 6:
        print(__doc__)
        return 1
    bg_png, icon_png, old_banner, old_bg_png, out_png = sys.argv[1:6]
    tmp = tempfile.mkdtemp(prefix="banner-")

    bg = bytearray(to_raw(bg_png, os.path.join(tmp, "bg.raw")))
    old = to_raw(old_banner, os.path.join(tmp, "old.raw"))
    old_bg = to_raw(old_bg_png, os.path.join(tmp, "oldbg.raw"))
    icon = scale_icon(icon_png, ICON_BOX, os.path.join(tmp, "icon.raw"))
    cov = rounded_mask(ICON_BOX, CORNER)

    # 1) 画圆角图标
    x0, y0 = ICON_CX - ICON_BOX // 2, ICON_CY - ICON_BOX // 2
    for iy in range(ICON_BOX):
        y = y0 + iy
        if y < 0 or y >= H:
            continue
        for ix in range(ICON_BOX):
            x = x0 + ix
            if x < 0 or x >= W:
                continue
            a = cov[iy * ICON_BOX + ix]
            if a <= 0:
                continue
            si = (iy * ICON_BOX + ix) * 3
            di = (y * W + x) * 3
            for c in range(3):
                bg[di + c] = int(bg[di + c] * (1 - a) + icon[si + c] * a)

    # 2) 把旧 banner 的文字区域原样盖回来（按色差算覆盖率，连抗锯齿边缘一起搬）
    moved = 0
    for i in range(0, W * H * 3, 3):
        d = max(abs(old[i] - old_bg[i]), abs(old[i + 1] - old_bg[i + 1]), abs(old[i + 2] - old_bg[i + 2]))
        if d < TEXT_DIFF:
            continue
        a = min(1.0, d / 24.0)      # 淡边缘按比例融合，避免出现硬边
        for c in range(3):
            bg[i + c] = int(bg[i + c] * (1 - a) + old[i + c] * a)
        moved += 1

    rows = [bytes(bg[y * W * 3:(y + 1) * W * 3]) for y in range(H)]
    write_png(out_png, W, H, rows)
    print("写出 %s（文字像素 %d 个）" % (out_png, moved))
    return 0


if __name__ == "__main__":
    sys.exit(main())

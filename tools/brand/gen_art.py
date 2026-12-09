#!/usr/bin/env python3
"""星河 TV 品牌图形生成器（纯 Python，无第三方依赖）。

生成：
  app_icon.png    512x512  应用图标（星河 + 主星芒）
  banner_bg.png   1280x720 电视 banner 底图（文字由 ffmpeg 叠加）

设计：深空径向渐变底 + 斜向银河光带 + 随机星点 + 四芒星品牌记号。
用 2 倍超采样后下采样做抗锯齿。
"""
import math
import random
import struct
import sys
import zlib

SS = 2  # 超采样倍率


def write_png(path, w, h, rows):
    """rows: 每行一个 bytes（RGB，长度 w*3）"""
    raw = b"".join(b"\x00" + r for r in rows)

    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
           + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)


def lerp(a, b, t):
    return a + (b - a) * t


def mix(c1, c2, t):
    return tuple(lerp(c1[i], c2[i], t) for i in range(3))


def smoothstep(e0, e1, x):
    if e1 == e0:
        return 0.0
    t = max(0.0, min(1.0, (x - e0) / (e1 - e0)))
    return t * t * (3 - 2 * t)


# ---------------- 场景元素 ----------------

class Scene:
    def __init__(self, w, h, seed=1101):
        self.w, self.h = w, h
        self.rng = random.Random(seed)
        self.stars = []
        self.sparkles = []

    def add_starfield(self, count, band=None):
        """band=(x0,y0,x1,y1,sigma) 表示星点向这条斜线聚集。"""
        rng = self.rng
        for _ in range(count):
            if band and rng.random() < 0.72:
                # 沿光带撒点
                t = rng.random()
                x = lerp(band[0], band[2], t)
                y = lerp(band[1], band[3], t)
                off = rng.gauss(0, band[4])
                nx, ny = self._normal(band)
                x += nx * off
                y += ny * off
            else:
                x = rng.uniform(0, self.w)
                y = rng.uniform(0, self.h)
            r = rng.choice([0.7, 0.7, 0.9, 0.9, 1.1, 1.3, 1.7])
            bright = rng.uniform(0.25, 1.0) ** 1.7
            warm = rng.random() < 0.18
            self.stars.append((x, y, r, bright, warm))

    @staticmethod
    def _normal(band):
        dx, dy = band[2] - band[0], band[3] - band[1]
        L = math.hypot(dx, dy) or 1.0
        return -dy / L, dx / L

    def add_sparkle(self, cx, cy, radius, color, glow=1.0, arms=4):
        self.sparkles.append((cx, cy, radius, color, glow, arms))

    # ---- 渲染 ----
    def _build_grid(self, cell=24):
        self.cell = cell
        grid = {}
        for st in self.stars:
            key = (int(st[0] // cell), int(st[1] // cell))
            grid.setdefault(key, []).append(st)
        self.grid = grid

    def render(self):
        w, h = self.w * SS, self.h * SS
        buf = [None] * h
        band = getattr(self, "band", None)
        self._build_grid()

        # 预计算品牌记号影响范围，加速
        for py in range(h):
            y = py / SS
            row = bytearray(w * 3)
            for px in range(w):
                x = px / SS
                r, g, b = self._bg(x, y, band)
                for (sx, sy, rad, col, glow, arms) in self.sparkles:
                    d = math.hypot(x - sx, y - sy)
                    reach = rad * 3.2
                    if d > reach:
                        continue
                    a = self._sparkle_alpha(x, y, sx, sy, rad, arms)
                    if a > 0:
                        r, g, b = mix((r, g, b), col, a)
                    # 柔光
                    ga = math.exp(-(d / (rad * 1.5)) ** 2) * 0.55 * glow
                    if ga > 0.002:
                        r, g, b = mix((r, g, b), col, min(0.85, ga))
                for (stx, sty, sr, sb, warm) in self._near_stars(x, y):
                    d = math.hypot(x - stx, y - sty)
                    if d < sr:
                        col = (255, 226, 180) if warm else (222, 234, 255)
                        a = sb * (1 - (d / sr) ** 2)
                        r, g, b = mix((r, g, b), col, min(1.0, a))
                row[px * 3] = int(max(0, min(255, r)))
                row[px * 3 + 1] = int(max(0, min(255, g)))
                row[px * 3 + 2] = int(max(0, min(255, b)))
            buf[py] = bytes(row)
        return self._downsample(buf, w, h)

    def _bg(self, x, y, band):
        w, h = self.w, self.h
        # 径向渐变：偏上偏中的深空
        cx, cy = w * 0.5, h * 0.42
        d = math.hypot((x - cx) / (w * 0.72), (y - cy) / (h * 0.72))
        base = mix((26, 37, 68), (7, 10, 18), smoothstep(0.0, 1.25, d))
        # 银河光带
        if band:
            nx, ny = self._normal(band)
            dist = abs((x - band[0]) * nx + (y - band[1]) * ny)
            glow = math.exp(-(dist / band[4]) ** 2)
            base = mix(base, (74, 96, 158), glow * 0.55)
            core = math.exp(-(dist / (band[4] * 0.34)) ** 2)
            base = mix(base, (128, 152, 214), core * 0.28)
        return base

    @staticmethod
    def _sparkle_alpha(x, y, cx, cy, rad, arms):
        """四芒星：|dx|^p + |dy|^p 的星形遮罩，p<1 产生凹边。"""
        dx, dy = (x - cx) / rad, (y - cy) / rad
        p = 0.42
        v = abs(dx) ** p + abs(dy) ** p
        if v >= 1.0:
            return 0.0
        edge = 1.0 - v
        return smoothstep(0.0, 0.16, edge) * 0.97

    def _near_stars(self, x, y):
        c = self.cell
        cx, cy = int(x // c), int(y // c)
        out = []
        for gx in (cx - 1, cx, cx + 1):
            for gy in (cy - 1, cy, cy + 1):
                b = self.grid.get((gx, gy))
                if b:
                    out.extend(b)
        return out

    @staticmethod
    def _downsample(rows, w, h):
        ow, oh = w // SS, h // SS
        out = []
        for oy in range(oh):
            row = bytearray(ow * 3)
            for ox in range(ow):
                rs = gs = bs = 0
                for dy in range(SS):
                    src = rows[oy * SS + dy]
                    base = (ox * SS) * 3
                    for dx in range(SS):
                        i = base + dx * 3
                        rs += src[i]
                        gs += src[i + 1]
                        bs += src[i + 2]
                n = SS * SS
                row[ox * 3] = rs // n
                row[ox * 3 + 1] = gs // n
                row[ox * 3 + 2] = bs // n
            out.append(bytes(row))
        return out


ACCENT = (108, 140, 255)
SPARK = (255, 246, 232)


def make_icon(path):
    s = Scene(512, 512, seed=1101)
    s.band = (-40, 470, 552, 130, 74)
    s.add_starfield(190, s.band)
    s.add_sparkle(292, 236, 108, SPARK, glow=1.15)
    s.add_sparkle(150, 352, 30, ACCENT, glow=0.85)
    s.add_sparkle(392, 138, 20, ACCENT, glow=0.75)
    rows = s.render()
    write_png(path, 512, 512, rows)
    print("wrote", path)


def make_banner_bg(path, with_mark=True):
    """with_mark=False 时不画左侧的星芒记号，留给真实应用图标合成用。"""
    s = Scene(1280, 720, seed=2027)
    s.band = (-60, 700, 1340, 90, 96)
    s.add_starfield(420, s.band)
    if with_mark:
        s.add_sparkle(318, 360, 132, SPARK, glow=1.2)
        s.add_sparkle(196, 502, 34, ACCENT, glow=0.85)
        s.add_sparkle(452, 210, 24, ACCENT, glow=0.75)
    rows = s.render()
    write_png(path, 1280, 720, rows)
    print("wrote", path)


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    make_icon(out + "/app_icon.png")
    make_banner_bg(out + "/banner_bg.png")

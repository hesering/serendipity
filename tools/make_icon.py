#!/usr/bin/env python3
"""生成 Serendipity 的启动图标(mipmap PNG + 自适应图标前景)。

设计:渐变底 + 两张交叠的照片卡(前卡上"抠出"太阳和山,露出底色)+ 右上角一颗四角星。
全部代码画出来,不依赖任何资源文件。
"""
from PIL import Image, ImageDraw, ImageFilter
import numpy as np, os, math

S = 1024
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "res")

# ---------------- 背景渐变 ----------------
y, x = np.mgrid[0:S, 0:S]
t = (x + y) / (2.0 * (S - 1))
c1 = np.array([88, 104, 255], dtype=float)     # #5868FF
c2 = np.array([176, 84, 246], dtype=float)     # #B054F6
rgb = c1[None, None, :] * (1 - t[..., None]) + c2[None, None, :] * t[..., None]

# 左上角一团柔光,让渐变不那么"平"
d = np.sqrt((x - S * 0.18) ** 2 + (y - S * 0.12) ** 2) / (S * 0.9)
glow = np.clip((1 - d) ** 2, 0, 1)[..., None] * 0.22
rgb = rgb + (255 - rgb) * glow

# 底部压暗一点,增加层次
vy = np.clip((y / S - 0.55) / 0.45, 0, 1)[..., None] ** 1.6
rgb = rgb * (1 - 0.16 * vy)

bg = Image.fromarray(np.clip(rgb, 0, 255).astype(np.uint8), "RGB").convert("RGBA")


def rounded_mask(size, box, radius):
    m = Image.new("L", (size, size), 0)
    ImageDraw.Draw(m).rounded_rectangle(box, radius=radius, fill=255)
    return m


# ---------------- 图标形状(在一个 1024 画布里,居中) ----------------
def glyph(scale=1.0):
    """返回 L 通道的图形遮罩"""
    g = Image.new("L", (S, S), 0)

    # 卡片尺寸
    cw, ch = int(500 * scale), int(378 * scale)
    cx, cy = S // 2, S // 2
    r = int(72 * scale)

    # 后面那张卡:左上偏移 + 旋转 -9 度,半透明
    back = Image.new("L", (S, S), 0)
    bx0, by0 = cx - cw // 2 - int(40 * scale), cy - ch // 2 - int(64 * scale)
    ImageDraw.Draw(back).rounded_rectangle(
        [bx0, by0, bx0 + cw, by0 + ch], radius=r, fill=115)
    back = back.rotate(-9, resample=Image.BICUBIC, center=(cx, cy))
    g = Image.fromarray(np.maximum(np.array(g), np.array(back)), "L")

    # 前面那张卡:白色描边的相框(里面是透明的,露出底色)+ 太阳 + 山
    fx0, fy0 = cx - cw // 2 + int(26 * scale), cy - ch // 2 + int(52 * scale)
    front = Image.new("L", (S, S), 0)
    fd = ImageDraw.Draw(front)
    stroke = int(46 * scale)
    fd.rounded_rectangle([fx0, fy0, fx0 + cw, fy0 + ch],
                         radius=r, outline=255, width=stroke)
    # 太阳
    sr = int(38 * scale)
    scx, scy = fx0 + int(132 * scale), fy0 + int(118 * scale)
    fd.ellipse([scx - sr, scy - sr, scx + sr, scy + sr], fill=255)
    # 山:躺在框底,和边框留一点缝
    base = fy0 + ch - int(30 * scale)
    fd.polygon([(fx0 + int(46 * scale), base),
                (fx0 + int(232 * scale), fy0 + ch - int(216 * scale)),
                (fx0 + int(418 * scale), base)], fill=255)
    g = Image.fromarray(np.maximum(np.array(g), np.array(front)), "L")

    # 右上角的四角星(Serendipity:忽然发现的那点光)
    st = Image.new("L", (S, S), 0)
    sd = ImageDraw.Draw(st)
    scx = cx + cw // 2 - int(10 * scale)
    scy = cy - ch // 2 - int(70 * scale)
    R, rr = int(96 * scale), int(20 * scale)
    pts = []
    for i in range(8):
        a = math.pi / 4 * i - math.pi / 2
        rad = R if i % 2 == 0 else rr
        pts.append((scx + rad * math.cos(a), scy + rad * math.sin(a)))
    sd.polygon(pts, fill=255)
    st = st.filter(ImageFilter.GaussianBlur(int(1.2 * scale)))
    g = Image.fromarray(np.maximum(np.array(g), np.array(st)), "L")
    return g


G = glyph(1.0)

# 完整图标(圆角方块 + 图形)
icon = Image.new("RGBA", (S, S), (0, 0, 0, 0))
card_mask = rounded_mask(S, [0, 0, S - 1, S - 1], int(S * 0.225))
icon.paste(bg, (0, 0), card_mask)
white = Image.new("RGBA", (S, S), (255, 255, 255, 255))
icon.paste(white, (0, 0), G)

# 自适应图标前景:图形缩到 61%(108dp 画布里的 66dp 安全区)
fg_big = Image.new("RGBA", (S, S), (0, 0, 0, 0))
gs = glyph(0.61)
fg_big.paste(white, (0, 0), gs)

sizes_full = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
sizes_fg = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

for d, px in sizes_full.items():
    p = os.path.join(OUT, "mipmap-" + d, "ic_launcher.png")
    icon.resize((px, px), Image.LANCZOS).save(p)
for d, px in sizes_fg.items():
    p = os.path.join(OUT, "mipmap-" + d, "ic_launcher_fg.png")
    fg_big.resize((px, px), Image.LANCZOS).save(p)

os.makedirs(os.path.join(OUT, "..", "..", "docs"), exist_ok=True)
icon.resize((512, 512), Image.LANCZOS).save(
    os.path.join(os.path.dirname(__file__), "..", "docs", "icon.png"))
print("icons written")

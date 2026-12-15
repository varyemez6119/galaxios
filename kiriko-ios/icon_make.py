import cairocffi as cairo, math, sys

S = 1024
surf = cairo.ImageSurface(cairo.FORMAT_RGB24, S, S)
c = cairo.Context(surf)
cx = cy = S / 2

ORANGE = (1.0, 0.373, 0.122)
BLUE = (0.157, 0.741, 1.0)

# Arka plan: koyu lacivertten siyaha radyal geçiş
g = cairo.RadialGradient(cx, cy * 0.85, 40, cx, cy, S * 0.75)
g.add_color_stop_rgb(0, 0.07, 0.10, 0.17)
g.add_color_stop_rgb(0.55, 0.025, 0.03, 0.05)
g.add_color_stop_rgb(1, 0.0, 0.0, 0.0)
c.set_source(g)
c.paint()

# İnce HUD ızgarası
c.set_line_width(2)
c.set_source_rgba(*BLUE, 0.06)
for i in range(0, S + 1, 64):
    c.move_to(i, 0); c.line_to(i, S)
    c.move_to(0, i); c.line_to(S, i)
c.stroke()

def glow_stroke(color, width, alpha=1.0, glow=True):
    path = c.copy_path()
    if glow:
        for w, a in [(width * 5, 0.06), (width * 3, 0.10), (width * 1.8, 0.18)]:
            c.new_path(); c.append_path(path)
            c.set_source_rgba(*color, a * alpha); c.set_line_width(w); c.stroke()
    c.new_path(); c.append_path(path)
    c.set_source_rgba(*color, alpha); c.set_line_width(width); c.stroke()

def arc(r, a0, a1):
    c.new_path(); c.arc(cx, cy, r, math.radians(a0), math.radians(a1))

c.set_line_cap(cairo.LINE_CAP_ROUND)

# Dış gösterge yayı (turuncu, 240°) ve sönük arka iz
R = 395
arc(R, 150, 390); glow_stroke((1, 1, 1), 34, 0.07, glow=False)
arc(R, 150, 330); glow_stroke(ORANGE, 34)

# Gösterge çentikleri
c.set_line_cap(cairo.LINE_CAP_BUTT)
for i in range(25):
    a = math.radians(150 + 240 * i / 24)
    major = i % 4 == 0
    r1 = R - 42 - (26 if major else 12)
    c.new_path()
    c.move_to(cx + math.cos(a) * (R - 42), cy + math.sin(a) * (R - 42))
    c.line_to(cx + math.cos(a) * r1, cy + math.sin(a) * r1)
    c.set_source_rgba(*BLUE, 0.9 if major else 0.45)
    c.set_line_width(7 if major else 4)
    c.stroke()
c.set_line_cap(cairo.LINE_CAP_ROUND)

# İç mavi halka parçaları (holografik)
for a0 in (200, 320, 80):
    arc(292, a0, a0 + 70); glow_stroke(BLUE, 8)

# İbre ucu: yayın bittiği noktada parlak nokta
a = math.radians(330)
px, py = cx + math.cos(a) * R, cy + math.sin(a) * R
for rr, al in [(46, 0.10), (32, 0.2), (20, 1.0)]:
    c.new_path(); c.arc(px, py, rr, 0, 2 * math.pi)
    c.set_source_rgba(1, 0.75 if al == 1 else 0.45, 0.5 if al == 1 else 0.2, al); c.fill()

# Ortadaki geometrik "K"
def k_path():
    c.new_path()
    x0, top, bot, w = cx - 150, cy - 190, cy + 190, 78
    pts = [(x0, top), (x0 + w, top), (x0 + w, cy - 40), (cx + 100, top), (cx + 205, top), (x0 + w + 75, cy),
           (cx + 205, bot), (cx + 100, bot), (x0 + w, cy + 40), (x0 + w, bot), (x0, bot)]
    c.move_to(*pts[0])
    for p in pts[1:]: c.line_to(*p)
    c.close_path()

k_path()
path = c.copy_path()
for w, a in [(60, 0.05), (36, 0.10), (18, 0.22)]:
    c.new_path(); c.append_path(path); c.set_source_rgba(*BLUE, a); c.set_line_width(w)
    c.set_line_join(cairo.LINE_JOIN_ROUND); c.stroke()
c.new_path(); c.append_path(path)
kg = cairo.LinearGradient(0, cy - 190, 0, cy + 190)
kg.add_color_stop_rgb(0, 1, 1, 1)
kg.add_color_stop_rgb(1, 0.72, 0.9, 1)
c.set_source(kg); c.fill()

# Köşe parantezleri (HUD nişangahı)
c.set_line_cap(cairo.LINE_CAP_SQUARE)
m, L = 120, 70
for sx, sy in [(-1, -1), (1, -1), (1, 1), (-1, 1)]:
    x = cx + sx * (S / 2 - m); y = cy + sy * (S / 2 - m)
    c.new_path(); c.move_to(x - sx * L, y); c.line_to(x, y); c.line_to(x, y - sy * L)
    c.set_source_rgba(*BLUE, 0.55); c.set_line_width(8); c.stroke()

out = sys.argv[1] if len(sys.argv) > 1 else "icon.png"
surf.write_to_png(out)

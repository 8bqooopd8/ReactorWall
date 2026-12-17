#!/usr/bin/env python3
# 预览渲染：不进 Android，用与 Scene.java 相同的几何/高度/配色公式做软件光栅化。
import math
import os
import numpy as np
from PIL import Image, ImageDraw

W, H = 720, 1560
FOV = 40.0
EYE_LIGHT = np.array([0.30, 0.88, 0.36]); EYE_LIGHT /= np.linalg.norm(EYE_LIGHT)

DEEP = np.array([0.015, 0.070, 0.100])
CYAN = np.array([0.100, 0.460, 0.560])
SODIUM = np.array([1.0, 0.58, 0.10])
TAN = np.array([0.40, 0.33, 0.19])

SENS = 1.6
TIGHT = 1.04
COUNT = 800
RINGS = 17

CAM = {
    "needle": (np.array([0.0, 2.35, 3.75]), np.array([0.0, 0.15, 0.0])),
    "voxel":  (np.array([0.0, 2.45, 3.55]), np.array([0.0, 0.12, 0.0])),
}
H_MAX = {"needle": 0.560, "voxel": 0.078 * 6}
STEP = 0.078
WIDTH = {"needle": 0.0026, "voxel": 0.040}


def look_at(eye, target, up=np.array([0.0, 1.0, 0.0])):
    f = target - eye; f /= np.linalg.norm(f)
    s = np.cross(f, up); s /= np.linalg.norm(s)
    u = np.cross(s, f)
    m = np.eye(4)
    m[0, :3] = s; m[1, :3] = u; m[2, :3] = -f
    m[0, 3] = -s @ eye; m[1, 3] = -u @ eye; m[2, 3] = f @ eye
    return m


def perspective(fovy, aspect, near=0.1, far=30.0):
    t = 1.0 / math.tan(math.radians(fovy) / 2)
    m = np.zeros((4, 4))
    m[0, 0] = t / aspect
    m[1, 1] = t
    m[2, 2] = (far + near) / (near - far)
    m[2, 3] = 2 * far * near / (near - far)
    m[3, 2] = -1
    return m


def make_vp(style):
    eye, target = CAM[style]
    return perspective(FOV, W / H) @ look_at(eye, target), eye


def project(VP, pts):
    p = np.hstack([pts, np.ones((len(pts), 1))])
    c = (VP @ p.T).T
    ndc = c[:, :3] / c[:, 3:4]
    x = (ndc[:, 0] * 0.5 + 0.5) * W
    y = (1 - (ndc[:, 1] * 0.5 + 0.5)) * H
    return np.stack([x, y], axis=1), c[:, 3]


def build_pillars(count=COUNT, tight=TIGHT):
    r0, r1 = 0.155 * tight, 1.000 * tight
    rr = [r0 + (r1 - r0) * i / (RINGS - 1) for i in range(RINGS)]
    s = 0.062
    rn = [6] * RINGS
    for _ in range(5):
        rn = [max(6, int(round(2 * math.pi * r / s))) for r in rr]
        total = sum(rn)
        if abs(total - count) <= max(6, count // 150):
            break
        s *= total / count
    rnd = np.random.RandomState(20240101)
    out = []
    for i, r in enumerate(rr):
        band = (1.0 - (r - r0) / max(1e-4, r1 - r0)) * 7.0
        phase = i * 0.37
        n = rn[i]
        for j in range(n):
            a = j * 2 * math.pi / n + phase
            out.append((math.cos(a) * r * 0.62, math.sin(a) * r * 1.12,
                        band, 0.3 + rnd.rand() * 0.7, i))
    return out


def mix(a, b, k):
    k = max(0.0, min(1.0, k))
    return a * (1 - k) + b * k


def background():
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    cx, cy = W * 0.5, H * 0.60
    dx = (xx - cx) / (W * 0.66)
    dy = (yy - cy) / (H * 0.42)
    r = np.sqrt(dx * dx + dy * dy)
    base = np.array([0.012, 0.018, 0.026], dtype=np.float32)
    glow = np.clip(1.0 - r / 1.45, 0, 1) ** 2
    img = base[None, None, :] + glow[:, :, None] * np.array([0.030, 0.075, 0.095], dtype=np.float32)
    rings = 0.5 + 0.5 * np.sin(r * 13.0 - 0.4)
    img += (rings * np.clip(1.0 - r / 1.15, 0, 1))[:, :, None] * np.array([0.010, 0.034, 0.044], dtype=np.float32)
    vig = np.clip(1.25 - 0.9 * np.sqrt(((xx - W / 2) / (W / 2)) ** 2 + ((yy - H / 2) / (H / 2)) ** 2), 0.30, 1.0)
    img *= vig[:, :, None] * 0.88
    return Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8), "RGB")


def render(style, energies, t, path):
    base = background()
    draw = ImageDraw.Draw(base, "RGB")
    pillars = build_pillars()
    VP, eye = make_vp(style)
    hmax = H_MAX[style]
    w = WIDTH[style]
    faces = []

    for (x, z, band, var, ring) in pillars:
        e = energies[int(min(7, max(0, round(band))))]
        g = min(1.0, max(0.0, e * SENS)) ** 0.90 * (0.93 + 0.07 * var)
        breath = 0.95 + 0.05 * math.sin(t * 0.85 + band * 0.75)

        rr = math.hypot(x, z)
        k = max(0.0, min(1.0, (rr - 0.65) / (1.95 - 0.65)))
        edge = 1.0 - k * k * (3 - 2 * k)
        fade = 1.0 - (1.0 - edge) * 0.55

        if style == "voxel":
            levels = max(1, int(round(g * 6)))
            hw = w * 0.5
            for lv in range(levels):
                y0 = lv * STEP
                y1 = y0 + STEP - 0.004
                half = hw - lv * 0.0008
                for n, cx, cz, lit in (
                    (np.array([0, 0, 1.0]), x, z + half, 0.95),
                    (np.array([0, 0, -1.0]), x, z - half, 0.35),
                    (np.array([1.0, 0, 0]), x + half, z, 0.62),
                    (np.array([-1.0, 0, 0]), x - half, z, 0.42),
                ):
                    if np.dot(n, eye - np.array([cx, y1, cz])) <= 0:
                        continue
                    body = mix(DEEP, CYAN, 0.45) * (0.62 + 0.38 * lit)
                    seg = [(y0, y0 + (y1 - y0) * 0.72, body),
                           (y0 + (y1 - y0) * 0.72, y1, mix(body, TAN, 0.80))]
                    for fy0, fy1, col in seg:
                        if n[2] > 0.5:
                            qp = np.array([[x - half, fy0, z + half], [x + half, fy0, z + half],
                                           [x + half, fy1, z + half], [x - half, fy1, z + half]])
                        elif n[2] < -0.5:
                            qp = np.array([[x + half, fy0, z - half], [x - half, fy0, z - half],
                                           [x - half, fy1, z - half], [x + half, fy1, z - half]])
                        elif n[0] > 0.5:
                            qp = np.array([[x + half, fy0, z + half], [x + half, fy0, z - half],
                                           [x + half, fy1, z - half], [x + half, fy1, z + half]])
                        else:
                            qp = np.array([[x - half, fy0, z - half], [x - half, fy0, z + half],
                                           [x - half, fy1, z + half], [x - half, fy1, z - half]])
                        scr, _ = project(VP, qp)
                        faces.append((float(np.mean(scr[:, 1])), [tuple(p) for p in scr],
                                      tuple((np.clip(col * fade, 0, 1) * 255).astype(int))))
                top = TAN * (0.92 + 0.10 * (ring % 3))
                scr, _ = project(VP, np.array([
                    [x - half, levels*STEP-0.004, z - half], [x + half, levels*STEP-0.004, z - half],
                    [x + half, levels*STEP-0.004, z + half], [x - half, levels*STEP-0.004, z + half]]))
                faces.append((float(np.mean(scr[:, 1])), [tuple(p) for p in scr],
                              tuple((np.clip(top * fade, 0, 1) * 255).astype(int))))
        else:
            h = (0.030 + g * hmax) * breath
            hw = w * 0.5
            corners = np.array([
                [x - hw, 0, z - hw], [x + hw, 0, z - hw], [x + hw, 0, z + hw], [x - hw, 0, z + hw],
                [x - hw, h, z - hw], [x + hw, h, z - hw], [x + hw, h, z + hw], [x - hw, h, z + hw]])
            hgn = min(1.0, h / (hmax * 1.05))
            for idxs, n in (
                ([0, 1, 5, 4], np.array([0, 0, -1.0])),
                ([3, 2, 6, 7], np.array([0, 0, 1.0])),
                ([0, 3, 7, 4], np.array([-1.0, 0, 0])),
                ([1, 2, 6, 5], np.array([1.0, 0, 0])),
            ):
                if np.dot(n, eye - np.array([x, h * 0.5, z])) <= 0:
                    continue
                lit = max(0.0, float(np.dot(n, EYE_LIGHT)))
                body = mix(DEEP, CYAN, hgn * 0.9) * (0.55 + 0.45 * lit)
                for f0, f1 in ((0.0, 0.74), (0.74, 1.0)):
                    pts = []
                    for i, fr in ((idxs[0], f0), (idxs[1], f0), (idxs[1], f1), (idxs[0], f1)):
                        p = corners[i].copy(); p[1] = h * fr; pts.append(p)
                    scr, _ = project(VP, np.array(pts))
                    col = body if f1 <= 0.74 else mix(body, SODIUM * (0.45 + 0.85 * hgn), 0.85)
                    faces.append((float(np.mean(scr[:, 1])), [tuple(p) for p in scr],
                                  tuple((np.clip(col * fade, 0, 1) * 255).astype(int))))
            top = mix(mix(DEEP, CYAN, hgn * 0.9), np.array([0.020, 0.090, 0.115]) * (0.60 + 0.80 * hgn), 0.45)
            scr, _ = project(VP, corners[4:8])
            faces.append((float(np.mean(scr[:, 1])), [tuple(p) for p in scr],
                          tuple((np.clip(top * fade, 0, 1) * 255).astype(int))))

    faces.sort(key=lambda f: -f[0])
    for _, pts, col in faces:
        draw.polygon(pts, fill=col)

    rnd = np.random.RandomState(20241213)
    pts = []
    for _ in range(190):
        a = rnd.rand() * 2 * math.pi
        r = rnd.rand() * 1.35 + 0.15
        pts.append([math.cos(a) * r, 0.05 + rnd.rand() * 0.90, math.sin(a) * r])
    scr, _ = project(VP, np.array(pts))
    for (sx, sy) in scr:
        if 0 <= sx < W and 0 <= sy < H:
            draw.ellipse([sx - 1, sy - 1, sx + 1, sy + 1], fill=(255, 200, 120))

    base.save(path)
    print("saved", path)


idle = [0.055 + 0.030 * math.sin(3 * 0.9 + i * 0.55) + i * 0.004 for i in range(8)]
active = [0.34, 0.29, 0.23, 0.18, 0.15, 0.12, 0.10, 0.08]

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "preview") + os.sep
render("needle", idle, 3.0, OUT + "01-needle-idle.png")
render("needle", active, 3.0, OUT + "02-needle-active.png")
render("voxel", idle, 3.0, OUT + "03-voxel-idle.png")
render("voxel", active, 3.0, OUT + "04-voxel-active.png")
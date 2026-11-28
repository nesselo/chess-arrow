#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
chess_helper.py — шахматный помощник для Termux (Android).

Ты делаешь обычный скриншот партии -> скрипт находит доску, распознаёт фигуры,
спрашивает Stockfish и показывает лучшие ходы с объяснением.

  python chess_helper.py learn   # 1 раз: обучение по скриншоту СТАРТОВОЙ позиции
  python chess_helper.py once    # разобрать последний скриншот (или файл)
  python chess_helper.py watch   # следить за папкой и разбирать каждый новый скриншот
  python chess_helper.py live    # само смотрит на экран (через adb) и присылает уведомление с ходом

Используй для тренировки: против бота, в разборе партий, в играх без рейтинга.
В живых партиях против людей подсказки движка — это читерство.
"""

import argparse
import atexit
import hashlib
import io
import os
import shutil
import struct
import subprocess
import sys
import time
from collections import deque
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

try:
    import chess
    import chess.engine
except ImportError:  # python-chess нужен только для подсказок, не для распознавания
    chess = None

CFG_DIR = Path.home() / ".chess_helper"
TPL_PATH = CFG_DIR / "templates.npz"      # старый одиночный файл
PROFILE_DIR = CFG_DIR / "profiles"
IMG_EXT = (".png", ".jpg", ".jpeg", ".webp")

K = 48        # размер клетки после нормализации (пикселей)
SIG = 24      # размер «отпечатка» фигуры
PROFILE_MAX_ERR = 0.06   # если фигуры хуже похожи на образцы — это незнакомое приложение
THR = 60      # насколько пиксель должен отличаться от фона клетки, чтобы считаться фигурой
LUMA = np.array([0.299, 0.587, 0.114], dtype=np.float32)

BACK_RANK = ["r", "n", "b", "q", "k", "b", "n", "r"]
BACK_RANK_FLIPPED = ["r", "n", "b", "k", "q", "b", "n", "r"]

# ---------------------------------------------------------------- скриншоты


def screenshot_dirs(extra=None):
    home = Path.home()
    cands = [extra] if extra else []
    cands += [
        home / "storage/shared/Pictures/Screenshots",
        home / "storage/shared/DCIM/Screenshots",
        home / "storage/dcim/Screenshots",
        home / "storage/pictures/Screenshots",
        "/sdcard/Pictures/Screenshots",
        "/sdcard/DCIM/Screenshots",
    ]
    out = []
    for c in cands:
        p = Path(c).expanduser()
        if p.is_dir() and p not in out:
            out.append(p)
    return out


def list_images(dirs):
    files = []
    for d in dirs:
        try:
            for p in d.iterdir():
                if p.suffix.lower() in IMG_EXT and not p.name.startswith("."):
                    try:
                        files.append((p.stat().st_mtime, p))
                    except OSError:
                        pass
        except OSError:
            pass
    files.sort(key=lambda t: t[0], reverse=True)
    return [p for _, p in files]


def wait_stable(path, tries=12):
    last = -1
    for _ in range(tries):
        try:
            size = path.stat().st_size
        except OSError:
            size = -1
        if size == last and size > 0:
            return
        last = size
        time.sleep(0.4)


def pick_file(args):
    if args.file:
        p = Path(args.file).expanduser()
        if not p.is_file():
            sys.exit(f"Файл не найден: {p}")
        return p
    dirs = screenshot_dirs(args.dir)
    if not dirs:
        sys.exit("Не нашёл папку со скриншотами. Выполни `termux-setup-storage` "
                 "или укажи папку: --dir ПУТЬ  (или сам файл вторым аргументом).")
    imgs = list_images(dirs)
    if not imgs:
        sys.exit("В папке скриншотов пусто. Сделай скриншот партии.")
    return imgs[0]


# ------------------------------------------------------- поиск доски на экране


def _fit_axis(proj, s_values):
    """Ищем 9 равноотстоящих линий (границы клеток) с максимальной «краевой» силой."""
    pm = np.maximum(np.maximum(proj, np.roll(proj, 1)), np.roll(proj, -1))
    n = len(proj)
    ks = np.arange(9)
    best = (-1.0, 0, 0.0)
    for s in s_values:
        max_x0 = int(n - 8 * s)
        if max_x0 < 0:
            continue
        x0 = np.arange(0, max_x0 + 1)
        pos = np.rint(x0[:, None] + ks[None, :] * s).astype(int) - 1
        pos = np.clip(pos, 0, n - 1)
        sc = pm[pos].mean(axis=1)
        i = int(sc.argmax())
        if sc[i] > best[0]:
            best = (float(sc[i]), int(x0[i]), float(s))
    return best


def _cell_edges(d, start, s, other, axis):
    """Сила границы в каждой строке (axis=0) или колонке (axis=1) — но только если граница
    проходит по ВСЕМ 8 клеткам доски: берём среднее двух самых слабых клеток.
    Так край плашки/аватарки/кнопки рядом с доской не принимается за линию сетки."""
    cells = []
    for j in range(8):
        a = max(0, int(round(start + j * s)) + 1)
        b = int(round(start + (j + 1) * s)) - 1
        if axis == 0:
            b = min(d.shape[1], b)
            cells.append(d[:, a:b].mean(axis=1) if b > a else np.zeros(d.shape[0], np.float32))
        else:
            b = min(d.shape[0], b)
            cells.append(d[a:b, :].mean(axis=0) if b > a else np.zeros(d.shape[1], np.float32))
    e = np.sort(np.stack(cells, axis=1), axis=1)
    return e[:, :2].mean(axis=1)


def find_board(img):
    """Возвращает (x0, y0, s): левый верхний угол доски и размер клетки в пикселях."""
    W, H = img.size
    scale = W / 540.0 if W > 540 else 1.0
    small = img.resize((int(round(W / scale)), int(round(H / scale))), Image.BOX) if scale != 1.0 else img
    a = np.asarray(small, dtype=np.float32)
    h, w = a.shape[:2]
    dx = np.abs(a[:, 1:] - a[:, :-1]).sum(axis=2)      # (h, w-1)
    dy = np.abs(a[1:] - a[:-1]).sum(axis=2)            # (h-1, w)

    # 1) грубо: размер клетки и положение по горизонтали
    _, x0, s = _fit_axis(dx.sum(axis=0), np.arange(0.06 * w, 0.131 * w, 0.5))
    # 2) точно: линия считается, только если граница идёт по всем клеткам
    for _ in range(3):
        _, y0, sy = _fit_axis(_cell_edges(dy, x0, s, None, 0), np.arange(s - 1.5, s + 1.51, 0.25))
        _, x0, sx = _fit_axis(_cell_edges(dx, y0, sy, None, 1), np.arange(sy - 1.5, sy + 1.51, 0.25))
        s = (sx + sy) / 2.0
    geom = (x0 * scale, y0 * scale, s * scale)
    try:
        return refine_geometry(img, geom)
    except Exception:  # noqa: BLE001 — на крайний случай остаётся грубый результат
        return geom


def _refine_axis(line, x0, s, span=10, ds=2.0):
    """Точная подгонка: максимум суммы силы 7 внутренних линий сетки (полное разрешение)."""
    sm = (line + np.roll(line, 1) + np.roll(line, -1)) / 3.0
    n = len(sm)
    ks = np.arange(1, 8)
    best = (-1.0, x0, s)
    for s2 in np.arange(s - ds, s + ds + 1e-9, 0.1):
        for x2 in np.arange(x0 - span, x0 + span + 1e-9, 1.0):
            pos = np.rint(x2 + ks * s2).astype(int) - 1
            if pos.min() < 0 or pos.max() >= n:
                continue
            sc = float(sm[pos].mean())
            if sc > best[0]:
                best = (sc, float(x2), float(s2))
    return best


def refine_geometry(img, geom):
    x0, y0, s = geom
    W, H = img.size
    xa, xb = max(0, int(x0 - 14)), min(W, int(x0 + 8 * s + 14))
    ya, yb = max(0, int(y0 - 14)), min(H, int(y0 + 8 * s + 14))
    a = np.asarray(img.crop((xa, ya, xb, yb)), dtype=np.int16)
    dx = np.abs(a[:, 1:] - a[:, :-1]).sum(axis=2).astype(np.float32)
    dy = np.abs(a[1:] - a[:-1]).sum(axis=2).astype(np.float32)
    lx0, ly0 = x0 - xa, y0 - ya
    _, nx, sx = _refine_axis(_cell_edges(dx, ly0, s, None, 1), lx0, s)
    _, ny, sy = _refine_axis(_cell_edges(dy, lx0, s, None, 0), ly0, s)
    s2 = (sx + sy) / 2.0
    return xa + nx, ya + ny, s2


def detect_geometry(img, args):
    if args.board:
        try:
            x, y, size = [float(v) for v in args.board.split(",")]
        except ValueError:
            sys.exit("Формат: --board X,Y,РАЗМЕР  (левый верхний угол доски и её ширина в пикселях)")
        return x, y, size / 8.0
    return find_board(img)


# ----------------------------------------------------------- признаки клетки


def get_tile(img, geom, r, c):
    x0, y0, s = geom
    inset = 0.04 * s
    box = (x0 + c * s + inset, y0 + r * s + inset, x0 + (c + 1) * s - inset, y0 + (r + 1) * s - inset)
    box = tuple(int(round(v)) for v in box)
    return np.asarray(img.crop(box).resize((K, K), Image.BOX), dtype=np.float32)


def fill_holes(mask):
    free = ~mask
    outside = np.zeros_like(mask)
    outside[0, :] = free[0, :]
    outside[-1, :] = free[-1, :]
    outside[:, 0] = free[:, 0]
    outside[:, -1] = free[:, -1]
    while True:
        g = outside.copy()
        g[1:, :] |= outside[:-1, :]
        g[:-1, :] |= outside[1:, :]
        g[:, 1:] |= outside[:, :-1]
        g[:, :-1] |= outside[:, 1:]
        g &= free
        if (g == outside).all():
            break
        outside = g
    return ~outside


def components(mask):
    m = mask.tolist()
    h, w = len(m), len(m[0])
    seen = [[False] * w for _ in range(h)]
    comps = []
    for y in range(h):
        for x in range(w):
            if m[y][x] and not seen[y][x]:
                q = deque([(y, x)])
                seen[y][x] = True
                pts = []
                while q:
                    cy, cx = q.popleft()
                    pts.append((cy, cx))
                    for ny, nx in ((cy + 1, cx), (cy - 1, cx), (cy, cx + 1), (cy, cx - 1)):
                        if 0 <= ny < h and 0 <= nx < w and m[ny][nx] and not seen[ny][nx]:
                            seen[ny][nx] = True
                            q.append((ny, nx))
                comps.append(pts)
    return comps


def square_features(tile):
    ring = np.concatenate([
        tile[:5].reshape(-1, 3), tile[-5:].reshape(-1, 3),
        tile[5:-5, :5].reshape(-1, 3), tile[5:-5, -5:].reshape(-1, 3),
    ])
    bg = np.median(ring, axis=0)                       # цвет пустой клетки
    d = np.abs(tile - bg).sum(axis=2)
    if d.max() <= THR:                                 # пустая клетка без надписей — быстрый путь
        return {"sig": np.zeros((SIG, SIG), np.float32), "area": 0.0, "height": 0.0, "lum": 0.0}
    mask = fill_holes(d > THR)                         # силуэт фигуры (с залитой серединой)
    kept = np.zeros_like(mask)
    comps = components(mask)
    if comps:
        big = max(len(c) for c in comps)
        for c in comps:                                # выкидываем мелочь: цифры/буквы, точки
            if len(c) >= max(0.2 * big, 12):
                for y, x in c:
                    kept[y, x] = True
    ys = np.where(kept.any(axis=1))[0]
    height = (ys.max() - ys.min() + 1) / K if len(ys) else 0.0
    sig = kept.astype(np.float32).reshape(SIG, K // SIG, SIG, K // SIG).mean(axis=(1, 3))
    c0, c1 = K * 3 // 8, K * 5 // 8
    lum = float(np.median(tile[c0:c1, c0:c1] @ LUMA))  # цвет середины фигуры: светлая/тёмная
    return {"sig": sig, "area": float(kept.mean()), "height": float(height), "lum": lum}


# ------------------------------------------------------------------ обучение


def learn_templates(img, geom):
    feats = {(r, c): square_features(get_tile(img, geom, r, c)) for r in range(8) for c in range(8)}
    bad = []
    for (r, c), f in feats.items():
        occupied = f["area"] > 0.05 and f["height"] > 0.28
        if occupied != (r in (0, 1, 6, 7)):
            bad.append((r, c))
    if bad:
        names = ", ".join(f"{'abcdefgh'[c]}{8 - r}" for r, c in bad[:8])
        raise ValueError(
            "Это не похоже на стартовую позицию (проблемные клетки на экране: " + names + "). "
            "Нужен скриншот новой партии, где все фигуры стоят на местах и ничего не выбрано.")

    top = np.mean([feats[(r, c)]["lum"] for r in (0, 1) for c in range(8)])
    bottom = np.mean([feats[(r, c)]["lum"] for r in (6, 7) for c in range(8)])
    white_bottom = bool(bottom > top)
    if abs(bottom - top) < 40:
        raise ValueError("Не вижу разницы между белыми и чёрными фигурами. Попробуй --thr 40 или другое оформление фигур.")
    white_rows = (6, 7) if white_bottom else (0, 1)
    wl = [feats[(r, c)]["lum"] for r in white_rows for c in range(8)]
    bl = [feats[(r, c)]["lum"] for r in ((0, 1) if white_bottom else (6, 7)) for c in range(8)]
    if min(wl) <= max(bl) + 10:
        raise ValueError("Не получается надёжно отличить белые фигуры от чёрных по яркости. Попробуй другое оформление фигур.")
    lum_thr = float((min(wl) + max(bl)) / 2)       # середина между худшими случаями обоих цветов

    back = BACK_RANK if white_bottom else BACK_RANK_FLIPPED
    sigs, types, colors, lums = [], [], [], []
    for r in (0, 1, 6, 7):
        for c in range(8):
            t = "p" if r in (1, 6) else back[c]
            sigs.append(feats[(r, c)]["sig"])
            types.append(t)
            colors.append("w" if r in white_rows else "b")
            lums.append(feats[(r, c)]["lum"])
    area_thr = 0.6 * min(feats[(r, c)]["area"] for r in (0, 1, 6, 7) for c in range(8))
    h_thr = 0.6 * min(feats[(r, c)]["height"] for r in (0, 1, 6, 7) for c in range(8))
    # чуть сдвинутые копии образцов: сетка на экране может «плавать» на пару пикселей
    n0 = len(sigs)
    for i in range(n0):
        for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            sh = np.zeros_like(sigs[i])
            ys, yd = (slice(0, SIG - 1), slice(1, SIG)) if dy < 0 else ((slice(1, SIG), slice(0, SIG - 1)) if dy > 0 else (slice(None), slice(None)))
            xs, xd = (slice(0, SIG - 1), slice(1, SIG)) if dx < 0 else ((slice(1, SIG), slice(0, SIG - 1)) if dx > 0 else (slice(None), slice(None)))
            sh[yd, xd] = sigs[i][ys, xs]
            sigs.append(sh)
            types.append(types[i])
            colors.append(colors[i])
            lums.append(lums[i])
    return {
        "sigs": np.stack(sigs).astype(np.float32), "types": np.array(types),
        "colors": np.array(colors), "lums": np.array(lums, dtype=np.float32),
        "area_thr": area_thr, "h_thr": h_thr, "lum_thr": lum_thr, "white_bottom": white_bottom,
    }


def save_templates(tpl, name="default"):
    PROFILE_DIR.mkdir(parents=True, exist_ok=True)
    np.savez(PROFILE_DIR / f"{name}.npz", **{k: np.asarray(v) for k, v in tpl.items()})


def _load_npz(path):
    z = np.load(path)
    tpl = {
        "sigs": z["sigs"], "types": [str(t) for t in z["types"]],
        "area_thr": float(z["area_thr"]), "h_thr": float(z["h_thr"]),
        "lum_thr": float(z["lum_thr"]), "white_bottom": bool(z["white_bottom"]),
        "lum_w": None, "lum_b": None,
    }
    if "colors" in z.files and "lums" in z.files:     # новый формат: яркость по типам фигур
        cols, lums = [str(c) for c in z["colors"]], z["lums"]
        lw, lb = {}, {}
        for t in set(tpl["types"]):
            w = [float(l) for tt, c, l in zip(tpl["types"], cols, lums) if tt == t and c == "w"]
            b = [float(l) for tt, c, l in zip(tpl["types"], cols, lums) if tt == t and c == "b"]
            if w and b:
                lw[t], lb[t] = float(np.mean(w)), float(np.mean(b))
        if lw:
            tpl["lum_w"], tpl["lum_b"] = lw, lb
    return tpl


def load_profiles():
    """Профили приложений: по одному набору образцов фигур на приложение/тему."""
    profs = {}
    if PROFILE_DIR.is_dir():
        for f in sorted(PROFILE_DIR.glob("*.npz")):
            profs[f.stem] = _load_npz(f)
    if TPL_PATH.exists() and "default" not in profs:   # старый формат (первая версия скрипта)
        profs["default"] = _load_npz(TPL_PATH)
    if not profs:
        sys.exit("Сначала обучи помощника на скриншоте стартовой позиции:\n"
                 "  python chess_helper.py learn")
    return profs


# ------------------------------------------------------------- распознавание


_FEAT_CACHE = {}


def tile_features(img, geom):
    out = []
    for r in range(8):
        row = []
        for c in range(8):
            tile = get_tile(img, geom, r, c)
            key = hashlib.md5(tile.tobytes()).digest()
            f = _FEAT_CACHE.get(key)
            if f is None:
                if len(_FEAT_CACHE) > 4000:
                    _FEAT_CACHE.clear()
                f = _FEAT_CACHE[key] = square_features(tile)
            row.append(f)
        out.append(row)
    return out


def classify_grid(feats, tpl):
    """Возвращает (сетка, ошибка): ошибка — насколько фигуры похожи на образцы этого профиля."""
    grid, dists = [], []
    for r in range(8):
        row = []
        for c in range(8):
            f = feats[r][c]
            if f["area"] < tpl["area_thr"] or f["height"] < tpl["h_thr"]:
                row.append(".")
                continue
            dist = ((tpl["sigs"] - f["sig"]) ** 2).mean(axis=(1, 2))
            i = int(dist.argmin())
            dists.append(float(dist[i]))
            t = tpl["types"][i]
            if tpl.get("lum_w") and t in tpl["lum_w"]:
                white = abs(f["lum"] - tpl["lum_w"][t]) < abs(f["lum"] - tpl["lum_b"][t])
            else:
                white = f["lum"] > tpl["lum_thr"]
            row.append(t.upper() if white else t.lower())
        grid.append(row)
    return grid, (float(np.median(dists)) if dists else 1.0)


def read_grid(img, geom, tpl):
    return classify_grid(tile_features(img, geom), tpl)[0]


def guess_white_bottom(grid, default):
    wb = sum(1 for r in range(4, 8) for c in range(8) if grid[r][c].isupper())
    wt = sum(1 for r in range(4) for c in range(8) if grid[r][c].isupper())
    score = wb - wt
    for r in range(8):
        for c in range(8):
            if grid[r][c] == "K":
                score += 2 if r >= 4 else -2
            if grid[r][c] == "k":
                score += -2 if r >= 4 else 2
    if score == 0:
        return default
    return score > 0


def apply_fixes(grid, fixes, white_bottom):
    for tok in (fixes or "").replace(",", " ").split():
        try:
            sq, sym = tok.split("=")
            f, rk = ord(sq[0].lower()) - 97, int(sq[1]) - 1
            assert 0 <= f < 8 and 0 <= rk < 8 and (sym == "." or sym in "PNBRQKpnbrqk") and len(sym) == 1
        except (ValueError, AssertionError, IndexError):
            sys.exit(f"Не понял исправление «{tok}». Пример: --fix \"e4=P d5=. a8=r\"")
        r, c = (7 - rk, f) if white_bottom else (rk, 7 - f)
        grid[r][c] = sym
    return grid


def grid_to_fen(grid, white_bottom, white_to_move):
    board = [["."] * 8 for _ in range(8)]       # board[rank][file], rank 0 = 1-я горизонталь
    for r in range(8):
        for c in range(8):
            f, rk = (c, 7 - r) if white_bottom else (7 - c, r)
            board[rk][f] = grid[r][c]
    rows = []
    for rk in range(7, -1, -1):
        s, empty = "", 0
        for f in range(8):
            ch = board[rk][f]
            if ch == ".":
                empty += 1
            else:
                if empty:
                    s += str(empty)
                    empty = 0
                s += ch
        rows.append(s + (str(empty) if empty else ""))
    castle = ""
    if board[0][4] == "K":
        castle += ("K" if board[0][7] == "R" else "") + ("Q" if board[0][0] == "R" else "")
    if board[7][4] == "k":
        castle += ("k" if board[7][7] == "r" else "") + ("q" if board[7][0] == "r" else "")
    return "/".join(rows) + f" {'w' if white_to_move else 'b'} {castle or '-'} - 0 1"


def ascii_board(grid, white_bottom):
    files = "abcdefgh" if white_bottom else "hgfedcba"
    lines = []
    for r in range(8):
        rank = 8 - r if white_bottom else r + 1
        lines.append(f"{rank}  " + " ".join(grid[r]))
    lines.append("   " + " ".join(files))
    return "\n".join(lines)


def save_debug(img, geom, grid, path):
    x0, y0, s = geom
    im = img.copy()
    dr = ImageDraw.Draw(im)
    try:
        from PIL import ImageFont
        font = ImageFont.load_default(size=max(12, int(s * 0.3)))
    except Exception:  # noqa: BLE001
        font = None
    lw = max(2, int(s / 40))
    for i in range(9):
        dr.line([(x0 + i * s, y0), (x0 + i * s, y0 + 8 * s)], fill=(255, 0, 0), width=lw)
        dr.line([(x0, y0 + i * s), (x0 + 8 * s, y0 + i * s)], fill=(255, 0, 0), width=lw)
    for r in range(8):
        for c in range(8):
            if grid[r][c] != ".":
                dr.text((x0 + c * s + s * 0.08, y0 + r * s + s * 0.05), grid[r][c], fill=(255, 0, 255), font=font)
    if im.width > 1000:
        im = im.resize((1000, int(im.height * 1000 / im.width)))
    path.parent.mkdir(parents=True, exist_ok=True)
    im.save(path)
    return path


def debug_path():
    shared = Path.home() / "storage/shared"
    return (shared if shared.is_dir() else CFG_DIR) / "chess_helper_debug.png"


# ----------------------------------------------------------- шахматная часть

PIECE_RU = {}
PIECE_VAL = {}
if chess is not None:
    PIECE_RU = {
        chess.PAWN: ("пешка", "пешку"), chess.KNIGHT: ("конь", "коня"), chess.BISHOP: ("слон", "слона"),
        chess.ROOK: ("ладья", "ладью"), chess.QUEEN: ("ферзь", "ферзя"), chess.KING: ("король", "короля"),
    }
    PIECE_VAL = {chess.PAWN: 1, chess.KNIGHT: 3, chess.BISHOP: 3, chess.ROOK: 5, chess.QUEEN: 9, chess.KING: 100}


def explain_move(board, move):
    piece = board.piece_at(move.from_square)
    name = PIECE_RU[piece.piece_type][0]
    notes = []
    if board.is_castling(move):
        notes.append("рокировка: король прячется, ладья включается в игру")
    elif board.is_en_passant(move):
        notes.append("взятие пешки на проходе")
    elif board.is_capture(move):
        victim = board.piece_at(move.to_square)
        vname = PIECE_RU[victim.piece_type][1]
        defended = bool(board.attackers(not board.turn, move.to_square))
        if not defended:
            notes.append(f"забирает {vname}, которая ничем не защищена")
        elif PIECE_VAL[victim.piece_type] >= PIECE_VAL[piece.piece_type]:
            notes.append(f"берёт {vname} — размен в твою пользу или на равных")
        else:
            notes.append(f"берёт {vname}; это размен, который движок считает полезным")
    if move.promotion:
        notes.append(f"пешка превращается в {PIECE_RU[move.promotion][1]}")
    after = board.copy()
    after.push(move)
    if after.is_checkmate():
        notes.append("МАТ!")
    elif after.is_check():
        notes.append("шах королю")
    home_rank = 0 if board.turn == chess.WHITE else 7
    if (piece.piece_type in (chess.KNIGHT, chess.BISHOP) and chess.square_rank(move.from_square) == home_rank
            and not board.is_capture(move)):
        notes.append(f"выводит {PIECE_RU[piece.piece_type][1]} в игру")
    if (move.to_square in (chess.D4, chess.E4, chess.D5, chess.E5) and not board.is_capture(move)
            and piece.piece_type != chess.KING):
        notes.append("занимает центр")
    if piece.piece_type == chess.KING and not board.is_castling(move):
        notes.append("король идёт в более безопасное место")
    if not notes:
        notes.append(f"улучшает положение: {PIECE_RU[piece.piece_type][1]} становится активнее")
    frm, to = chess.square_name(move.from_square), chess.square_name(move.to_square)
    return f"{name.capitalize()} {frm}→{to}: " + "; ".join(notes)


def threats(board):
    me, opp = board.turn, not board.turn
    mine, theirs = [], []
    for sq, p in board.piece_map().items():
        if p.piece_type == chess.KING:
            continue
        owner, enemy = (me, opp) if p.color == me else (opp, me)
        atk = board.attackers(enemy, sq)
        if not atk:
            continue
        cheapest = min(PIECE_VAL[board.piece_type_at(a)] for a in atk)
        defended = bool(board.attackers(owner, sq))
        if not defended or cheapest < PIECE_VAL[p.piece_type]:
            text = f"{PIECE_RU[p.piece_type][0]} на {chess.square_name(sq)}"
            (mine if p.color == me else theirs).append(text)
    return mine, theirs


def eval_text(score, turn):
    s = score.pov(turn)
    if s.is_mate():
        m = s.mate()
        return f"мат в {abs(m)} хода(ов) — {'у тебя' if m > 0 else 'у соперника'}", "мат"
    cp = s.score()
    a = abs(cp)
    if a < 40:
        words = "позиция примерно равная"
    else:
        size = "небольшое" if a < 120 else "заметное" if a < 300 else "большое"
        words = f"{size} преимущество {'у тебя' if cp > 0 else 'у соперника'}"
    return words, f"{cp / 100:+.2f}"


def analyse(board, args):
    keep = getattr(args, "keep_engine", False)
    eng = getattr(args, "_engine", None) if keep else None
    if eng is None:
        try:
            eng = chess.engine.SimpleEngine.popen_uci(args.engine)
        except (FileNotFoundError, PermissionError):
            sys.exit("Не нашёл Stockfish. Установи: pkg install stockfish")
        try:
            eng.configure({"Threads": max(1, min(3, os.cpu_count() or 1)), "Hash": 64})
        except Exception:  # noqa: BLE001
            pass
        if keep:
            args._engine = eng
    try:
        return eng.analyse(board, chess.engine.Limit(time=args.time), multipv=3)
    except Exception:
        args._engine = None
        try:
            eng.quit()
        except Exception:  # noqa: BLE001
            pass
        raise
    finally:
        if not keep:
            try:
                eng.quit()
            except Exception:  # noqa: BLE001
                pass


def notify(title, text, nid="chess_hint"):
    """Уведомление сверху экрана (нужны пакет termux-api и приложение Termux:API)."""
    exe = shutil.which("termux-notification")
    if not exe:
        if not getattr(notify, "warned", False):
            print("(Уведомления не работают: pkg install termux-api и установи приложение Termux:API)")
            notify.warned = True
        return
    try:
        subprocess.Popen([exe, "--id", nid, "--title", title, "--content", text, "--priority", "high"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except Exception:
        pass


def clear_notification(nid="chess_hint"):
    exe = shutil.which("termux-notification-remove")
    if exe:
        try:
            subprocess.run([exe, nid], timeout=10, check=False)
        except Exception:
            pass


def wake_lock(on=True):
    """Не даём Android усыпить Termux, пока скрипт следит за экраном."""
    exe = shutil.which("termux-wake-lock" if on else "termux-wake-unlock")
    if exe:
        try:
            subprocess.run([exe], timeout=5, check=False)
        except Exception:
            pass


# ------------------------------------------------------------------- команды


def read_position(img, args, profiles, geom=None):
    geom = geom or detect_geometry(img, args)
    feats = tile_features(img, geom)
    names = list(profiles)
    if getattr(args, "profile", None):
        if args.profile not in profiles:
            sys.exit(f"Нет профиля «{args.profile}». Есть: {', '.join(profiles)}")
        names = [args.profile]
    best = None
    for name in names:
        grid, err = classify_grid(feats, profiles[name])
        if getattr(args, "debug", False):
            print(f"  профиль «{name}»: ошибка {err:.3f} (порог {getattr(args, 'max_err', None) or PROFILE_MAX_ERR})")
        score = err + (0 if plausible(grid) else 1.0)
        if best is None or score < best[0]:
            best = (score, name, grid, err)
    _, name, grid, err = best
    args.last_profile, args.last_err = name, err
    args.unknown_app = err > (getattr(args, "max_err", None) or PROFILE_MAX_ERR)
    if getattr(args, "debug", False):
        print(f"Сетка: x={geom[0]:.0f}, y={geom[1]:.0f}, клетка={geom[2]:.1f}px")
    if len(profiles) > 1 and not getattr(args, "quiet_profile", False):
        print(f"(приложение распознано как: {name})")
    if args.side == "auto":
        white_bottom = guess_white_bottom(grid, profiles[name]["white_bottom"])
    else:
        white_bottom = args.side == "white"
    grid = apply_fixes(grid, args.fix, white_bottom)
    return geom, grid, white_bottom


def analyze_position(img, geom, grid, white_bottom, args):
    if getattr(args, "unknown_app", False):
        print(f"Фигуры на экране не очень похожи на образцы профиля «{getattr(args, 'last_profile', '?')}» "
              f"(ошибка {getattr(args, 'last_err', 0):.3f}). Либо приложение не обучено "
              "(learn <скриншот> --name имя), либо на экране не стартовая/обычная позиция или доска видна не целиком.")
        print("Вот что я вижу (заглавные — белые):")
        print(ascii_board(grid, white_bottom))
        if args.debug:
            print("Отладочная картинка:", save_debug(img, geom, grid, debug_path()))
        print("Если доска прочитана верно, можно обойти проверку: добавь --max-err 0.2")
        return False
    white_to_move = {"me": white_bottom, "opp": not white_bottom, "white": True, "black": False}[args.turn]
    fen = grid_to_fen(grid, white_bottom, white_to_move)

    print(f"Ты играешь {'белыми' if white_bottom else 'чёрными'}, ходит {'белый' if white_to_move else 'чёрный'}.")
    print("Так я вижу доску (заглавные — белые):")
    print(ascii_board(grid, white_bottom))
    print("FEN:", fen)
    if args.debug:
        print("Отладочная картинка:", save_debug(img, geom, grid, debug_path()))

    if args.no_engine:
        return False
    if chess is None:
        sys.exit("Нет библиотеки python-chess. Установи: pip install chess")
    try:
        board = chess.Board(fen)
    except ValueError:
        print("Не смог собрать позицию. Сделай скриншот ещё раз или поправь через --fix.")
        return False
    if not board.is_valid():
        try:
            flags = [s.name for s in chess.Status if s != chess.STATUS_VALID and s in board.status()]
        except Exception:
            flags = []
        print("Позиция выглядит неправильной" + (f" ({', '.join(flags)})" if flags else "") + ".")
        print("Проверь доску выше: поправь через --fix \"e4=P d5=.\", "
              "или укажи чей ход: --turn opp. Для проверки ещё добавь --debug.")
        return False

    infos = analyse(board, args)
    best = infos[0]["pv"][0]

    mine, theirs = threats(board)
    if args.hint:
        p = board.piece_at(best.from_square)
        print(f"\nНамёк: подумай про ход фигурой «{PIECE_RU[p.piece_type][0]}» с поля {chess.square_name(best.from_square)}.")
        if mine:
            print("И не забудь: " + ", ".join(mine) + " под ударом.")
        try:
            input("Подумал? Нажми Enter, чтобы увидеть ответ… ")
        except EOFError:
            pass

    words, num = eval_text(infos[0]["score"], board.turn)
    print(f"\nОценка: {words} ({num})")
    if mine:
        print("Внимание, под ударом твои фигуры: " + ", ".join(mine))
    if theirs:
        print("Можно выиграть материал — под ударом у соперника: " + ", ".join(theirs))
    print("\nЛучшие ходы:")
    for i, info in enumerate(infos, 1):
        mv = info["pv"][0]
        _, n = eval_text(info["score"], board.turn)
        line = board.variation_san(info["pv"][:4])
        print(f"{i}) {board.san(mv)}  [{n}]  {explain_move(board, mv)}")
        print(f"   возможное продолжение: {line}")
    if args.notify:
        title = f"Лучший ход: {board.san(best)} ({chess.square_name(best.from_square)}→{chess.square_name(best.to_square)})"
        body = [explain_move(board, best), f"Оценка: {words} ({num})"]
        for i, info in enumerate(infos[1:], 2):
            _, n = eval_text(info["score"], board.turn)
            body.append(f"{i}) {board.san(info['pv'][0])} [{n}]")
        if mine:
            body.append("Под ударом: " + ", ".join(mine))
        if theirs:
            body.append("Можно выиграть: " + ", ".join(theirs))
        notify(title, "\n".join(body))
    return True


def process(path, args):
    print(f"\n=== {path.name} ===")
    img = Image.open(path).convert("RGB")
    profiles = load_profiles()
    geom, grid, white_bottom = read_position(img, args, profiles)
    analyze_position(img, geom, grid, white_bottom, args)


def cmd_learn(args):
    path = pick_file(args)
    img = Image.open(path).convert("RGB")
    geom = detect_geometry(img, args)
    print(f"Доска найдена: x={geom[0]:.0f}, y={geom[1]:.0f}, клетка={geom[2]:.1f}px")
    try:
        tpl = learn_templates(img, geom)
    except ValueError as e:
        if args.debug:
            save_debug(img, geom, [["."] * 8 for _ in range(8)], debug_path())
            print("Картинка с найденной сеткой:", debug_path())
        sys.exit(str(e))
    save_templates(tpl, args.name)
    if args.debug:
        print("Картинка с найденной сеткой:", save_debug(img, geom, [["."] * 8 for _ in range(8)], debug_path()))
    print(f"Готово! Профиль «{args.name}» сохранён ({'белые снизу' if tpl['white_bottom'] else 'чёрные снизу'}). "
          f"Всего профилей: {len(load_profiles())}. Дальше: python chess_helper.py once")


def cmd_once(args):
    process(pick_file(args), args)


def cmd_watch(args):
    dirs = screenshot_dirs(args.dir)
    if not dirs:
        sys.exit("Не нашёл папку со скриншотами. Выполни `termux-setup-storage` или укажи --dir ПУТЬ")
    seen = set(list_images(dirs))
    print("Слежу за папками:", ", ".join(str(d) for d in dirs))
    print("Делай скриншот партии — подсказка появится здесь. Остановить: Ctrl+C.")
    wake_lock(True)
    try:
        while True:
            time.sleep(1.0)
            fresh = [p for p in list_images(dirs) if p not in seen]
            if not fresh:
                continue
            seen.update(fresh)
            newest = fresh[0]
            wait_stable(newest)
            try:
                process(newest, args)
            except SystemExit as e:
                print(e)
            except Exception as e:  # noqa: BLE001
                print("Ошибка:", repr(e))
    except KeyboardInterrupt:
        print("\nСтоп.")
    finally:
        wake_lock(False)


# ------------------------------------------------- live: экран через adb

START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"


def capture_png(adb, serial):
    cmd = [adb] + (["-s", serial] if serial else []) + ["exec-out", "screencap", "-p"]
    res = subprocess.run(cmd, capture_output=True, timeout=20)
    if res.returncode != 0 or len(res.stdout) < 1000:
        raise RuntimeError((res.stderr or b"").decode("utf-8", "ignore").strip() or "пустой ответ от adb")
    return res.stdout


def capture_frame(adb, args):
    """Возвращает (ключ_кадра, функция_получения_картинки). Сначала пробуем быстрый «сырой» захват,
    если не вышло — обычный PNG."""
    if getattr(args, "_raw_ok", True):
        try:
            cmd = [adb] + (["-s", args.serial] if args.serial else []) + ["exec-out", "screencap"]
            res = subprocess.run(cmd, capture_output=True, timeout=20)
            data = res.stdout
            if res.returncode == 0 and len(data) > 16:
                w, h, fmt = struct.unpack("<III", data[:12])
                body = len(data) - w * h * 4
                if fmt == 1 and body in (12, 16) and 0 < w < 20000 and 0 < h < 20000:
                    def get_raw():
                        arr = np.frombuffer(data, dtype=np.uint8, offset=body).reshape(h, w, 4)
                        return Image.fromarray(np.ascontiguousarray(arr[:, :, :3]))
                    return hashlib.md5(data).digest(), get_raw
        except Exception:  # noqa: BLE001
            pass
        args._raw_ok = False            # не вышло — дальше только PNG
    raw = capture_png(args.adb_path, args.serial)
    return hashlib.md5(raw).digest(), (lambda: Image.open(io.BytesIO(raw)).convert("RGB"))


def plausible(grid):
    """Похоже ли распознанное на шахматную позицию (а не на другой экран)."""
    flat = [ch for row in grid for ch in row]
    return (flat.count("K") == 1 and flat.count("k") == 1 and flat.count("P") <= 8 and flat.count("p") <= 8
            and sum(1 for ch in flat if ch != ".") <= 32)


def appeared_colors(prev, cur):
    """Цвета фигур, которые появились на новых местах: так видно, кто только что сходил."""
    out = set()
    for r in range(8):
        for c in range(8):
            if cur[r][c] != "." and cur[r][c] != prev[r][c]:
                out.add("w" if cur[r][c].isupper() else "b")
    return out


def my_turn_now(prev, grid, white_bottom):
    if prev is None:   # первый кадр: чёрными на старте ждём хода белых
        placement = grid_to_fen(grid, white_bottom, True).split()[0]
        return not (placement == START_PLACEMENT and not white_bottom)
    opp = "b" if white_bottom else "w"
    return opp in appeared_colors(prev, grid)


def cmd_live(args):
    adb = shutil.which("adb")
    if not adb:
        sys.exit("Нет adb. Установи: pkg install android-tools — и подключись по беспроводной отладке (см. инструкцию).")
    if chess is None and not args.no_engine:
        sys.exit("Нет библиотеки python-chess. Установи: pip install chess")
    profiles = load_profiles()
    args.turn, args.fix, args.hint = "me", None, False
    args.notify = not args.no_notify
    args.adb_path = adb
    args._raw_ok = not args.png

    if args.now:   # разовая проверка: снять экран, показать что вижу и что советует движок
        try:
            _, get_img = capture_frame(adb, args)
            img = get_img()
        except Exception as e:  # noqa: BLE001
            sys.exit(f"adb не отвечает: {e}\nПроверь `adb devices` — там должно быть устройство со статусом device.")
        print(f"Снимок экрана: {img.width}x{img.height} ({'сырой' if args._raw_ok else 'PNG'}). Профили: {', '.join(profiles)}")
        geom, grid, wb = read_position(img, args, profiles)
        if not plausible(grid):
            print("Не узнаю шахматную позицию. Открыта ли доска на экране? "
                  "Для этого приложения нужен профиль: learn <скриншот стартовой позиции> --name имя")
        analyze_position(img, geom, grid, wb, args)
        return

    args.quiet_profile = True
    args.keep_engine = True
    wake_lock(True)
    atexit.register(wake_lock, False)
    print(f"Профили приложений: {', '.join(profiles)}")
    print("Слежу за экраном. Играй — после каждого хода соперника придёт подсказка. Остановить: Ctrl+C.")

    last_hash, stable, pending, hits, err_shown, lost = None, None, None, 0, False, False
    cached_geom, fast, tc, tr = None, False, 0.0, 0.0
    try:
        while True:
            time.sleep(0.2 if fast else args.every)
            fast = False
            t0 = time.time()
            try:
                key, get_img = capture_frame(adb, args)
                err_shown = False
            except Exception as e:  # noqa: BLE001
                if not err_shown:
                    print(f"adb не отвечает: {e}\nПроверь `adb devices`; если пусто — подключись заново: adb connect localhost:ПОРТ")
                    err_shown = True
                time.sleep(3)
                continue
            t_cap = time.time() - t0
            if key == last_hash:
                if pending is not None and hits == 1:
                    hits = 2            # экран не меняется — позиция устоялась
            else:
                last_hash = key
                t1 = time.time()
                img = get_img()
                reason = None
                args.unknown_app = False
                grid = None
                try:
                    geom, grid, wb = read_position(img, args, profiles, geom=cached_geom)
                    if cached_geom is not None and (not plausible(grid) or args.unknown_app):
                        args.unknown_app = False       # доска могла сдвинуться — ищем заново
                        geom, grid, wb = read_position(img, args, profiles)
                    cached_geom = geom if (plausible(grid) and not args.unknown_app) else None
                except Exception as e:  # noqa: BLE001
                    grid, reason, cached_geom = None, repr(e), None
                tc, tr = t_cap, time.time() - t1
                if grid is None or not plausible(grid) or args.unknown_app:
                    if not lost:
                        print(f"{time.strftime('%H:%M:%S')}  не узнаю позицию на экране"
                              + (f" ({reason})" if reason else "")
                              + ". Открыта ли доска? Для этого приложения есть профиль (learn --name …)?"
                              + " Проверка: python chess_helper.py live --now --debug")
                        lost = True
                    pending, hits = None, 0
                else:
                    lost = False
                    if grid == stable:
                        pending, hits = None, 0
                    elif pending is not None and pending[0] == grid:
                        pending, hits = (grid, geom, wb, img), hits + 1
                    else:
                        pending, hits = (grid, geom, wb, img), 1
                        fast = True                     # быстро переснимаем для подтверждения
            if pending is None or hits < 2:
                continue
            grid, geom, wb, img = pending
            pending, hits = None, 0
            mine_turn = my_turn_now(stable, grid, wb)
            stable = grid
            if not mine_turn:
                print(f"{time.strftime('%H:%M:%S')}  ждём ход соперника…")
                clear_notification()
                continue
            print(f"\n=== {time.strftime('%H:%M:%S')}  твой ход ===")
            if len(profiles) > 1:
                print(f"(приложение: {getattr(args, 'last_profile', '?')})")
            t2 = time.time()
            try:
                analyze_position(img, geom, grid, wb, args)
            except SystemExit as e:
                print(e)
            except Exception as e:  # noqa: BLE001
                print("Ошибка:", repr(e))
            ta = time.time() - t2
            print(f"[время: экран {tc:.1f}с · распознавание {tr:.1f}с · анализ {ta:.1f}с]")
    except KeyboardInterrupt:
        print("\nСтоп.")
    finally:
        eng = getattr(args, "_engine", None)
        if eng is not None:
            try:
                eng.quit()
            except Exception:  # noqa: BLE001
                pass
        wake_lock(False)


def build_parser():
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("file", nargs="?", help="файл скриншота (по умолчанию — последний из папки скриншотов)")
    common.add_argument("--dir", help="папка со скриншотами")
    common.add_argument("--board", help="если доска найдена неверно: X,Y,РАЗМЕР (левый верхний угол и ширина доски в px)")
    common.add_argument("--debug", action="store_true", help="сохранить картинку с найденной сеткой")
    common.add_argument("--thr", type=int, help=f"чувствительность к фигурам (по умолчанию {THR}, меньше = чувствительнее)")

    ap = argparse.ArgumentParser(description="Шахматный помощник по скриншотам (Termux)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    learn = sub.add_parser("learn", parents=[common], help="обучение по скриншоту стартовой позиции")
    learn.add_argument("--name", default="default", help="имя профиля (по одному на приложение), напр. chesscom или birds")
    learn.set_defaults(fn=cmd_learn)

    run = argparse.ArgumentParser(add_help=False, parents=[common])
    run.add_argument("--side", choices=["auto", "white", "black"], default="auto", help="каким цветом ты играешь (кто внизу экрана)")
    run.add_argument("--turn", choices=["me", "opp", "white", "black"], default="me", help="чей ход (по умолчанию — твой)")
    run.add_argument("--fix", help='исправить распознавание, напр. "e4=P d5=. a8=r"')
    run.add_argument("--time", type=float, default=1.5, help="сколько секунд думает Stockfish")
    run.add_argument("--engine", default="stockfish", help="путь к Stockfish")
    run.add_argument("--hint", action="store_true", help="режим «сначала намёк, потом ответ»")
    run.add_argument("--notify", action="store_true", help="показать лучший ход уведомлением (нужен Termux:API)")
    run.add_argument("--no-engine", action="store_true", help="только распознать доску, без подсказок")
    run.add_argument("--max-err", type=float, help=f"порог узнавания приложения (по умолчанию {PROFILE_MAX_ERR}; больше = снисходительнее)")
    run.add_argument("--profile", help="принудительно взять профиль приложения (по умолчанию выбирается сам)")
    run.add_argument("--no-notify", action="store_true", help="в режиме live не слать уведомления")
    sub.add_parser("once", parents=[run], help="разобрать последний скриншот").set_defaults(fn=cmd_once)
    sub.add_parser("watch", parents=[run], help="следить за новыми скриншотами").set_defaults(fn=cmd_watch)
    live = sub.add_parser("live", parents=[run], help="смотреть на экран через adb и присылать уведомления")
    live.add_argument("--serial", help="устройство adb (если их несколько), напр. localhost:41234")
    live.add_argument("--now", action="store_true", help="разовая проверка: снять экран один раз и показать, что вижу")
    live.add_argument("--every", type=float, default=1.0, help="пауза между снимками экрана, сек (по умолчанию 1)")
    live.add_argument("--png", action="store_true", help="снимать экран через PNG (медленнее; если «сырой» захват глючит)")
    live.set_defaults(time=1.0)
    live.set_defaults(fn=cmd_live)
    return ap


def main():
    global THR
    args = build_parser().parse_args()
    if args.thr:
        THR = args.thr
    args.fn(args)


if __name__ == "__main__":
    main()

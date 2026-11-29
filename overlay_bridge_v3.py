#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
overlay_bridge.py v3 — тренер поверх экрана.

  python overlay_bridge.py live                  # следить за экраном
  python overlay_bridge.py live --hint-first     # сначала намёк (фигура), через 4 с — стрелки
  python overlay_bridge.py live --voice          # ещё и говорить лучший ход голосом
  python overlay_bridge.py test                  # проверить, что приложение рисует
Необязательно: --ttl 10 (сколько секунд держать стрелки), --hint-delay 4.

Что делает: стрелки лучших ходов, оценка и риск; после КАЖДОГО твоего хода — оценка («Отлично»,
«Ошибка», «Зевок»); сам записывает партию (PGN) и сохраняет твои ошибки в карточки (cards.json).
Файлы лежат в папке ChessPath во внутренней памяти телефона — карточки можно вставить на сайт.
"""
import atexit
import json
import math
import os
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path

import chess.pgn
import chess_helper as ch

chess = ch.chess
URL = "http://127.0.0.1:8765"
TTL, HINT, HINT_DELAY, VOICE = 8.0, False, 4.0, False
S = {"geom": None, "wb": True, "until": 0.0, "warn": 0.0, "eng": None, "args": None}
T = {"b": None, "pre": None, "fb": ""}
COL = ("#2ECC71", "#3498DB", "#F5A623")
OUT = Path.home() / "storage/shared/ChessPath"
try:
    OUT.mkdir(parents=True, exist_ok=True)
except Exception:  # noqa: BLE001
    OUT = Path.home()


def post(path, obj=None):
    try:
        req = urllib.request.Request(URL + path, data=json.dumps(obj or {}).encode("utf-8"),
                                     headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=1.0).read()
        return True
    except Exception:  # noqa: BLE001
        return False


def overlay_visible():
    try:
        return bool(json.loads(urllib.request.urlopen(URL + "/state", timeout=0.5).read().decode()).get("v"))
    except Exception:  # noqa: BLE001
        return False


def center(sq):
    x0, y0, s = S["geom"]
    f, r = ord(sq[0]) - 97, int(sq[1]) - 1
    col, row = (f, 7 - r) if S["wb"] else (7 - f, r)
    return x0 + (col + 0.5) * s, y0 + (row + 0.5) * s


def wp(cp):
    return 50 + 50 * (2 / (1 + math.exp(-0.00368208 * max(-1500, min(1500, cp)))) - 1)


def ev_text(sc):
    m = sc.mate()
    if m is not None:
        return ("Мат в %d" % abs(m)) if m > 0 else ("Тебе мат в %d" % abs(m))
    return "%+.2f" % (sc.score() / 100)


def at_risk(board, color):
    out = []
    for sq, p in board.piece_map().items():
        if p.color != color or p.piece_type == chess.KING:
            continue
        atk = board.attackers(not color, sq)
        if not atk:
            continue
        cheapest = min(ch.PIECE_VAL[board.piece_type_at(a)] for a in atk)
        if not board.attackers(color, sq) or cheapest < ch.PIECE_VAL[p.piece_type]:
            out.append(sq)
    return out


def mate_threat(board):
    """Грозит ли сопернику мат в 1 ход, если мы пропустим ход."""
    if board.is_check():
        return False
    b = board.copy()
    b.push(chess.Move.null())
    for m in list(b.legal_moves):
        b.push(m)
        if b.is_checkmate():
            return True
        b.pop()
    return False


def tactics(board, mv):
    """Человеческие объяснения тактики: вилка, связка, вскрытый шах, виды матов."""
    notes, val = [], ch.PIECE_VAL
    us = board.turn
    them = not us
    after = board.copy()
    after.push(mv)
    mp = after.piece_at(mv.to_square)
    if mp is None:
        return notes
    tg = [q for q in after.attacks(mv.to_square) if after.piece_at(q) and after.piece_at(q).color == them]
    hot = [q for q in tg if after.piece_at(q).piece_type == chess.KING
           or val[after.piece_at(q).piece_type] >= val[mp.piece_type] or not after.attackers(them, q)]
    if len(tg) >= 2 and len(hot) >= 2:
        notes.append("вилка: бьёт " + " и ".join("%s %s" % (ch.PIECE_RU[after.piece_at(q).piece_type][1], chess.square_name(q)) for q in hot[:2]))
    for q, p in after.piece_map().items():
        if p.color == them and p.piece_type != chess.KING and after.is_pinned(them, q) and not board.is_pinned(them, q):
            notes.append("связка: %s %s не может уйти" % (ch.PIECE_RU[p.piece_type][0], chess.square_name(q)))
            break
    if after.is_check() and mv.to_square not in after.checkers():
        notes.append("вскрытый шах")
    if after.is_checkmate():
        ks = after.king(them)
        if chess.square_rank(ks) in (0, 7):
            notes.append("мат по последней линии")
        if mp.piece_type == chess.KNIGHT and all(after.piece_at(n) and after.piece_at(n).color == them
                                                 for n in chess.SquareSet(chess.BB_KING_ATTACKS[ks])):
            notes.append("мат «удушение»")
    if mv.from_square in at_risk(board, us):
        notes.append("уводит фигуру из-под удара")
    return notes


def speak(text):
    exe = shutil.which("termux-tts-speak")
    if exe:
        try:
            subprocess.Popen([exe, text], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except Exception:  # noqa: BLE001
            pass


def push(board, infos, depth, secs, final):
    if not S["geom"] or not infos:
        return
    x0, y0, s = S["geom"]
    us = board.turn
    arrows, alts, wins, tops, first = [], [], [], [], None
    for k, info in enumerate(infos[:3]):
        if not info.get("pv") or "score" not in info:
            continue
        mv = info["pv"][0]
        sc = info["score"].pov(us)
        cp = sc.score(mate_score=30000)
        w = wp(cp)
        wins.append(w)
        tops.append((board.san(mv), w))
        (x1, y1), (x2, y2) = center(chess.square_name(mv.from_square)), center(chess.square_name(mv.to_square))
        arrows.append({"x1": x1, "y1": y1, "x2": x2, "y2": y2, "color": COL[k], "w": s * (0.17, 0.12, 0.09)[k],
                       "r": s * 0.42, "knight": board.piece_type_at(mv.from_square) == chess.KNIGHT,
                       "label": "%d%%" % round(w)})
        if k == 0:
            first = (mv, sc, cp, w)
        else:
            alts.append("%d) %s   %s · %d%%" % (k + 1, board.san(mv), ev_text(sc), round(w)))
    if first is None:
        return
    mv, sc, cp, w = first
    after = board.copy()
    after.push(mv)
    risky = at_risk(after, us)
    big = [q for q in risky if ch.PIECE_VAL[after.piece_type_at(q)] >= 3]
    risk = 2 if (big or cp < -150) else 1 if (risky or cp < -50) else 0
    chips = [{"t": "Риск: " + ("низкий", "средний", "высокий")[risk], "c": ("#2ECC71", "#F5A623", "#E53935")[risk]},
             {"t": "Глубина %d · %.1f с" % (depth, secs), "c": "#546E7A"}]
    m = sc.mate()
    if m is not None and m > 0:
        chips.append({"t": "Мат через %d" % m, "c": "#8E24AA"})
    if len(wins) > 1:
        gap = wins[0] - wins[1]
        if gap >= 15:
            chips.append({"t": "Единственный ход", "c": "#E53935"})
        elif gap >= 7:
            chips.append({"t": "Важный ход", "c": "#F5A623"})
    mine, theirs = at_risk(board, us), at_risk(board, not us)

    def mk(sq, col, fill=False, r=0.5):
        c = center(chess.square_name(sq))
        return {"x": c[0], "y": c[1], "r": s * r, "color": col, "fill": fill}

    marks = [mk(mv.from_square, "#552ECC71", True), mk(mv.to_square, "#882ECC71", True)]
    marks += [mk(q, "#E53935", False, 0.46) for q in mine] + [mk(q, "#FFC107", False, 0.46) for q in theirs]
    wl = []
    if mate_threat(board):
        wl.append("Угроза мата в 1 ход!")
    if mine:
        wl.append("Сейчас под боем: " + ", ".join("%s %s" % (ch.PIECE_RU[board.piece_type_at(q)][0], chess.square_name(q)) for q in mine))
    notes = tactics(board, mv)
    sub = ch.explain_move(board, mv) + ((" · " + "; ".join(notes)) if notes else "")
    ttl = int((TTL if final else TTL + 2) * 1000)
    full = {"arrows": arrows, "marks": marks, "board": {"x": x0, "y": y0, "s": s}, "ttl": ttl,
            "hud": {"title": "%s   %s→%s" % (board.san(mv), chess.square_name(mv.from_square), chess.square_name(mv.to_square)),
                    "sub": sub, "win": w, "chips": chips, "warn": " ".join(wl),
                    "lines": ([T["fb"]] if T["fb"] else []) + ["Оценка %s · шанс победы %d%%" % (ev_text(sc), round(w))] + alts}}
    if HINT:
        hint = {"arrows": [], "marks": [mk(mv.from_square, "#FFC107", False, 0.5)], "board": full["board"],
                "ttl": int((HINT_DELAY + TTL + 2) * 1000),
                "hud": {"title": "Подумай над ходом", "sub": "Подсказка: ключевая фигура стоит на поле %s" % chess.square_name(mv.from_square),
                        "warn": " ".join(wl), "lines": ([T["fb"]] if T["fb"] else [])}}
        post("/arrow", hint)
        S["until"] = time.time() + HINT_DELAY + TTL + 2
        if final:
            def reveal():
                if overlay_visible():
                    post("/arrow", full)
                    S["until"] = time.time() + TTL
            threading.Timer(HINT_DELAY, reveal).start()
    else:
        post("/arrow", full)
        S["until"] = time.time() + ttl / 1000
    if final:
        T["fb"] = ""
        T["pre"] = {"key": board.board_fen() + ("w" if us else "b"), "tops": tops, "why": sub}
        if VOICE:
            speak("Лучший ход: %s с %s на %s" % (ch.PIECE_RU[board.piece_type_at(mv.from_square)][0],
                                                 chess.square_name(mv.from_square), chess.square_name(mv.to_square)))


# ---------- слежение за партией: ходы по правилам, оценка твоих ходов, запись, карточки ----------
def place(b):
    return b.board_fen()


def find_moves(b, target):
    for m in list(b.legal_moves):
        c = b.copy()
        c.push(m)
        if place(c) == target:
            return [m]
    for m in list(b.legal_moves):
        c = b.copy()
        c.push(m)
        for m2 in list(c.legal_moves):
            d = c.copy()
            d.push(m2)
            if place(d) == target:
                return [m, m2]
    return None


def save_card(card):
    f = OUT / "cards.json"
    try:
        data = json.loads(f.read_text(encoding="utf-8"))
    except Exception:  # noqa: BLE001
        data = []
    data.append(card)
    f.write_text(json.dumps(data[-300:], ensure_ascii=False, indent=1), encoding="utf-8")


def judge(b, m, san):
    pre, T["pre"] = T["pre"], None
    if not pre or pre["key"] != place(b) + ("w" if b.turn else "b"):
        return
    best_san, best_w = pre["tops"][0]
    w_played = next((w for sn, w in pre["tops"] if sn == san), None)
    if w_played is None:
        after = b.copy()
        after.push(m)
        info = get_engine(S["args"]).analyse(after, chess.engine.Limit(time=0.3))
        w_played = wp(info["score"].pov(b.turn).score(mate_score=30000))
    loss = 0.0 if san == best_san else max(0.0, best_w - w_played)
    labs = [(1.5, "Лучший ход ★", "#2ECC71"), (4, "Отлично ✓", "#7FB04A"), (8, "Хорошо", "#98A07C"),
            (14, "Неточность ?!", "#D9AD00"), (25, "Ошибка ?", "#F08A24"), (1e9, "Зевок ??", "#D63B3B")]
    lab, col = next((l, c) for t, l, c in labs if loss < t)
    T["fb"] = "Твой ход %s: %s" % (san, lab) + ((" · лучше %s" % best_san) if loss >= 8 else "")
    if S["geom"]:
        x0, y0, s = S["geom"]
        post("/arrow", {"arrows": [], "marks": [], "board": {"x": x0, "y": y0, "s": s}, "ttl": 4500,
                        "hud": {"title": "%s — %s" % (san, lab), "win": w_played,
                                "sub": ("Лучше было %s: %s" % (best_san, pre["why"])) if loss >= 8 else "Так держать!",
                                "chips": [{"t": "−%d%% шансов" % round(loss), "c": col}] if loss >= 1.5 else []}})
    if loss >= 14:
        save_card({"fen": b.fen(), "best": best_san, "played": san, "loss": round(loss, 1), "label": lab,
                   "why": pre["why"], "date": time.strftime("%Y-%m-%d")})


def finish_game():
    b = T["b"]
    if b is None or len(b.move_stack) < 4:
        return
    g = chess.pgn.Game.from_board(b)
    g.headers["Event"] = "Chess Helper"
    g.headers["Date"] = time.strftime("%Y.%m.%d")
    g.headers["White"], g.headers["Black"] = ("Я", "Соперник") if S["wb"] else ("Соперник", "Я")
    g.headers["Result"] = b.result(claim_draw=False)
    pgn = str(g)
    f = OUT / ("game-" + time.strftime("%Y%m%d-%H%M%S") + ".pgn")
    f.write_text(pgn, encoding="utf-8")
    clip = shutil.which("termux-clipboard-set")
    if clip:
        try:
            subprocess.run([clip], input=pgn.encode("utf-8"), timeout=5)
        except Exception:  # noqa: BLE001
            pass
    post("/status", {"text": "Партия записана: %s (PGN в буфере)" % f.name, "ttl": 4000})
    print("Партия записана:", f)


def on_stable(grid, wb, mine_turn):
    S["wb"] = wb
    fen = ch.grid_to_fen(grid, wb, wb if mine_turn else (not wb))
    target = fen.split()[0]
    me = chess.WHITE if wb else chess.BLACK
    b = T["b"]
    if target == chess.STARTING_BOARD_FEN:          # новая партия
        finish_game()
        T["b"], T["pre"], T["fb"] = chess.Board(), None, ""
        return
    if b is None:
        T["b"] = chess.Board(fen)
        return
    if place(b) == target:
        return
    ms = find_moves(b, target)
    if not ms:                                       # не получилось связать ходы — начинаем слежение заново
        finish_game()
        T["b"], T["pre"] = chess.Board(fen), None
        return
    for m in ms:
        san = b.san(m)
        if b.turn == me:
            judge(b, m, san)
        b.push(m)
    if b.is_game_over():
        finish_game()
        T["b"] = None


def get_engine(args):
    if S["eng"] is None:
        try:
            e = chess.engine.SimpleEngine.popen_uci(args.engine)
        except (FileNotFoundError, PermissionError):
            sys.exit("Не нашёл Stockfish. Установи: pkg install stockfish")
        try:
            e.configure({"Threads": max(1, min(3, os.cpu_count() or 1)), "Hash": 64})
        except Exception:  # noqa: BLE001
            pass
        S["eng"] = args._engine = e
    return S["eng"]


def close_engine():
    e, S["eng"] = S["eng"], None
    if e is not None:
        try:
            e.quit()
        except Exception:  # noqa: BLE001
            pass


def _exit():
    try:
        finish_game()
    except Exception:  # noqa: BLE001
        pass
    close_engine()


atexit.register(_exit)


def analyse(board, args):
    """Потоковый анализ: стрелка появляется сразу и уточняется, пока Stockfish думает."""
    S["args"] = args
    eng = get_engine(args)
    t0, last = time.time(), [0.0, 0]
    try:
        with eng.analysis(board, chess.engine.Limit(time=args.time), multipv=3) as an:
            for info in an:
                d = info.get("depth", 0)
                if info.get("multipv", 1) == 1 and d >= 6 and d != last[1] and time.time() - last[0] > 0.12:
                    cur = [i for i in an.multipv if i.get("pv")]
                    if cur:
                        push(board, cur, d, time.time() - t0, False)
                        last[0], last[1] = time.time(), d
            res = [i for i in an.multipv if i.get("pv")]
    except Exception:  # noqa: BLE001
        close_engine()
        raise
    if res:
        push(board, res, max(i.get("depth", 0) for i in res), time.time() - t0, True)
    return res


_orig_analyze = ch.analyze_position


def analyze_position(img, geom, grid, white_bottom, args):
    S["geom"], S["wb"] = geom, white_bottom
    return _orig_analyze(img, geom, grid, white_bottom, args)


_orig_read = ch.read_position


def read_position(img, args, profiles, geom=None):
    r = _orig_read(img, args, profiles, geom=geom)
    if r and r[0]:
        S["geom"] = r[0]
    if (not ch.plausible(r[1]) or getattr(args, "unknown_app", False)) and time.time() - S["warn"] > 6:
        S["warn"] = time.time()
        post("/status", {"text": "Не вижу позицию — открой доску целиком", "ttl": 2500})
    return r


_orig_mtn = ch.my_turn_now


def my_turn_now(prev, grid, wb):
    r = _orig_mtn(prev, grid, wb)
    try:
        on_stable(grid, wb, r)
    except Exception as e:  # noqa: BLE001
        print("(тренер: пропустил шаг:", repr(e), ")")
    return r


_orig_clear = ch.clear_notification


def clear(nid="chess_hint"):
    _orig_clear(nid)
    post("/clear")


_orig_capture = ch.capture_frame


def capture(adb, args):
    while time.time() < S["until"] and overlay_visible():   # пока стрелки на экране, кадры не снимаем
        time.sleep(0.08)
    return _orig_capture(adb, args)


ch.analyse, ch.analyze_position, ch.read_position, ch.my_turn_now = analyse, analyze_position, read_position, my_turn_now
ch.clear_notification, ch.capture_frame = clear, capture


def _opt(name, cast=None):
    if name in sys.argv:
        i = sys.argv.index(name)
        v = True if cast is None else cast(sys.argv[i + 1])
        del sys.argv[i:i + (1 if cast is None else 2)]
        return v
    return None


if __name__ == "__main__":
    TTL = _opt("--ttl", float) or TTL
    HINT_DELAY = _opt("--hint-delay", float) or HINT_DELAY
    HINT = bool(_opt("--hint-first"))
    VOICE = bool(_opt("--voice"))
    if len(sys.argv) > 1 and sys.argv[1] == "live" and "--every" not in sys.argv:
        sys.argv += ["--every", "0.5"]
    if len(sys.argv) > 1 and sys.argv[1] == "test":
        s0 = 110
        ok = post("/arrow", {
            "arrows": [{"x1": 200, "y1": 1100, "x2": 420, "y2": 880, "color": "#2ECC71", "w": s0 * 0.17, "r": s0 * 0.42, "label": "54%"},
                       {"x1": 200, "y1": 1100, "x2": 310, "y2": 770, "color": "#3498DB", "w": s0 * 0.12, "r": s0 * 0.42, "knight": True, "label": "52%"}],
            "marks": [{"x": 200, "y": 1100, "r": 55, "color": "#552ECC71", "fill": True}, {"x": 420, "y": 880, "r": 50, "color": "#E53935"}],
            "board": {"x": 100, "y": 700, "s": s0}, "ttl": 7000,
            "hud": {"title": "Nf3   g1→f3", "sub": "Конь g1→f3: выводит коня в игру; вилка: бьёт ферзя d5 и ладью a8", "win": 54,
                    "chips": [{"t": "Риск: низкий", "c": "#2ECC71"}, {"t": "Глубина 14 · 1.2 с", "c": "#546E7A"}],
                    "lines": ["Твой ход e4: Отлично ✓", "Оценка +0.35 · шанс победы 54%", "2) e4   +0.30 · 52%"],
                    "warn": "Угроза мата в 1 ход!"}})
        print("Тест отправлен — смотри на экран." if ok else
              "Приложение не отвечает: открой «Шахматная стрелка» и нажми «Запустить».")
    else:
        ch.main()

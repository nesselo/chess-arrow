#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
overlay_bridge.py — рисует стрелку лучшего хода поверх экрана через приложение «Шахматная стрелка».

Лежит рядом с chess_helper.py и запускается так же, как он:
  python overlay_bridge.py live            # следить за экраном (нужна беспроводная отладка)
  python overlay_bridge.py once --notify   # разобрать последний скриншот
  python overlay_bridge.py test            # проверить, что приложение рисует стрелку
Необязательно: --ttl 15 — сколько секунд держать стрелку (по умолчанию 10).
"""
import json
import re
import sys
import time
import urllib.request

import chess_helper as ch

URL = "http://127.0.0.1:8765"
TTL = 10.0
state = {"geom": None, "wb": True, "until": 0.0}


def post(path, obj=None):
    try:
        req = urllib.request.Request(URL + path, data=json.dumps(obj or {}).encode("utf-8"),
                                     headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=1.5).read()
        return True
    except Exception:  # noqa: BLE001
        return False


def center(sq):
    x0, y0, s = state["geom"]
    f, r = ord(sq[0]) - 97, int(sq[1]) - 1
    col, row = (f, 7 - r) if state["wb"] else (7 - f, r)
    return x0 + (col + 0.5) * s, y0 + (row + 0.5) * s


_orig_analyze = ch.analyze_position


def analyze(img, geom, grid, white_bottom, args):
    state["geom"], state["wb"] = geom, white_bottom
    return _orig_analyze(img, geom, grid, white_bottom, args)


_orig_notify = ch.notify


def notify(title, text, nid="chess_hint"):
    _orig_notify(title, text, nid)
    m = re.search(r"\(([a-h][1-8])→([a-h][1-8])\)", title)
    if not (m and state["geom"]):
        return
    (x1, y1), (x2, y2) = center(m.group(1)), center(m.group(2))
    s = state["geom"][2]
    ok = post("/arrow", {
        "arrows": [{"x1": x1, "y1": y1, "x2": x2, "y2": y2, "color": "#2ECC71", "w": s * 0.16, "r": s * 0.46}],
        "label": title.replace("Лучший ход: ", "Ход: "),
        "ttl": int(TTL * 1000),
    })
    if ok:
        state["until"] = time.time() + TTL
    else:
        print("(Оверлей не отвечает: открой приложение «Шахматная стрелка» и нажми «Запустить»)")


_orig_clear = ch.clear_notification


def clear(nid="chess_hint"):
    _orig_clear(nid)
    post("/clear")


_orig_capture = ch.capture_frame


def capture(adb, args):
    wait = state["until"] - time.time()
    if wait > 0:                       # пока стрелка на экране, кадры не снимаем — иначе она попадёт в снимок
        time.sleep(wait + 0.3)
    return _orig_capture(adb, args)


ch.analyze_position, ch.notify, ch.clear_notification, ch.capture_frame = analyze, notify, clear, capture

if __name__ == "__main__":
    if "--ttl" in sys.argv:
        i = sys.argv.index("--ttl")
        TTL = float(sys.argv[i + 1])
        del sys.argv[i:i + 2]
    if len(sys.argv) > 1 and sys.argv[1] == "test":
        ok = post("/arrow", {"arrows": [{"x1": 300, "y1": 1000, "x2": 900, "y2": 1700, "color": "#2ECC71", "w": 28, "r": 70}],
                             "label": "Тест: стрелка работает", "ttl": 6000})
        print("Стрелка отправлена — смотри на экран." if ok else
              "Приложение не отвечает: открой «Шахматная стрелка» и нажми «Запустить».")
    else:
        ch.main()

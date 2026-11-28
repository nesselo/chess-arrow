#!/usr/bin/env python3
"""V2 local overlay bridge. Use only in practice or permitted analysis."""
import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.request

URL = 'http://127.0.0.1:8765'
MOVE = re.compile(r'(?<![a-zA-Z0-9])([a-h][1-8])\s*(?:→|➜|⟶|->|–|—|-|\s*)\s*([a-h][1-8])([qrbn])?(?![a-zA-Z0-9])', re.I)
COLORS = ('#43E5A0', '#69B8FF', '#FFD166')
TTL = 15.0


def post(path, obj=None):
    try:
        req = urllib.request.Request(URL + path, data=json.dumps(obj or {}).encode(), headers={'Content-Type':'application/json'})
        with urllib.request.urlopen(req, timeout=1.0) as response:
            return response.status == 200
    except (OSError, urllib.error.URLError):
        return False


def is_v2():
    try:
        with urllib.request.urlopen(URL+'/health',timeout=.8) as response:
            return response.read().decode().strip()=='v2'
    except (OSError,urllib.error.URLError):
        return False


def center(square, geom, white_bottom=True):
    x, y, s = geom
    f, r = ord(square[0].lower()) - 97, int(square[1]) - 1
    col, row = (f, 7-r) if white_bottom else (7-f, r)
    return x + (col+.5)*s, y + (row+.5)*s


def moves(text):
    return [m.group(1).lower()+m.group(2).lower()+(m.group(3) or '').lower() for m in MOVE.finditer(text)]


def arrow(move, geom, white_bottom=True, rank=0, danger=False):
    x1,y1 = center(move[:2],geom,white_bottom)
    x2,y2 = center(move[2:4],geom,white_bottom)
    s = geom[2]
    return dict(x1=x1,y1=y1,x2=x2,y2=y2,color='#FF667D' if danger else COLORS[min(rank,2)],w=s*(.16 if rank==0 and not danger else .11),r=s*.25,badge='!' if danger else str(rank+1))


def make_frame(geom, white_bottom, candidates, label, detail='', ttl=TTL):
    # Draw alternatives underneath the principal recommendation. A red warning
    # is only drawn when the caller provides explicit danger metadata.
    return dict(arrows=[arrow(m,geom,white_bottom,i,d) for i,(m,d) in enumerate(candidates)],label=label,detail=detail,ttl=int(ttl*1000),board_top=geom[1],board_bottom=geom[1]+8*geom[2])


def demo():
    frame=make_frame((0,0,.125),True,[('e2e4',False),('g1f3',False),('d7d5',True)],'ДЕМО • e2 → e4','Зелёный: лучший • синий: вариант • красный: риск',12)
    frame['demo']=True
    print('Демо отправлено' if is_v2() and post('/arrow',frame) else 'Нет связи: запусти оверлей V2.')


def legacy(argv,ttl):
    try:
        import chess_helper as ch
    except ImportError as e:
        raise SystemExit('Не удалось импортировать chess_helper.py или его зависимости: '+str(e))
    state={'geom':None,'wb':True,'until':0.,'last':None,'started':None,'last_warn':0.,'v2':is_v2()}
    orig_analyze,orig_notify,orig_clear,orig_capture=ch.analyze_position,ch.notify,ch.clear_notification,ch.capture_frame
    def analyze(img,geom,grid,white_bottom,args):
        state.update(geom=geom,wb=white_bottom,started=time.monotonic())
        return orig_analyze(img,geom,grid,white_bottom,args)
    def notify(title,text,nid='chess_hint'):
        # Prefer actual move in the title. Do not treat a principal variation
        # in arbitrary notification text as a list of alternative moves.
        found=moves(str(title))
        if not found and re.search(r'ход|move|риск|опасн',str(title),re.I):
            explicit=re.search(r'(?:лучший ход|best move|ход|move)\s*[:=]\s*([^\n]+)',str(text),re.I)
            if explicit:found=moves(explicit.group(1))
        if found and state['geom']:
            move=found[0]; elapsed=time.monotonic()-state['started'] if state['started'] is not None else None
            detail='Анализ: %.2f с'%elapsed if elapsed is not None else 'Анализ'
            # Preserve explicit evaluation information if provided by the original helper.
            ev=re.search(r'(?:оценка|eval|score)\s*[:=]?\s*([+−-]?\d+(?:[.,]\d+)?)',str(text),re.I)
            if ev:detail+=' • Оценка: '+ev.group(1)
            else:detail+=' • Оценка: н/д'
            warning=bool(re.search(r'риск|опасн|ошибк|blunder|danger',str(title),re.I)) and not bool(re.search(r'лучший|best',str(title),re.I))
            frame=make_frame(state['geom'],state['wb'],[(move,warning)],str(title),detail,ttl)
            if post('/arrow',frame):
                if not state['v2']:state['v2']=is_v2()
                state.update(until=time.monotonic()+ttl,last=frame)
            elif time.monotonic()-state['last_warn']>3:
                print('Оверлей не отвечает. Проверь запуск V2.');state['last_warn']=time.monotonic()
        return orig_notify(title,text,nid)
    def clear(nid='chess_hint'):
        state.update(until=0.,last=None)
        post('/clear')
        return orig_clear(nid)
    def capture(adb,args):
        active=time.monotonic()<state['until']
        hidden=active and state['v2'] and post('/visibility',{'visible':False})
        if active and not hidden:
            # Older APK does not support visibility. Refuse contaminated screenshots.
            post('/clear');state.update(until=0.,last=None)
            time.sleep(.10)
        elif hidden:time.sleep(.10)  # allow compositor to present clean frame
        try:return orig_capture(adb,args)
        finally:
            if hidden:post('/visibility',{'visible':True})
    ch.analyze_position,ch.notify,ch.clear_notification,ch.capture_frame=analyze,notify,clear,capture
    sys.argv=[sys.argv[0]]+argv
    ch.main()


def analyze_fen(args):
    try:
        import chess
        import chess.engine
    except ImportError:
        raise SystemExit('Установи зависимость: pip install python-chess')
    try:board=chess.Board(args.fen)
    except ValueError as e:raise SystemExit('Некорректный FEN: '+str(e))
    if not board.is_valid():raise SystemExit('Недопустимая шахматная позиция')
    if board.is_game_over():raise SystemExit('Партия уже завершена')
    start=time.monotonic()
    try:engine=chess.engine.SimpleEngine.popen_uci(args.engine)
    except (OSError,chess.engine.EngineError) as e:raise SystemExit('Не удалось запустить Stockfish: '+str(e))
    try:
        config={}
        if 'Threads' in engine.options:config['Threads']=max(1,min(4,args.threads))
        if 'Hash' in engine.options:config['Hash']=64
        if 'UCI_ShowWDL' in engine.options:config['UCI_ShowWDL']=True
        engine.configure(config)
        infos=engine.analyse(board,chess.engine.Limit(time=args.seconds),multipv=args.variants)
    finally:engine.quit()
    elapsed=time.monotonic()-start
    rows=[]
    for info in infos:
        if not info.get('pv') or 'score' not in info:continue
        score=info['score'].pov(board.turn)
        # Native engine WDL preferred; otherwise python-chess Stockfish model.
        native=info.get('wdl');wdl=native.pov(board.turn) if native else score.wdl(model='sf',ply=board.ply())
        rows.append((info['pv'][0].uci(),score,wdl,info.get('depth','?'),'движок' if native else 'модель'))
    if not rows:raise SystemExit('Движок не вернул оценку')
    top=rows[0][2].expectation()
    details=[]
    for i,(move,score,w,depth,source) in enumerate(rows):
        loss=max(0,(top-w.expectation())*100)
        total=w.wins+w.draws+w.losses
        line=f'{i+1}. {move} | оценка {score} | победа {w.wins/total*100:.1f}% | ничья {w.draws/total*100:.1f}% | поражение {w.losses/total*100:.1f}% | потеря ожидания {loss:.1f} п.п. | depth {depth} ({source})'
        print(line)
        details.append((move,loss,w))
    print(f'Общее время анализа: {elapsed:.2f} с. WDL — оценка движка, не гарантия результата.')
    if args.geom:
        m,_,w=details[0];total=w.wins+w.draws+w.losses
        detail=f'В {w.wins/total*100:.0f}% / Н {w.draws/total*100:.0f}% / П {w.losses/total*100:.0f}% • {elapsed:.2f}с'
        frame=make_frame(args.geom,not args.black_bottom,[(m,loss>=10) for m,loss,w in details],f'Лучший: {m[:2]} → {m[2:4]} • depth {rows[0][3]}',detail,args.ttl)
        if not post('/arrow',frame):print('Не удалось отправить стрелки: запусти оверлей.')


def main():
    argv=sys.argv[1:]
    if not argv or argv[0] in ('-h','--help'):
        print('Команды: test | clear | health | live [параметры chess_helper] | once [параметры] | fen "FEN" [--seconds 0.6 --variants 3 --geom X Y S]');return
    if argv[0]=='test':demo();return
    if argv[0]=='clear':print('OK' if post('/clear') else 'Нет связи');return
    if argv[0]=='health':print('V2 OK' if is_v2() else 'V2 не отвечает');return
    if argv[0]=='fen':
        p=argparse.ArgumentParser();p.add_argument('fen');p.add_argument('--engine',default='stockfish');p.add_argument('--seconds',type=float,default=.6);p.add_argument('--variants',type=int,choices=[1,2,3],default=3);p.add_argument('--threads',type=int,default=2);p.add_argument('--geom',nargs=3,type=float,metavar=('X','Y','S'));p.add_argument('--black-bottom',action='store_true');p.add_argument('--ttl',type=float,default=TTL);a=p.parse_args(argv[1:]);
        if not .05<=a.seconds<=30 or not .25<=a.ttl<=600 or (a.geom and not a.geom[2]>0):p.error('Недопустимое время или размер клетки')
        analyze_fen(a);return
    ttl=TTL
    if '--ttl' in argv:
        i=argv.index('--ttl')
        try:ttl=float(argv[i+1]);assert .25<=ttl<=600
        except (ValueError,IndexError,AssertionError):raise SystemExit('--ttl: 0.25–600 секунд')
        del argv[i:i+2]
    legacy(argv,ttl)


if __name__=='__main__':main()

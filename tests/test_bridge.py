import sys
import types
import unittest
from unittest.mock import patch
import overlay_bridge as b

class BridgeTests(unittest.TestCase):
    def test_move_formats(self):
        for form in ('(e2→e4)','e2 -> e4','e2-e4','e2 e4','e2e4','E2—E4'):
            self.assertEqual(b.moves(form),['e2e4'])
        self.assertEqual(b.moves('a7a8q'),['a7a8q'])
        self.assertEqual(b.moves('Ошибка 10%'),[])
    def test_geometry(self):
        self.assertEqual(b.center('a1',(10,20,100)),(60,770))
        self.assertEqual(b.center('a1',(10,20,100),False),(760,70))
    def test_frame(self):
        f=b.make_frame((10,20,100),True,[('e2e4',False),('g1f3',False),('d2d4',True)],'Best','detail',12)
        self.assertEqual([a['color'] for a in f['arrows']],['#43E5A0','#69B8FF','#FF667D'])
        self.assertEqual(f['ttl'],12000)
        self.assertEqual(f['board_bottom'],820)
    def test_capture_does_not_wait_ttl(self):
        ch=types.ModuleType('chess_helper');ch.analyze_position=lambda *a:None;ch.notify=lambda *a:None;ch.clear_notification=lambda *a:None;ch.capture_frame=lambda *a:'frame'
        def main():
            ch.analyze_position(None,(0,0,100),None,True,None)
            ch.notify('Лучший ход: e2 -> e4','Оценка: +0.3')
            self.assertEqual(ch.capture_frame(None,None),'frame')
        ch.main=main
        with patch.dict(sys.modules,{'chess_helper':ch}),patch.object(b,'is_v2',return_value=True),patch.object(b,'post',return_value=True) as post,patch.object(b.time,'sleep') as sleep,patch.object(sys,'argv',['overlay_bridge.py']):
            b.legacy(['live'],15)
            sleep.assert_called_once_with(.10)
            self.assertEqual([c.args[0] for c in post.call_args_list],['/arrow','/visibility','/visibility'])
            self.assertEqual(post.call_args_list[-1].args[1],{'visible':True})
    def test_restore_even_when_capture_fails(self):
        ch=types.ModuleType('chess_helper');ch.analyze_position=lambda *a:None;ch.notify=lambda *a:None;ch.clear_notification=lambda *a:None
        def fail(*a):raise RuntimeError('capture')
        ch.capture_frame=fail
        def main():
            ch.analyze_position(None,(0,0,100),None,True,None);ch.notify('e2e4','')
            with self.assertRaises(RuntimeError):ch.capture_frame(None,None)
        ch.main=main
        with patch.dict(sys.modules,{'chess_helper':ch}),patch.object(b,'is_v2',return_value=True),patch.object(b,'post',return_value=True) as post,patch.object(b.time,'sleep'),patch.object(sys,'argv',['overlay_bridge.py']):
            b.legacy(['live'],15)
            self.assertEqual(post.call_args_list[-1].args,('/visibility',{'visible':True}))

if __name__=='__main__':unittest.main()

"""Selection, restart, and automatic recovery. Uses mocks or loopback only."""
import sys
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import libtorrent as lt

WORK=Path(__file__).resolve().parents[1]
sys.path[:0]=[str(WORK/'app'),str(WORK/'fixture')]
import engine
import seed


class RecoveryTests(unittest.TestCase):
    def setUp(self):
        # Deliberately no libtorrent session: all announce operations are mocks.
        self.e=engine.Engine.__new__(engine.Engine)
        self.e.jobs={'k':dict(paused=False,done=False)}
        self.e.stalls={}
        self.e.last_refresh={}
        self.e.cfg={}
        self.e.private=set()
        self.e.errors={}
        self.e.isolated=False
        self.h=Mock()
        self.h.flags.return_value=0
        self.s=SimpleNamespace(paused=False,errc=SimpleNamespace(value=lambda:0),
                               state=lt.torrent_status.downloading_metadata,
                               has_metadata=False,total_payload_download=0,total_wanted_done=0)

    def tick(self,t):
        self.e._retry('k',self.h,self.s,t)

    def test_backoff_then_progress(self):
        self.tick(0)
        self.tick(29)
        self.h.force_reannounce.assert_not_called()
        for count,when in enumerate([30,120,300,600,1200,2400,4200,6000],1):
            self.tick(when-1)
            self.assertEqual(self.h.force_reannounce.call_count,count-1)
            self.tick(when)
            self.assertEqual(self.h.force_reannounce.call_count,count)
            self.assertEqual(self.h.force_dht_announce.call_count,count)
        self.h.add_tracker.assert_not_called()
        self.h.force_reannounce.assert_called_with()
        self.s.has_metadata=True
        self.s.state=lt.torrent_status.downloading
        self.tick(6100)
        self.assertEqual(self.e.stalls['k'].retries,0)
        self.s.total_payload_download=32768
        self.tick(6200)
        self.assertEqual(self.e.stalls['k'].next,6230)

    def test_private_disabled_paused_and_dht_disabled(self):
        self.tick(0)
        self.e.private.add('k')
        self.tick(600)
        self.e.private.clear()
        self.e.cfg['autoRetry']=False
        self.tick(1200)
        self.e.cfg['autoRetry']=True
        self.s.paused=True
        self.tick(1800)
        self.h.force_reannounce.assert_not_called()
        self.assertNotIn('k',self.e.stalls)
        self.s.paused=False
        self.h.flags.return_value=lt.torrent_flags.disable_dht
        self.tick(2000)
        self.tick(2300)
        self.h.force_reannounce.assert_called_once_with()
        self.h.force_dht_announce.assert_not_called()

    def test_network_switch_reconnects_stalls_without_rebinding_healthy_sockets(self):
        self.tick(0)
        self.tick(30)
        self.e.session=Mock()
        self.e.session.listen_port.return_value=0
        self.e.session.is_listening.return_value=True
        self.e.nodes=0
        self.e.last_rebind=0
        self.e.network_changed=True
        self.e._network_tick(50)
        self.assertEqual(self.e.stalls['k'].next,60)
        self.tick(59)
        self.h.force_reannounce.assert_called_once_with()
        self.tick(60)
        self.assertEqual(self.h.force_reannounce.call_count,2)
        self.e._network_tick(120)
        self.e.session.reopen_network_sockets.assert_not_called()
        self.e.session.is_listening.return_value=False
        self.e._network_tick(125)
        self.e._network_tick(135)
        self.e.session.reopen_network_sockets.assert_called_once_with(0)


class SelectionTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory(dir=WORK/'tests')
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name)
        self.cfg=dict(folder=str(self.root/'data'),extra=False,down=0,up=0,connections=50)
        self.e=self.open()
        self.addCleanup(lambda:self.e.close())

    def open(self):
        return engine.Engine(self.root/'state',self.cfg,isolated=True)

    def wait(self,condition,seconds=18):
        end=time.monotonic()+seconds
        while True:
            row=self.e.summary()['tasks'][0]
            self.assertFalse(row['error'],row)
            if condition(row):
                return row
            if time.monotonic()>=end:
                self.fail('timed out: '+str(row))
            time.sleep(.06)

    def test_priority_and_selection_quick_restart(self):
        p=lt.load_torrent_file(str(seed.TORRENT))
        k=self.e.add(p)['id']
        self.wait(lambda r:r['state']=='waiting')
        for bad in (None,[],[False],[1,-1],[3],['1']):
            with self.assertRaises(ValueError):
                self.e.act(k,'select',bad)
        self.e.act(k,'pause')
        self.e.act(k,'priority','1')
        self.e.act(k,'select',[1])
        self.e.close()
        self.e=self.open()
        row=self.wait(lambda r:r['state']=='paused')
        self.assertTrue(row['partial'])
        self.assertEqual(row['size'],seed.VIDEO.stat().st_size)
        self.assertIsNone(row['retryIn'])
        self.assertIsNone(row['eta'])
        self.assertEqual(self.e.handles[k].get_file_priorities(),[0,7])
        self.assertEqual([x['priority'] for x in self.e.details(k)['files']],[0,7])
        with self.assertRaises(ValueError):
            self.e.act(k,'priority','0')
        self.e.act(k,'select',[0,1])
        self.wait(lambda r:not r['partial'] and r['state']=='paused')
        self.assertEqual(self.e.handles[k].get_file_priorities(),[4,7])

    def test_complete_subset_then_expand(self):
        sender=seed.loopback()
        p=lt.load_torrent_file(str(seed.TORRENT))
        source=seed.add(sender,p,seed.MEDIA.parent)
        self.addCleanup(sender.remove_torrent,source)
        until=time.monotonic()+6
        while not (source.status().is_seeding and sender.listen_port()):
            self.assertLess(time.monotonic(),until)
            time.sleep(.05)
        p=lt.load_torrent_file(str(seed.TORRENT))
        p.peers=[('127.0.0.1',sender.listen_port())]
        p.file_priorities=[4,0]
        k=self.e.add(p)['id']
        row=self.wait(lambda r:r['state']=='done' and self.e.handles[k].status().paused)
        self.assertTrue(row['partial'])
        self.assertEqual(row['size'],seed.NOTE.stat().st_size)
        self.assertEqual(row['size'],row['received'])
        self.assertFalse(self.e.handles[k].status().is_seeding)
        self.e.close()
        self.e=self.open()
        self.wait(lambda r:r['state']=='done' and r['partial'])
        self.e.act(k,'select',[0,1])
        self.wait(lambda r:r['state']=='done' and not r['partial'])
        self.assertTrue(self.e.handles[k].status().is_seeding)
        data=Path(self.e.details(k)['folder'])/'LoopbackTest'/'orbit.mp4'
        self.e.close()
        self.assertTrue(data.read_bytes()==seed.VIDEO.read_bytes())


if __name__=='__main__':
    unittest.main()

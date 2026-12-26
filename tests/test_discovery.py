"""Exercise discovery and metadata repair without contacting a public network."""
import socket
import struct
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

import libtorrent as lt

WORK = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(WORK / name) for name in ('app', 'fixture', 'tests')]
import engine
import seed
from test_mirror import Mirror


class Tracker(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if not self.path.startswith('/announce?'):
            self.send_error(404)
            return
        peers = b''
        if self.server.peer:
            peers = socket.inet_aton('127.0.0.1') + struct.pack('!H', self.server.peer)
        payload = lt.bencode({b'interval': 300, b'peers': peers})
        self.server.hits.append(self.path)
        self.send_response(200)
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


class DiscoveryTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=WORK / 'tests')
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.cfg = dict(folder=str(self.root / 'files'), extra=True,
                        connections=35, down=0, up=0)
        self.source = engine.parse_source(data=seed.TORRENT.read_bytes())
        self.assertFalse(self.source.trackers or self.source.url_seeds or self.source.peers)
        self.magnet = lt.make_magnet_uri(self.source.ti)
        self.tracker = self.http(Tracker)
        self.url = f'http://127.0.0.1:{self.tracker.server_port}/announce'
        pool = patch.object(engine, 'EXTRA', [self.url])
        pool.start()
        self.addCleanup(pool.stop)
        self.e = self.open()
        self.addCleanup(lambda: self.e.close())

    def http(self, handler):
        server = ThreadingHTTPServer(('127.0.0.1', 0), handler)
        self.addCleanup(server.server_close)
        server.hits = []
        server.peer = 0
        thread = threading.Thread(target=server.serve_forever, args=(.05,), daemon=True)
        thread.start()
        self.addCleanup(thread.join, 2)
        self.addCleanup(server.shutdown)
        return server

    def open(self):
        e = engine.Engine(self.root / 'state', self.cfg, isolated=True)
        # Keep the native session bound to loopback, with DHT/LSD disabled.
        # Exercise the application's public discovery policy with a local pool.
        with e.lock:
            e._init()
            settings = e.session.get_settings()
            self.assertEqual(settings['outgoing_interfaces'], '127.0.0.1')
            self.assertFalse(settings['enable_dht'] or settings['enable_lsd'])
            e.isolated = False
        return e

    def row(self):
        rows = self.e.summary()['tasks']
        self.assertEqual(len(rows), 1)
        self.assertFalse(rows[0]['error'], rows)
        return rows[0]

    def wait(self, condition, seconds=18):
        end = time.monotonic() + seconds
        while not condition():
            if time.monotonic() >= end:
                self.fail(f'Timeout: {self.e.summary()}')
            time.sleep(.05)

    def test_magnet_http_tracker_finds_seed_only_after_opt_in(self):
        sender = seed.loopback()
        handle = seed.add(sender, self.source, seed.MEDIA.parent)
        self.addCleanup(sender.remove_torrent, handle)
        self.wait(lambda: handle.status().is_seeding and sender.listen_port())
        self.tracker.peer = sender.listen_port()
        k = self.e.add(engine.parse_source(self.magnet))['id']
        self.assertEqual(self.row()['trackerCount'], 0)
        self.assertFalse(self.row()['publicMagnet'])
        self.assertTrue(self.row()['diagnosis'])
        self.assertFalse(self.tracker.hits)
        self.e.act(k, 'boost')
        self.assertEqual(self.row()['trackerCount'], 1)
        self.assertTrue(self.row()['publicMagnet'])
        self.wait(lambda: self.row()['state'] == 'done')
        self.assertTrue(self.tracker.hits)
        self.assertEqual(self.row()['trackerOK'], 1)
        self.assertEqual(self.row()['received'], seed.VIDEO.stat().st_size + seed.NOTE.stat().st_size)

    def test_known_public_magnet_early_announce_and_global_setting(self):
        self.e.apply(dict(self.cfg, extra=False))
        self.e.add(engine.parse_source(self.magnet), public_magnet=True)
        self.assertTrue(self.row()['publicMagnet'])
        self.assertEqual(self.row()['trackerCount'], 0)
        self.e.apply(self.cfg)
        self.assertEqual(self.row()['trackerCount'], 1)
        self.wait(lambda: self.row()['trackerOK'] == 1, seconds=8)
        self.assertFalse(self.row()['meta'])
        self.assertTrue(self.tracker.hits)

    def test_restored_legacy_magnet_does_not_opt_in(self):
        k = self.e.add(engine.parse_source(self.magnet))['id']
        self.e.close()
        del self.e.jobs[k]['publicMagnet']
        engine.save_json(self.e.file, self.e.jobs)
        self.e = self.open()
        self.e.apply(self.cfg)
        self.assertFalse(self.row()['publicMagnet'])
        self.assertEqual(self.row()['trackerCount'], 0)
        self.assertFalse(self.tracker.hits)

    def test_private_never_supplemented(self):
        data = lt.bdecode(seed.TORRENT.read_bytes())
        data[b'info'][b'private'] = 1
        private = engine.parse_source(data=lt.bencode(data))
        k = self.e.add(private, public_magnet=True)['id']
        with self.assertRaises(ValueError):
            self.e.act(k, 'boost')
        self.assertFalse(self.row()['publicMagnet'])
        self.assertEqual(self.row()['trackerCount'], 0)
        self.assertFalse(self.tracker.hits)
        self.e.act(k, 'remove')
        # A magnet may be mislabeled. Remove the helpers on learning it is private.
        pending = engine.parse_source(lt.make_magnet_uri(private.ti))
        self.e.add(pending, public_magnet=True)
        self.assertEqual(self.row()['trackerCount'], 1)
        self.assertTrue(self.e.add(private)['duplicate'])
        self.wait(lambda: self.row()['meta'])
        self.assertFalse(self.row()['publicMagnet'])
        self.assertEqual(self.row()['trackerCount'], 0)
        self.assertTrue(self.e.details(k)['private'])

    def test_duplicate_torrent_repairs_paused_magnet_and_retains_http_seed(self):
        self.cfg['extra'] = False
        mirror = self.http(Mirror)
        mirror.media = {'/LoopbackTest/' + f.name: f.read_bytes() for f in (seed.VIDEO, seed.NOTE)}
        data = lt.bdecode(seed.TORRENT.read_bytes())
        data[b'url-list'] = [f'http://127.0.0.1:{mirror.server_port}/'.encode()]
        data[b'announce'] = self.url.encode()
        k = self.e.add(engine.parse_source(self.magnet))['id']
        self.e.act(k, 'pause')
        result = self.e.add(engine.parse_source(data=lt.bencode(data)))
        self.assertEqual(result, dict(id=k, duplicate=True))
        self.wait(lambda: self.row()['meta'] and self.row()['state'] == 'paused')
        self.assertEqual(self.row()['webSeedCount'], 1)
        self.assertEqual(self.row()['trackerCount'], 1)
        self.e.close()
        self.e = self.open()
        self.assertEqual(self.row()['state'], 'paused')
        self.assertEqual(self.row()['webSeedCount'], 1)
        self.assertEqual(self.row()['trackerCount'], 1)
        self.assertFalse(mirror.hits)
        self.e.act(k, 'resume')
        self.wait(lambda: self.row()['state'] == 'done')
        self.assertEqual({name for name, _, _ in mirror.hits}, set(mirror.media))
        self.assertEqual(self.row()['received'], sum(map(len, mirror.media.values())))


class BootstrapTests(unittest.TestCase):
    def test_tracker_health_across_listener_and_protocol_variants(self):
        unavailable = dict(fails=1, last_error={'value': 10049})
        pending = dict(updating=True)
        connected = dict(start_sent=True, fails=0)
        tracker = dict(verified=True, fails=1, endpoints=[
            dict(info_hashes=[unavailable, {}]),
            dict(info_hashes=[unavailable, connected])])
        failed = dict(endpoints=[dict(info_hashes=[{}, unavailable])])
        trying = dict(endpoints=[dict(info_hashes=[unavailable, pending])])
        legacy = dict(verified=True, fails=0)
        self.assertEqual(engine.tracker_health([tracker, failed, trying, legacy]), (2, 1))

    def test_compact_routing_table_omits_ids_torrents_and_zero_ports(self):
        addr = socket.inet_aton('127.0.0.1') + struct.pack('!H', 6881)
        raw = lt.bencode({b'settings': {b'other': 1}, b'dht state': {
            b'node-id': b'x' * 20, b'nodes': [addr, b'invalid', bytes(6)]}})
        compact = engine.dht_contacts(raw)
        self.assertEqual(lt.bdecode(compact), {b'dht state': {b'nodes': [addr]}})
        state = lt.read_session_params(compact, engine.DHT_STATE)
        saved = lt.write_session_params_buf(state, engine.DHT_STATE)
        self.assertEqual(engine.dht_contacts(saved), compact)

    def test_v2_raw_hash_and_conflicting_hybrid(self):
        v2 = '12' * 32
        p = engine.parse_source(v2)
        self.assertEqual(engine.hashes(p.info_hashes), [v2])
        hybrid = 'magnet:?xt=urn:btih:' + 'ab' * 20 + '&xt=urn:btmh:1220'
        left = engine.parse_source(hybrid + v2)
        right = engine.parse_source(hybrid + '34' * 32)
        self.assertTrue(engine._compatible(p.info_hashes, left.info_hashes))
        self.assertFalse(engine._compatible(left.info_hashes, right.info_hashes))


if __name__ == '__main__':
    unittest.main()

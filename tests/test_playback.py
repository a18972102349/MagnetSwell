"""Regression tests for byte-range playback. All data and network interfaces are local."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import shutil
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

WORK = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(WORK / "app"), str(WORK / "fixture")]
import engine
import seed


class PlaybackTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=WORK / "tests")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.client = engine.Engine(self.root / "state", dict(
            folder=str(self.root), down=0, up=0, connections=20, extra=False),
            isolated=True)
        self.addCleanup(self.client.close)
        self.params = engine.parse_source(data=seed.TORRENT.read_bytes())
        self.assertFalse(self.params.peers or self.params.trackers or self.params.url_seeds)
        self.key = str(self.params.ti.info_hashes().v1)

    def start(self, complete=False):
        if complete:
            shutil.copytree(seed.MEDIA.parent, self.root / ("CY-" + self.key[:12]))
        self.client.add(self.params)
        until = time.monotonic() + 6
        expected = "done" if complete else "waiting"
        while self.client.summary()["tasks"][0]["state"] != expected:
            if time.monotonic() > until:
                self.fail("Fixture did not reach the expected state")
            time.sleep(.02)
        self.handle = self.client.handles[self.key]
        self.length, self.mime, self.stream = self.client.media(self.key, 1)

    def test_verified_concurrent_ranges(self):
        self.start(complete=True)
        data = seed.VIDEO.read_bytes()
        self.assertEqual(self.length, len(data))
        self.assertEqual(self.mime, "video/mp4")
        def unexpected_probe():
            self.fail("Already available pieces must not poll the network socket")
        self.assertEqual(b"".join(self.stream(0, 4095, unexpected_probe)), data[:4096])
        self.assertEqual(len(self.client.blocks), 1, "A short range must not prefetch past its end")
        ranges = [(0, 78000), (12, 78000), (16300, 82555), (52516, 93182),
                  (2450000, len(data) - 1), (60000, 60000)]
        def read(pair):
            return b"".join(self.stream(*pair, unexpected_probe))
        calls = []
        original = engine.lt.torrent_handle.read_piece
        def counted(handle, index):
            calls.append(index)
            return original(handle, index)
        with patch.object(engine.lt.torrent_handle, "read_piece", counted):
            with ThreadPoolExecutor(6) as pool:
                results = list(pool.map(read, ranges))
        self.assertTrue(calls)
        self.assertEqual(len(calls), len(set(calls)), "Concurrent reads should share disk I/O")
        for result, (a, b) in zip(results, ranges):
            self.assertTrue(result == data[a:b+1])
        self.assertTrue(read((0, self.length-1)) == data)
        self.assertFalse(self.client.reading)
        self.assertFalse(self.client.deadlines)
        self.assertLessEqual(self.client.cache_size, 32 * 1024 * 1024)
        self.assertLessEqual(len(self.client.blocks), 128)
        self.assertEqual(self.client.cache_size, sum(map(len, self.client.blocks.values())))

    def test_abandoned_probe_releases_only_its_own_deadlines(self):
        self.start()
        entered = threading.Event()
        stop = threading.Event()
        def first_stream():
            def disconnected():
                entered.set()
                return stop.is_set()
            return list(self.stream(0, 1023, disconnected))
        with ThreadPoolExecutor(1) as pool:
            old = pool.submit(first_stream)
            try:
                self.assertTrue(entered.wait(2))
                with self.client.lock:
                    self.assertEqual(len(self.client.deadlines), 1)
                    self.assertEqual(len(self.client.deadlines[(self.handle, 0)]), 1)
                def cancel_seek():
                    with self.client.lock:
                        self.assertEqual(len(self.client.deadlines[(self.handle, 0)]), 2)
                        self.assertLessEqual(len(self.client.deadlines), 40)
                    return True
                self.assertEqual(list(self.stream(0, self.length-1, cancel_seek)), [])
                with self.client.lock:
                    self.assertEqual(len(self.client.deadlines), 1)
                    self.assertEqual(len(self.client.deadlines[(self.handle, 0)]), 1)
            finally:
                stop.set()
            self.assertEqual(old.result(timeout=2), [])
        self.assertFalse(self.client.deadlines)
        self.assertFalse(self.client.reading)

    def test_skip_incomplete_media_and_validate_range(self):
        self.start()
        for bounds in [(-1, 3), (1, 0), (0, self.length)]:
            with self.assertRaises(ValueError):
                list(self.stream(*bounds))
        self.handle.file_priority(1, 0)
        until = time.monotonic() + 2
        while self.handle.file_priority(1) and time.monotonic() < until:
            time.sleep(.02)
        self.assertFalse(self.handle.file_priority(1))
        with self.assertRaises(ValueError):
            self.client.media(self.key, 1)
        with self.assertRaises(OSError):
            list(self.stream(0, 1023))
        self.assertFalse(self.client.deadlines)


if __name__ == "__main__":
    unittest.main()

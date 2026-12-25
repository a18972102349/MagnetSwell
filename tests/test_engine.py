"""End-to-end test against a throttled, loopback-only BitTorrent peer."""
import sys
import tempfile
import time
import unittest
from pathlib import Path

import libtorrent as lt

WORK = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(WORK / "app"), str(WORK / "fixture")]
import engine
import seed


class SourceTests(unittest.TestCase):
    def test_invalid_sources(self):
        for uri in ("", "magnet:?dn=NoHash", "magnet:?xt=urn:btih:123", "file:///video"):
            with self.subTest(uri=uri), self.assertRaises(ValueError):
                engine.parse_source(uri)
        with self.assertRaises(ValueError):
            engine.parse_source(data=b"not a torrent")

    def test_reject_invalid_mirrors(self):
        for uri in ("file:///video", "https://user:password@example.invalid",
                    "https://example.invalid/\r\nx", "http://"):
            with self.subTest(uri=uri), self.assertRaises(ValueError):
                engine.validate_http(uri)


class TransferTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=WORK / "tests")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.config = dict(folder=str(self.root / "下载"), down=0, up=0,
                           connections=30, extra=False)
        self.video = seed.VIDEO.read_bytes()
        self.torrent = seed.TORRENT.read_bytes()

        # Use a random local port and read-only fixture files so multiple
        # independent test runs need no fixed port or shared mutable state.
        self.sender = seed.loopback()
        p = engine.parse_source(data=self.torrent)
        self.assertFalse(p.trackers or p.url_seeds or p.http_seeds)
        p.upload_limit = 300 * 1024
        self.source = seed.add(self.sender, p, seed.MEDIA.parent)
        self.addCleanup(self.stop_sender)
        end = time.monotonic() + 8
        while not (self.sender.listen_port() and self.source.status().is_seeding):
            if time.monotonic() >= end:
                self.fail("Local test seed did not start")
            time.sleep(.05)
        self.magnet = lt.make_magnet_uri(p.ti) + "&x.pe=127.0.0.1:" + str(self.sender.listen_port())
        self.client = self.open_client()
        self.addCleanup(lambda: self.client.close())

    def stop_sender(self):
        self.sender.remove_torrent(self.source)
        self.source = self.sender = None

    def open_client(self):
        return engine.Engine(self.root / "state", self.config, isolated=True)

    def wait_task(self, match, timeout=20):
        end = time.monotonic() + timeout
        while True:
            tasks = self.client.summary()["tasks"]
            self.assertEqual(len(tasks), 1)
            row = tasks[0]
            self.assertEqual(row["id"], self.key)
            self.assertFalse(row["error"], row)
            if match(row):
                return row
            if time.monotonic() > end:
                self.fail(f"Timed out waiting for local transfer: {row}")
            time.sleep(.05)

    def test_magnet_play_pause_restart_finish_remove(self):
        params = engine.parse_source(self.magnet)
        self.assertIsNone(params.ti)
        result = self.client.add(params)
        self.assertFalse(result["duplicate"])
        self.key = result["id"]
        self.assertEqual(self.key, str(params.info_hashes.v1))
        settings = self.client.session.get_settings()
        self.assertTrue(settings["listen_interfaces"].startswith("127.0.0.1:"))
        for switch in ("enable_dht", "enable_upnp", "enable_natpmp", "enable_lsd"):
            self.assertFalse(settings[switch])

        self.wait_task(lambda row: row["meta"])
        details = self.client.details(self.key)
        self.assertEqual([(f["i"], f["media"]) for f in details["files"]],
                         [(0, False), (1, True)])
        for i in (-1, 0, 2):
            with self.subTest(index=i), self.assertRaises(ValueError):
                self.client.media(self.key, i)
        length, mime, stream = self.client.media(self.key, 1)
        self.assertEqual((length, mime), (len(self.video), "video/mp4"))
        # Offsets in this multi-file torrent are not piece-aligned. Check
        # the first packet, then a seek spanning several piece boundaries.
        for a, b in [(0, 4095), (16230, 73317)]:
            self.assertTrue(b"".join(stream(a, b)) == self.video[a:b + 1])
        del stream
        partial = self.wait_task(lambda row: row["received"] > 0)
        self.assertLess(partial["progress"], 1.0, "Playback waited for the full file")
        def pieces():
            handle = self.client.handles[self.key]
            bits = handle.status(lt.torrent_handle.query_pieces).pieces
            return {i for i, have in enumerate(bits) if have}
        verified = pieces()
        self.assertTrue(verified)

        self.client.act(self.key, "pause")
        paused = self.wait_task(lambda row: row["state"] == "paused")
        self.assertLess(paused["progress"], 1.0)
        self.client.close()
        self.client = self.open_client()
        restored = self.wait_task(lambda row: row["state"] == "paused" and
                                  row["received"] >= partial["received"])
        self.assertTrue(restored["meta"])
        self.assertTrue(verified.issubset(pieces()), "Missing verified pieces after restart")
        self.assertLess(restored["progress"], 1.0)
        self.assertEqual(self.client.details(self.key)["folder"], details["folder"])
        self.client.act(self.key, "resume")
        self.wait_task(lambda row: row["received"] > restored["received"])
        done = self.wait_task(lambda row: row["state"] == "done")
        self.assertEqual(done["received"], len(self.video) + seed.NOTE.stat().st_size)
        self.assertEqual(done["progress"], 1.0)
        _, _, stream = self.client.media(self.key, 1)
        self.assertTrue(b"".join(stream(length - 18765, length - 1)) == self.video[-18765:])
        del stream

        # Adding the original torrent or raw hash must not create extra jobs.
        for source in (engine.parse_source(data=self.torrent), engine.parse_source(self.key)):
            self.assertEqual(self.client.add(source), dict(id=self.key, duplicate=True))
        self.client.close()
        folder = Path(details["folder"])
        self.assertTrue(folder.is_relative_to(self.root))
        video = folder / details["files"][1]["name"]
        note = folder / details["files"][0]["name"]
        self.assertTrue(video.read_bytes() == self.video)
        self.assertEqual(note.read_bytes(), seed.NOTE.read_bytes())

        self.client = self.open_client()
        self.wait_task(lambda row: row["state"] == "done")
        self.client.act(self.key, "remove")
        self.assertFalse(self.client.summary()["tasks"])
        self.client.close()
        self.client = self.open_client()
        self.assertFalse(self.client.summary()["tasks"])
        self.assertTrue(video.read_bytes() == self.video)
        self.assertTrue(note.is_file())


if __name__ == "__main__":
    unittest.main()

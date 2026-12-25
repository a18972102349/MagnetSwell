"""Download the original test clip exclusively through a loopback BEP 19 web seed."""
import re
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import libtorrent as lt

WORK = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(WORK / "app"), str(WORK / "fixture")]
import engine
import seed


class Mirror(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def handle(self):
        try:
            super().handle()
        except (ConnectionResetError, BrokenPipeError):
            # libtorrent drops the keep-alive socket as soon as it finishes.
            pass

    def do_GET(self):
        payload = self.server.media.get(self.path)
        if payload is None:
            self.send_error(404)
            return
        end = len(payload) - 1
        header = self.headers.get("Range", "")
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", header)
        if header and not match:
            self.send_error(416)
            return
        a = int(match[1]) if match else 0
        b = min(int(match[2]), end) if match and match[2] else end
        if not 0 <= a <= b:
            self.send_error(416)
            return
        self.server.hits.append((self.path, a, b))
        self.send_response(206 if match else 200)
        if match:
            self.send_header("Content-Range", f"bytes {a}-{b}/{len(payload)}")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(b - a + 1))
        self.end_headers()
        self.wfile.write(payload[a:b + 1])


class MirrorTests(unittest.TestCase):
    def test_download_without_bt_peers(self):
        server = ThreadingHTTPServer(("127.0.0.1", 0), Mirror)
        self.addCleanup(server.server_close)
        server.hits = []
        server.media = {"/LoopbackTest/" + f.name: f.read_bytes()
                        for f in (seed.VIDEO, seed.NOTE)}
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 2)
        self.addCleanup(server.shutdown)

        tmp = tempfile.TemporaryDirectory(dir=WORK / "tests")
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        client = engine.Engine(root / "state", dict(folder=str(root / "镜像"),
                               down=0, up=0, connections=25, extra=False), isolated=True)
        self.addCleanup(client.close)
        params = engine.parse_source(data=seed.TORRENT.read_bytes())
        self.assertFalse(params.peers or params.trackers or params.url_seeds or params.http_seeds)
        params.flags |= (lt.torrent_flags.disable_pex | lt.torrent_flags.disable_lsd |
                         lt.torrent_flags.disable_dht)
        key = client.add(params)["id"]
        settings = client.session.get_settings()
        self.assertEqual(settings["outgoing_interfaces"], "127.0.0.1")
        self.assertTrue(settings["ssrf_mitigation"])
        self.assertFalse(settings["enable_dht"] or settings["enable_lsd"])
        self.assertEqual(client.summary()["tasks"][0]["known"], 0)
        self.assertEqual(client.details(key)["webseeds"], 0)
        mirror = f"http://127.0.0.1:{server.server_port}/"
        client.act(key, "seed", mirror)
        self.assertEqual(client.details(key)["webseeds"], 1)
        end = time.monotonic() + 20
        while True:
            row = client.summary()["tasks"][0]
            self.assertFalse(row["error"], row)
            if row["state"] == "done":
                break
            if time.monotonic() > end:
                self.fail(f"Mirror did not complete transfer: {row}, requests: {server.hits}")
            time.sleep(.05)
        self.assertEqual(row["received"], sum(map(len, server.media.values())))
        self.assertEqual({p for p, _, _ in server.hits}, set(server.media))
        self.assertEqual(row["progress"], 1.0)
        details = client.details(key)
        self.assertEqual(details["trackers"], 0)
        client.close()
        for filename, data in server.media.items():
            dest = Path(details["folder"]) / filename.lstrip("/")
            self.assertTrue(dest.read_bytes() == data, filename)


if __name__ == "__main__":
    unittest.main()

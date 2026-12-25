"""Offline acceptance tests with synthetic API responses only."""
import io
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app"))
import cloud

KEY = "fake-token-for-tests"
MAGNET = "magnet:?xt=urn:btih:" + "0" * 40 + "&dn=测试&tr=https%3A%2F%2Fexample.invalid"
TASK = "TASK1"
FILES = [
    {"id": 1, "path": "/notes.zip", "selected": 0, "bytes": 5000},
    {"id": 2, "path": "/preview.mp4", "selected": 0, "bytes": 10},
    {"id": 4, "path": "/folder/正片.MP4", "selected": 0, "bytes": 600},
]


def reply(data, status=200):
    stream = io.BytesIO(json.dumps(data).encode() if data is not None else b"")
    stream.status = status
    return stream


class CloudTests(unittest.TestCase):
    def setUp(self):
        stub = patch.object(cloud, "build_opener")
        self.addCleanup(stub.stop)
        self.api = stub.start().return_value.open

    def test_cloud_lifecycle(self):
        link = "https://example.invalid/file"
        video = "https://example.invalid/video?temporary=1"
        selected = [dict(f, selected=int(f["id"] == 4)) for f in FILES]
        self.api.side_effect = [
            reply({"id": TASK}, 201),
            reply({"status": "magnet_conversion"}),
            reply({"status": "waiting_files_selection", "files": FILES}),
            reply(None, 204),
            reply({"status": "downloading", "progress": 74, "filename": "正片.MP4"}),
            reply({"status": "downloaded", "files": selected, "links": [link]}),
            reply({"download": video, "filename": "正片.MP4"}),
        ]
        self.assertEqual(cloud.submit(KEY, MAGNET), TASK)
        self.assertEqual(cloud.poll(KEY, TASK)["state"], "waiting")
        self.assertEqual(cloud.poll(KEY, TASK)["name"], "正片.MP4")
        self.assertEqual(cloud.poll(KEY, TASK)["progress"], 74)
        result = cloud.poll(KEY, TASK)
        self.assertEqual(result["state"], "ready")
        self.assertEqual(result["url"], video)
        self.assertEqual(result["progress"], 100)
        requests = [call.args[0] for call in self.api.call_args_list]
        for req in requests:
            self.assertTrue(req.full_url.startswith(cloud._BASE))
            self.assertNotIn(KEY, req.full_url)
            self.assertEqual(req.get_header("Authorization"), "Bearer " + KEY)
            self.assertNotIn("Authorization", req.headers)
        self.assertEqual(requests[0].get_method(), "POST")
        self.assertEqual(requests[0].full_url, cloud._BASE + "torrents/addMagnet")
        self.assertEqual(parse_qs(requests[0].data.decode())["magnet"], [MAGNET])
        self.assertEqual(requests[1].get_method(), "GET")
        self.assertEqual(requests[3].full_url, cloud._BASE + "torrents/selectFiles/" + TASK)
        self.assertEqual(requests[3].data, b"files=4")
        self.assertEqual(requests[-1].full_url, cloud._BASE + "unrestrict/link")
        self.assertEqual(parse_qs(requests[-1].data.decode())["link"], [link])

    def test_repeated_selection(self):
        self.api.side_effect = [
            reply({"status": "waiting_files_selection", "files": FILES}), reply(None, 202)
        ]
        self.assertEqual(cloud.poll(KEY, TASK)["state"], "waiting")

    def test_rejected_without_side_effects(self):
        for token, magnet in [("", MAGNET), ("bad\r\ntoken", MAGNET),
                              (KEY, "magnet:?xt=urn:btih:1"), (KEY, "http://example.invalid")]:
            with self.assertRaises(ValueError):
                cloud.submit(token, magnet)
        with self.assertRaises(ValueError):
            cloud.poll(KEY, "../user")
        self.api.assert_not_called()

    def test_bad_token_and_network_details_stay_private(self):
        for status, code, expected in [(401, 8, "令牌"), (403, 20, "高级账户"),
                                       (429, 34, "频繁"), (403, 35, "版权")]:
            body = io.BytesIO(json.dumps({"error": KEY, "error_code": code}).encode())
            self.api.side_effect = HTTPError(cloud._BASE, status, KEY, {}, body)
            with self.assertRaisesRegex(ValueError, expected) as exc:
                cloud.poll(KEY, TASK)
            self.assertNotIn(KEY, str(exc.exception))
        self.api.side_effect = URLError(KEY)
        with self.assertRaisesRegex(ValueError, "网络") as exc:
            cloud.poll(KEY, TASK)
        self.assertNotIn(KEY, str(exc.exception))

    def test_terminal_status_and_unsupported_formats(self):
        for status in ("magnet_error", "virus", "dead", "error", "unknown",
                       "waiting_files_selection", "downloaded"):
            self.api.return_value = reply({"status": status, "progress": 110, "files": FILES[:1]})
            result = cloud.poll(KEY, TASK)
            self.assertEqual(result["state"], "error")
            self.assertEqual(result["url"], "")
            self.assertEqual(result["progress"], 100)
        self.assertEqual(self.api.call_count, 7)

    def test_selected_file_mapping_and_rejected_unsafe_url(self):
        selected = [dict(f, selected=1) for f in FILES]
        links = ["https://example.invalid/" + str(f["id"]) for f in FILES]
        self.api.side_effect = [
            reply({"status": "downloaded", "files": selected, "links": links[:1]}),
            reply({"status": "downloaded", "files": selected, "links": links}),
            reply({"download": "javascript:alert(1)"}),
        ]
        self.assertEqual(cloud.poll(KEY, TASK)["state"], "error")
        with self.assertRaisesRegex(ValueError, "播放地址"):
            cloud.poll(KEY, TASK)
        self.assertEqual(parse_qs(self.api.call_args.args[0].data.decode())["link"], [links[2]])


if __name__ == "__main__":
    unittest.main()

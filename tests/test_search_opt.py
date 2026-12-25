"""Offline tests for independently requested and cached media sources."""
import base64
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import sys
import threading
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import catalog as c


class SearchOptimizationTests(unittest.TestCase):
    def setUp(self):
        c._cache.clear()
        self.addCleanup(c._cache.clear)

    def test_cold_hot_refresh_and_expiration(self):
        with patch.object(c, '_archive', return_value=c._builtin('Sintel')) as fetch:
            first = c.quick_search('Ｓｉｎｔｅｌ', 'archive')
            self.assertFalse(first['cached'])
            first['items'][0]['title'] = 'changed'
            hot = c.quick_search('sintel ', 'archive')
            self.assertTrue(hot['cached'])
            self.assertIn('Sintel', hot['items'][0]['title'])
            self.assertEqual(fetch.call_count, 1)
            refreshed = c.quick_search('Sintel', 'archive', fresh=True)
            self.assertFalse(refreshed['cached'])
            self.assertEqual(fetch.call_count, 2)
            with patch.object(c, 'CACHE_TTL', -1):
                c.quick_search('Sintel', 'archive', fresh=True)
            self.assertFalse(c.quick_search('Sintel', 'archive')['cached'])
            self.assertEqual(fetch.call_count, 4)

    def test_page_and_custom_scope(self):
        with patch.object(c, '_custom', return_value=[]) as fetch:
            conf = {'url':'https://a.invalid/api', 'key':'token_a'}
            self.assertFalse(c.quick_search('视频', 'custom', conf)['cached'])
            self.assertTrue(c.quick_search('视频', 'custom', conf)['cached'])
            self.assertFalse(c.quick_search('视频', 'custom', conf, page=2)['cached'])
            conf['key'] = 'token_b'
            self.assertFalse(c.quick_search('视频', 'custom', conf)['cached'])
            conf['url'] = 'https://b.invalid/api'
            self.assertFalse(c.quick_search('视频', 'custom', conf)['cached'])
            self.assertEqual(fetch.call_count, 4)
            self.assertNotIn('token_', repr(c._cache))

    def test_error_not_cached(self):
        with patch.object(c, '_academic', side_effect=[OSError('failed'), []]) as fetch:
            self.assertTrue(c.quick_search('test', 'academic')['warnings'])
            self.assertFalse(c.quick_search('test', 'academic')['warnings'])
            self.assertEqual(fetch.call_count, 2)

    def test_shared_flight(self):
        started, release = threading.Event(), threading.Event()

        def delayed(query):
            started.set()
            release.wait(2)
            return c._builtin(query)

        with patch.object(c, '_archive', side_effect=delayed) as fetch, ThreadPoolExecutor(6) as pool:
            lead = pool.submit(c.quick_search, 'Sintel', 'archive')
            self.assertTrue(started.wait(1))
            requests = [pool.submit(c.quick_search, 'Sintel', 'archive') for _ in range(5)]
            release.set()
            for req in requests:
                self.assertEqual(req.result(timeout=2)['items'], lead.result(timeout=2)['items'])
            self.assertEqual(fetch.call_count, 1)
            self.assertFalse(c._pending)

    def test_lru_and_large_results(self):
        with patch.object(c, 'CACHE_LIMIT', 2), patch.object(c, '_archive', return_value=[]) as provider:
            for query in ['a', 'b', 'a', 'c', 'b']:
                c.quick_search(query, 'archive')
            self.assertEqual(provider.call_count, 4)
            self.assertEqual(len(c._cache), 2)
            provider.return_value = [dict(c._builtin('Sintel')[0], description='x' * 150000)]
            c.quick_search('d', 'archive')
            self.assertFalse(c.quick_search('d', 'archive')['cached'])

    def test_hash_aliases(self):
        digest = '08ada5a7a6183aae1e09d831df6748d566095a10'
        base32 = base64.b32encode(bytes.fromhex(digest)).decode()
        v2 = 'urn:btmh:1220' + 'a'*64
        hybrid = f'magnet:?xt={v2}&xt=urn:btih:{base32}'
        item = c._builtin('Sintel')[0]
        same = c._item('Same', 'custom', 0, 'video', hybrid, seeds=12)
        v2row = c._item('v2', 'custom', 0, 'video', 'magnet:?xt='+v2)
        diff = c._item(item['title'], 'custom', 0, 'video', 'https://different.invalid/a.torrent')
        first, second = c._merge([item, same, v2row, diff])
        self.assertEqual(first['dedupeKey'], 'urn:btih:'+digest)
        self.assertEqual(first['seeds'], 12)
        self.assertEqual(second['uri'], diff['uri'])
        self.assertIsNone(item['seeds'])

    def test_video_search(self):
        docs = [{'identifier':'sample', 'title':'太空纪录片', 'mediatype':'movies'},
                {'identifier':'other', 'mediatype':'audio'}]
        with patch.object(c,'_fetch',return_value=json.dumps({'response':{'docs':docs}})) as fetch:
            response = c.quick_search('太空 紀錄片', 'archive_video')
        query = parse_qs(urlsplit(fetch.call_args.args[0]).query)['q'][0]
        for word in ('mediatype:movies','"Archive BitTorrent"','"太空"','"documentary"','"space"'):
            self.assertIn(word, query)
        [item] = response['items']
        self.assertEqual(item['kind'],'video')
        self.assertTrue(item['uri'].endswith('sample_archive.torrent'))
        self.assertEqual(len(c.quick_search('動畫', 'builtin')['items']), 4)

    def test_chinese_compounds(self):
        with patch.object(c, '_fetch', return_value='{"response":{"docs":[]}}') as fetch:
            c.quick_search('中文紀錄片', 'archive_video')
            query = parse_qs(urlsplit(fetch.call_args.args[0]).query)['q'][0]
            self.assertIn('language:(', query)
            self.assertIn('"documentary"', query)
            self.assertEqual(list(c._video_terms(['太空纪录片','某某电影'])), ['太空','纪录片','某某电影'])


if __name__ == '__main__':
    unittest.main()

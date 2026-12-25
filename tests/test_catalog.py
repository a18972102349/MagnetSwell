"""Offline tests of catalog filtering, network error behavior and adapters."""

import gzip
import io
import json
import sys
import threading
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import catalog as c

HASH = '08ada5a7a6183aae1e09d831df6748d566095a10'
CONFIG = {'url': 'http://127.0.0.1:9117/test/api?category=1', 'key': 'secret+token'}


def rss(items):
    return ('<rss xmlns:t="http://torznab.com/schemas/2015/feed"><channel>' + items
            + '</channel></rss>').encode('utf-8')


class CatalogTests(unittest.TestCase):
    def setUp(self):
        c._archive_stream.cache_clear()
        c._database, c._expires = (), 0
        self.addCleanup(c._archive_stream.cache_clear)
        self.stub = patch.object(c, '_fetch')
        self.addCleanup(self.stub.stop)
        self.fetch = self.stub.start()

    def test_local_search(self):
        items = c.search('')['items']
        self.assertGreaterEqual(len(items), 6)
        for item in items:
            self.assertTrue(item['size'] > 0)
            self.assertTrue(item['uri'].startswith('https://'))
            self.assertTrue(c._is_magnet(item['magnet']))
            if item['kind'] == 'video':
                self.assertEqual(c.resolve_stream(item['uri']), item['stream'])
                self.assertTrue(item['stream'].startswith('https://'))
        self.assertEqual(len(c.search('动画', 'builtin')['items']), 4)
        self.assertEqual(len(c.search('UBUNTU 服务器', 'builtin')['items']), 1)
        self.assertEqual(len(c.search('辛特尔', 'builtin')['items']), 1)
        self.fetch.assert_not_called()

    def test_archive(self):
        docs = [{'identifier': 'test.id.1', 'title': ['公开短片'], 'mediatype': 'movies',
                 'item_size': 1001, 'year': 2008, 'creator': ['Studio']},
                {'identifier': '../bad'}]
        self.fetch.return_value = json.dumps({'response': {'docs': docs}})
        [item] = c.search('公开 短片', 'archive')['items']
        q = parse_qs(urlsplit(self.fetch.call_args.args[0]).query)['q'][0]
        self.assertIn('format:"Archive BitTorrent"', q)
        self.assertIn('"公开" AND "短片"', q)
        self.assertEqual((item['kind'], item['size'], item['description']), ('video', 1001, '2008 · Studio'))
        self.fetch.return_value = json.dumps({'result': [
            {'name': 'tiny.webm', 'size': 10}, {'name': 'private.mp4', 'private': 'true', 'size': 1000},
            {'name': '../escaped.mp4', 'size': 600}, {'name': 'film.trailer.mp4', 'size': 400},
            {'name': 'Movie/Part #1.mp4', 'size': '200'}, {'name': 'whole.flac', 'size': '800'}]})
        self.assertEqual(c.resolve_stream(item['uri']),
                         'https://archive.org/download/test.id.1/Movie/Part%20%231.mp4')
        self.assertEqual(c.resolve_stream('https://archive.org/download/x/y_archive.torrent'), '')
        self.assertEqual(c.resolve_stream('https://bad.invalid/download/x/x_archive.torrent'), '')
        self.assertEqual(c.resolve_stream(item['uri']),
                         'https://archive.org/download/test.id.1/Movie/Part%20%231.mp4')
        self.assertEqual(self.fetch.call_count, 2)

    def test_academic_cache_and_dedup(self):
        self.fetch.return_value = rss('<item><title>Example</title><description>2025 Sintel</description>'
                                      f'<infohash>{HASH}</infohash><size>40</size></item>')
        [item] = c.search('sIntel', 'academic')['items']
        self.assertIn(HASH, item['uri'])
        self.assertEqual(item['size'], 40)
        self.assertEqual(c.search('2025', 'academic')['items'], [item])
        with patch.object(c, '_archive', return_value=[]):
            self.assertEqual(len(c.search('Sintel')['items']), 1)
        self.assertEqual(self.fetch.call_count, 1)

    def test_torznab(self):
        self.fetch.return_value = rss(
            '<item><title>Film</title><t:attr name="category" value="2040"/>'
            '<enclosure length="12" url="https://example.invalid/file.torrent"/>'
            f'<t:attr name="magneturl" value="magnet:?xt=urn:btih:{HASH}&amp;dn=Film"/>'
            '<t:attr name="size" value="403"/><t:attr name="seeders" value="0"/></item>'
            '<item><title>Book</title><category>7000</category>'
            '<link>http://127.0.0.1:9117/download/test</link></item>'
            '<item><title>Rejected</title><link>file:///dev/null</link></item>')
        film, book = c.search('你好', 'custom', CONFIG)['items']
        args = parse_qs(urlsplit(self.fetch.call_args.args[0]).query)
        self.assertEqual(args['apikey'], [CONFIG['key']])
        self.assertEqual(args['q'], ['你好'])
        self.assertEqual(args['category'], ['1'])
        self.assertTrue(film['uri'].startswith('magnet:?'))
        self.assertEqual((film['kind'], film['size'], film['seeds']), ('video', 403, 0))
        self.assertEqual(book['kind'], 'book')
        self.assertIsNone(book['seeds'])

    def test_torznab_error(self):
        self.assertTrue(c.search('foo', 'custom')['warnings'])
        self.fetch.return_value = b'<!DOCTYPE rss><rss/>'
        self.assertTrue(c.search('foo', 'custom', CONFIG)['warnings'])
        self.fetch.side_effect = OSError(CONFIG['key'])
        self.assertNotIn(CONFIG['key'], repr(c.search('foo', 'custom', CONFIG)))

    def test_slow_source(self):
        stop = threading.Event()

        def blocked(query):
            stop.wait(3)
            return []

        try:
            with (patch.object(c, '_archive', side_effect=blocked),
                  patch.object(c, '_academic', return_value=c._builtin('mnist')),
                  patch.object(c, 'TIMEOUT', 0.2)):
                result = c.search('sintel')
                self.assertEqual(len(result['items']), 2)
                self.assertEqual(len(result['warnings']), 1)
                self.assertIn('超时', result['warnings'][0])
        finally:
            stop.set()

    def test_oversized_gzip(self):
        self.stub.stop()
        raw = io.BytesIO(gzip.compress(b'A' * 8000))
        raw.headers = {'Content-Encoding': 'gzip'}
        with patch('urllib.request.build_opener') as op:
            op.return_value.open.return_value = raw
            with self.assertRaises(ValueError):
                c._fetch('https://example.invalid', limit=400)


if __name__ == '__main__':
    unittest.main()

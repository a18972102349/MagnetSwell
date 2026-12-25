"""Chinese metadata adapters, with synthetic envelopes and no network traffic."""
import base64
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import catalog
import sources_zh as sites

BTIH = '51ab' * 10
MAGNET = 'magnet:?xt=urn:btih:' + BTIH


def item(target, detail='', extra=''):
    return ('<item><title>示例 01</title><link>' + escape(detail) + '</link>'
            '<enclosure url="' + escape(target) + '" length="1"/>' + extra + '</item>')


def feed(*items):
    return ('<rss xmlns:m="urn:example"><channel>' + ''.join(items) + '</channel></rss>').encode()


class ChineseSites(unittest.TestCase):
    def setUp(self):
        sites._feeds.clear()
        self.addCleanup(sites._feeds.clear)
        f = patch.object(catalog, '_fetch')
        self.fetch = f.start()
        self.addCleanup(f.stop)

    def test_magivo_escapes_queries_and_checks_hash(self):
        self.fetch.return_value = (f'<form class="search" action="/"></form>'
            f'<article class="resource-row"><a class="resource-title" href="/resource/{BTIH}">'
            f'A &amp; B.iso</a><div class="row-meta"><span>2.0 GB</span></div>'
            f'<button data-copy="{MAGNET}&amp;ws=https://bad.example/"></button></article>'
            f'<article class="resource-row"><a class="resource-title" href="/resource/{"0"*40}">'
            f'Invalid</a><button data-copy="{MAGNET}"></button></article><a rel="next">2</a>').encode()
        result = sites.search('magivo', '春 & page=99', 2)
        q = parse_qs(urlsplit(self.fetch.call_args.args[0]).query)
        self.assertEqual((q['q'], q['page']), (['春 & page=99'], ['2']))
        self.assertTrue(result.more)
        [r] = result
        self.assertEqual((r['title'], r['size'], r['kind']), ('A & B.iso', 2 << 30, 'software'))
        self.assertNotIn('bad.example', r['magnet'])

    def test_kitty_metadata_size_is_not_content_size(self):
        self.fetch.return_value = (f'<table id="archiveResult"><tr><td class="name">file.iso</td>'
            f'<td class="size">54 kb</td><td class="date">2024-02-29</td>'
            f'<a href="/information/{BTIH.upper()}">details</a><a href="{MAGNET}">link</a></tr>'
            '</table><a href="3">3</a>').encode()
        result = sites.search('kitty', 'a/b', 2)
        self.assertTrue(self.fetch.call_args.args[0].endswith('/search/a%2Fb/2'))
        self.assertTrue(result.more)
        [r] = result
        self.assertEqual((r['size'], r['description']), (0, '2024-02-29'))
        self.assertTrue(r['page'].endswith('/information/' + BTIH.upper()))
        self.fetch.return_value = b'<html>blocked</html>'
        with self.assertRaises(ValueError):
            sites.search('kitty', 'test')

    def test_garden_multiterm_and_api_status(self):
        self.fetch.return_value = json.dumps(dict(
            status='OK', pagination={'complete': True},
            resources=[dict(title='示例', type='动画', magnet=MAGNET, size=320,
                            createdAt='2026-03-12T03:12:00Z', href='https://example.org/'),
                       dict(title='bad', magnet='magnet:?xt=invalid')]))
        result = sites.search('garden', '字幕 1080P', 2)
        q = parse_qs(urlsplit(self.fetch.call_args.args[0]).query)
        self.assertEqual((q['search'], q['page']), (['字幕', '1080P'], ['2']))
        self.assertFalse(result.more)
        [r] = result
        self.assertEqual((r['size'], r['kind'], r['page'], r['description']),
                         (320, 'video', '', '动画 · 2026-03-12'))
        self.fetch.return_value = '{"status":"FAILED"}'
        with self.assertRaises(ValueError):
            sites.search('garden', 'example')

    def test_moe_seeders(self):
        self.fetch.return_value = json.dumps(dict(
            success=True, page_count=4,
            torrents=[dict(title='示例', _id='a'*24, magnet=MAGNET, size='1.5 GB',
                           seeders=5, category_tag={'locale': {'zh_cn': '漫画'}})]))
        result = sites.search('moe', '示例', 3)
        q = parse_qs(urlsplit(self.fetch.call_args.args[0]).query)
        self.assertEqual((q['limit'], q['p']), (['40'], ['3']))
        self.assertTrue(result.more)
        [r] = result
        self.assertEqual((r['kind'], r['size'], r['seeds']), ('book', 3 << 29, 5))

    def test_dmhy_window_pagination_and_base32(self):
        m = 'magnet:?xt=urn:btih:' + base64.b32encode(bytes.fromhex(BTIH)).decode()
        self.fetch.return_value = feed(*(
            item(m, 'http://share.dmhy.org/topics/view/1.html', '<category>動畫</category>') for i in range(41)))
        first = sites.search('dmhy', '测试')
        self.assertEqual((len(first), first.more), (40, True))
        second = sites.search('dmhy', '测试', 2)
        self.assertEqual(self.fetch.call_count, 1)
        self.assertFalse(second.more)
        [r] = second
        self.assertEqual((r['size'], r['kind']), (0, 'video'))
        self.assertTrue(r['magnet'].startswith(MAGNET))
        self.assertTrue(r['page'].startswith('https://'))
        self.fetch.return_value = feed()
        self.assertEqual(sites.search('dmhy', '测试'), [])
        self.assertEqual(sites.search('dmhy', '测试', 2), [])
        self.assertEqual(self.fetch.call_count, 2)
        self.fetch.return_value = feed(item(MAGNET, 'https://other.invalid/'))
        [r] = sites.search('acgnx', '测试')
        self.assertEqual(r['page'], '')

    def test_mikan_anibt_acgrip_restrict_enclosures(self):
        for key, path in [('mikan', 'Download/20260405/' + BTIH + '.torrent'),
                          ('anibt', 'api/torrent/rel_a_001.torrent'), ('acgrip', 't/101.torrent')]:
            target = sites.DETAILS[key][0] + path
            self.fetch.return_value = feed(item('https://other.invalid/' + path),
                item(target, extra='<m:torrent><m:contentLength>321</m:contentLength></m:torrent>'))
            [r] = sites.search(key, '样例')
            self.assertEqual((r['uri'], r['size']), (target, 321))
            self.assertEqual(bool(r['magnet']), key == 'mikan')
        self.fetch.return_value = feed(*(item(target) for i in range(30)))
        self.assertTrue(sites.search('acgrip', '样例', 2).more)
        self.assertIn('?page=2&term=', self.fetch.call_args.args[0])

    def test_network_feed_hash_cross_check_and_xml_rejection(self):
        for key in ('miobt', 'comicat', 'kisssub'):
            page = sites.DETAILS[key][0] + 'show-' + BTIH + '.html'
            self.fetch.return_value = feed(item('http://unused/?hash=' + BTIH, page),
                                           item('http://unused/?hash=' + 'a'*40, page))
            [r] = sites.search(key, '公开')
            self.assertTrue(r['uri'].startswith(MAGNET))
            self.assertNotIn('unused', str(r))
        self.fetch.return_value = b'<!DOCTYPE rss><rss><channel/></rss>'
        with self.assertRaises(ValueError):
            sites.search('acgnx', 'test')


if __name__ == '__main__':
    unittest.main()

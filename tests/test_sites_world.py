"""Offline fixtures for international public indexes; no live network in tests."""
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import catalog
import sources_world as sites

H = '12' * 20
H2 = '34' * 20


class WorldSites(unittest.TestCase):
    def setUp(self):
        sites._continuations.clear()
        self.addCleanup(sites._continuations.clear)
        stub = patch.object(catalog, '_fetch')
        self.fetch = stub.start()
        self.addCleanup(stub.stop)

    def load(self, source, data, page=1, query='桌面 & Linux'):
        if not isinstance(data, str):
            data = json.dumps(data)
        self.fetch.return_value = data.encode()
        rows = sites.search(source, query, page)
        self.assertLessEqual(len(rows), 40)
        self.assertIsInstance(rows.more, bool)
        for row in rows:
            self.assertTrue(catalog._is_magnet(row['magnet']))
            self.assertEqual(row['source'], sites.SOURCES[source])
            self.assertTrue(row['page'].startswith(sites.DETAILS[source][0]) or not row['page'])
        return rows

    def params(self):
        return parse_qs(urlsplit(self.fetch.call_args.args[0]).query, keep_blank_values=True)

    def test_inventory_and_blank_terms(self):
        self.assertEqual(set(sites.SOURCES), set(sites.DETAILS))
        for source in sites.SOURCES:
            self.assertTrue(sites.DETAILS[source][0].startswith('https://'))
            self.assertEqual(sites.search(source, ' '), [])
        self.fetch.assert_not_called()

    def test_knaben_keeps_cold_results_and_skips_unsafe_magnet_fields(self):
        normal = dict(title='Linux', bytes=333, liveSeeders=0, seeders=99, categoryId=[4000000],
                      category='PC / Unix', tracker='A', hash=H,
                      details='https://example.invalid/', magnetUrl='magnet:?xt=urn:btih:'+H+'&xs=file:///bad')
        rows = self.load('knaben', dict(total={'value': 81}, hits=[
            normal, dict(normal, categoryId=[5000000]), dict(normal, hash='invalid'),
            dict(normal, title='XXX'), dict(normal, tracker='sukebei')]), 2)
        [item] = rows
        self.assertTrue(rows.more)
        self.assertEqual((item['kind'], item['size'], item['seeds']), ('software', 333, 0))
        self.assertNotIn('xs=', item['magnet'])
        params = self.params()
        self.assertEqual(params['q'], ['桌面 & Linux'])
        self.assertEqual(params['f'], ['40'])
        self.assertIn('dead', params)
        self.assertFalse({'xxx', 'unsafe'}.intersection(params))
        [anime] = self.load('knaben', dict(hits=[dict(normal, title='Demo', categoryId=[6000000],
                                                      category='Anime')]))
        self.assertEqual(anime['kind'], 'video')

    def test_csv_uses_response_cursor(self):
        rows = self.load('torrentscsv', {'next': 321, 'torrents': [
            dict(name=f'Data {i}.pdf', infohash=f'{i:040x}', size_bytes=17) for i in range(1, 26)]})
        self.assertTrue(rows.more)
        self.assertEqual(rows[0]['kind'], 'book')
        self.assertEqual(self.load('torrentscsv', {'next': None, 'torrents': []}, 2), [])
        self.assertEqual(self.params()['after'], ['321'])
        with self.assertRaises(ValueError):
            self.load('torrentscsv', {}, 2, 'different term')

    def test_apibay_pages_and_zero_hash(self):
        valid = [dict(id=i, name=f'Test {i}', info_hash=f'{i:040x}', category='601')
                 for i in range(1, 44)]
        first = self.load('apibay', valid + [dict(id=0, name='No results', info_hash='0'*40),
                                            dict(valid[0], category=501), dict(valid[0], info_hash='0'*40)])
        self.assertTrue(first.more)
        last = self.load('apibay', [], 2)
        self.assertEqual([len(first), len(last)], [40, 3])
        self.assertFalse(last.more)
        self.assertEqual(last[0]['kind'], 'book')
        self.fetch.assert_called_once()

    def test_nyaa_uses_known_site_ids_only(self):
        data = f"""<rss xmlns:n="https://nyaa.si/xmlns/nyaa"><channel><item>
            <title>Linux</title><guid>https://nyaa.si/view/12</guid><link>file:///temp</link>
            <n:seeders>1</n:seeders><n:categoryId>6_1</n:categoryId>
            <n:infoHash>{H}</n:infoHash><n:size>1.5 MiB</n:size></item></channel></rss>"""
        [row] = self.load('nyaa', data)
        self.assertEqual(row['uri'], 'https://nyaa.si/download/12.torrent')
        self.assertEqual((row['kind'], row['size'], row['seeds']), ('software', 1572864, 1))
        [row] = self.load('nyaa', data.replace('https://nyaa.si/view/12', 'https://other.invalid/view/12'))
        self.assertEqual((row['uri'], row['page']), (row['magnet'], ''))
        with self.assertRaises(ValueError):
            self.load('nyaa', '<!DOCTYPE rss>' + data)

    def test_torrent_downloads_trailing_html(self):
        feed = f"""<rss><channel><item><title>Sample</title><category>Software</category>
            <info_hash>{H}</info_hash><link>/torrent/123/Sample</link><size>42</size>
            <seeders>4</seeders></item></channel></rss><script>discard</script>"""
        [row] = self.load('torrentdownloads', feed)
        self.assertEqual((row['size'], row['kind'], row['seeds']), (42, 'software', 4))
        self.assertNotIn('script', str(list(row.values())))

    def test_btdig_nested_highlights_and_small_page(self):
        data = f"""<div class="one_result"><div class="torrent_name">
        <a href="https://btdig.com/{H}/test"><b>Title</b> Demo.mkv</a></div>
        <span class="torrent_size">1.5&nbsp;GB</span>
        <a href="magnet:?xt=urn:btih:{H}&amp;tr=http://localhost/">Magnet</a></div>
        <a href="/search?q=s&amp;p=1">Next</a>"""
        rows = self.load('btdig', data)
        [row] = rows
        self.assertTrue(rows.more)
        self.assertEqual((row['title'], row['size'], row['seeds']), ('Title Demo.mkv', 1610612736, None))
        self.assertNotIn('localhost', row['uri'])
        with self.assertRaises(ValueError):
            self.load('btdig', '<html>error</html>')

    def test_rutor_rows_do_not_share_fields(self):
        html = f"""<div id="index"><table><tr class="gai"><td>
           <a href="magnet:?xt=urn:btih:{H}&amp;tr=http://retracker.local">Magnet</a>
           <a href="/torrent/123/sample">Demo</a></td><td align="right">4&nbsp;MB</td>
           <td><span class="green"><img alt="seed"/>&nbsp;3</span></td></tr>
           <tr class="tum"><td><a href="/torrent/10/gap">Missing hash</a></td></tr></table></div>"""
        [row] = self.load('rutor', html)
        self.assertEqual((row['size'], row['seeds']), (4194304, 3))
        self.assertNotIn('retracker', row['uri'])

    def test_lime_uses_infohash_only(self):
        html = f"""<table><tr><td><div class="tt-name">
         <a href="http://itorrents.net/torrent/{H}.torrent?title=Sample"></a>
         <a href="/Some Text-torrent-123.html">Sample</a></div></td>
         <td class="tdnormal">3 days ago - in Software</td><td class="tdnormal">1 MB</td>
         <td class="tdseed">1,123</td></tr></table><a href="/search/all/ubuntu//2/" id="next">Next</a>"""
        rows = self.load('lime', html)
        [row] = rows
        self.assertEqual((row['seeds'], row['size']), (1123, 1048576))
        self.assertTrue(rows.more)
        self.assertIn('%20', row['page'])
        self.assertNotIn('itorrents', row['uri'])

    def test_anime_tosho_and_yts_versions(self):
        valid = dict(id=12, torrent_name='Demo', info_hash=H, total_size=123)
        [row] = self.load('animetosho', [valid, dict(valid, nyaa_subdom='sukebei')], page=3)
        self.assertEqual(self.params()['page'], ['3'])
        self.assertEqual((row['kind'], row['size']), ('video', 123))
        choices = [dict(hash=H, quality='720p', seeds=2), dict(hash=H2, quality='1080p', seeds=6)]
        movie = dict(title='Test', url='https://other.invalid/', torrents=choices)
        rows = self.load('yts', dict(data=dict(movie_count=2, movies=[movie, dict(movie, genres=['Adult'])])))
        self.assertEqual([row['seeds'] for row in rows], [6, 2])
        self.assertIn('1080p', rows[0]['title'])
        self.assertFalse(rows[0]['page'])


if __name__ == '__main__':
    unittest.main()

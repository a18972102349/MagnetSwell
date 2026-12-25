"""Offline checks for added indexes, feed formats, source controls and DPAPI."""
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs,urlsplit
base=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(base/'app'))
import catalog as c
import sources_library as library
import sources_registry as sites
import server

digest='a'*40
magnet='magnet:?xt=urn:btih:'+digest
item={'name':'中文演示','info_hash':digest,'size_bytes':1890,'seeders':2}
endpoint={'id':'new_0','name':'社区目录','url':'https://example.org/index?q={q}&page={page}&pass=testSecret','type':'json'}

class LibraryTests(unittest.TestCase):
    def setUp(self):
        c._cache.clear()
        self.addCleanup(c._cache.clear)

    def test_multilingual_opds(self):
        body=b'''<feed xmlns="urn:atom"><totalResults>45</totalResults>
        <entry><title>Wiki</title><summary>offline</summary>
        <link type="application/x-zim" length="128" href="https://lb.download.kiwix.org/zim/wiki/zh.zim"/></entry>
        <entry><title>Foreign link</title><link type="application/x-zim" href="https://example.org/zim/x.zim"/></entry></feed>'''
        with patch.object(c,'_fetch',return_value=body) as fetch:
            ans=c.quick_search('中文维基百科','kiwix')
            row,=ans['items']
            self.assertTrue(row['uri'].endswith('/zh.zim.torrent'))
            self.assertTrue(ans['more'])
            self.assertEqual(row['size'],128)
            self.assertTrue(c.quick_search('中文维基百科','kiwix')['cached'])
            self.assertEqual(fetch.call_count,1)
            self.assertEqual(parse_qs(urlsplit(fetch.call_args.args[0]).query)['lang'],['zho'])

    def test_linuxtracker(self):
        data=f'''<input id="torrent-search"><tr><td><a href="/torrents/{digest}/">Test &amp; OS</a></td>
        <td class="numeric muted-cell">1.5 GB</td><td class="numeric seeds stat-stack"><strong>0</strong></td></tr>
        <a href="?q=os&page=2">Next</a>'''
        with patch.object(c,'_fetch',return_value=data.encode()):
            ans=c.quick_search('OS','linuxtracker')
            row,=ans['items']
            self.assertEqual((row['seeds'],row['size'],row['title']),(0,3<<29,'Test & OS'))
            self.assertTrue(row['magnet'].startswith(magnet))
            self.assertTrue(ans['more'])

    def test_feed_forms(self):
        config=dict(endpoint,url='https://example.org/feed',type='rss')
        data=f'''<rss><channel><item><title>Apple</title><link>https://other.org</link></item>
          <item><title>Apple II</title><enclosure length="4096" type="application/x-bittorrent" url="https://example.org/t?id=1"/></item>
          <item><title>test</title><link>{magnet}</link></item></channel></rss>'''
        atom=f'''<feed xmlns="urn:atom"><entry><title>Apple</title><link href="{magnet}"/></entry></feed>'''
        with patch.object(c,'_fetch',side_effect=[data.encode(),atom.encode(),b'<!DOCTYPE rss><rss/>']) as fetch:
            row,=library.user_search('Apple',config)
            self.assertEqual(row['size'],4096)
            self.assertEqual(fetch.call_args.args[0],config['url'])
            row,=library.user_search('apple',config)
            self.assertEqual(row['uri'],magnet)
            with self.assertRaises(ValueError):
                library.user_search('apple',config)

    def test_json_paging_and_no_secrets_on_error(self):
        with patch.object(c,'_fetch',side_effect=[json.dumps(dict(data={'items':[item]})),OSError('testSecret')]) as fetch:
            result=c.quick_search('a&b 中文','custom',endpoint,page=3)
            args=parse_qs(urlsplit(fetch.call_args.args[0]).query)
            self.assertEqual(args['q'],['a&b 中文'])
            self.assertEqual(args['page'],['3'])
            self.assertEqual(result['items'][0]['dedupeKey'],'urn:btih:'+digest)
            self.assertEqual(result['items'][0]['source'],endpoint['name'])
            self.assertTrue(result['more'])
            error=c.quick_search('other','custom',endpoint)
            self.assertTrue(error['warnings'])
            self.assertNotIn('testSecret',repr(error)+repr(c._cache))

    def test_inventory(self):
        labels=[row for row in sites.listing({}) if not row.get('external')]
        self.assertEqual(len(labels),sum(len(m.SOURCES) for m in sites.MODULES)+len(sites.CORE))
        self.assertEqual(len(labels),len(set(s['id'] for s in labels)))
        for s in labels:
            self.assertRegex(s['id'],r'^[a-z0-9_-]+$')
            self.assertTrue(c._web(s['home']))
            self.assertIn(s['group'],sites.GROUPS)
        self.assertTrue({'zh','world','domestic','open'}<={s['group'] for s in labels if s['enabled']})

    def test_validation(self):
        for bad in [{'url':'file:///x'},{'url':'https://{q}.example.org/feed'},{'url':'https://a:b@example.org/'},
                    {'name':''},{'name':'Internet Archive'},{'type':'torznab'},{'id':'user_1'},{'type':'unknown'}]:
            with self.assertRaises(ValueError):
                sites.validate(dict(entries=[dict(endpoint,**bad)]),{},server.protect)

    def test_mismatched_torrent_rejected(self):
        raw=(base/'fixture'/'orbit.torrent').read_bytes()
        p=server.parse_source(data=raw)
        with patch.object(server,'get_params',return_value=p):
            with self.assertRaisesRegex(ValueError,'哈希不一致'):
                server.download_params('https://example.org/x.torrent',magnet)
            self.assertIs(server.download_params('https://example.org/x.torrent',server.magnet_for(p)),p)

    def test_all_honors_preferences(self):
        with tempfile.TemporaryDirectory(dir=base/'tests') as root:
            app=server.App(root,True)
            try:
                switches={row['id']:False for row in sites.listing({})}
                switches['kiwix']=True
                app.handle('sources',dict(switches=switches,entries=[]))
                with patch.object(c,'_fetch',return_value=b'<feed xmlns="urn:atom"/>') as fetch:
                    result=app.handle('search',dict(query='Sintel',source='all'))
                    self.assertEqual(len(result['items']),1)
                    self.assertEqual(fetch.call_count,1)
                    self.assertIn('kiwix.org',fetch.call_args.args[0])
            finally:
                app.engine.close()

    def test_preferences_and_isolation(self):
        with tempfile.TemporaryDirectory(dir=base/'tests') as root:
            app=server.App(root,True)
            try:
                extra={'id':'new_2','name':'second','url':'https://example.org/api','type':'torznab','key':'dummy-service-key'}
                out=app.handle('sources',{'entries':[endpoint,extra],'switches':{'kiwix':False}})
                first,second=[s for s in out['sites'] if s.get('format')]
                self.assertNotIn('testSecret',str(out)+app.cfg_path.read_text('utf8'))
                self.assertNotIn('dummy-service-key',str(out)+app.cfg_path.read_text('utf8'))
                with self.assertRaises(ValueError):
                    app.handle('search-one',{'query':'x','source':'kiwix'})
                with patch.object(c,'_fetch',return_value=json.dumps([item])):
                    row,=app.handle('search-one',{'query':'x','source':first['id']})['items']
                    self.assertEqual(row['title'],item['name'])
                with patch.object(c,'_fetch',return_value=b'<rss><channel/></rss>') as req:
                    app.handle('search-one',{'query':'x','source':second['id']})
                    self.assertIn('apikey=dummy-service-key',req.call_args.args[0])
            finally:
                app.engine.close()
            app=server.App(root,True)
            try:
                self.assertEqual(out['sites'],app.public()['sites'])
                app.handle('sources',{'entries':[dict(extra,id=second['id'],url='https://changed.invalid',key='another')]})
                self.assertEqual(sites.resolve(app.cfg,second['id'],server.protect)['url'],extra['url'])
                with self.assertRaises(ValueError):
                    app.handle('search-one',{'query':'x','source':first['id']})
            finally:
                app.engine.close()

if __name__=='__main__':
    unittest.main()

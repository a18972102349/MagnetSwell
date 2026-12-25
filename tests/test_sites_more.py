"""Synthetic, offline responses for the additional Chinese general indexes."""
from pathlib import Path
import sys
import unittest
import json
from urllib.parse import urlsplit, parse_qs
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'app'))
import catalog
import sources_more as more

HASH = '6c'*20
MAGNET = 'magnet:?xt=urn:btih:'+HASH


class GeneralTests(unittest.TestCase):
    def setUp(self):
        more._listings.clear()
        self.addCleanup(more._listings.clear)

    def test_dht_info_sort_and_paging(self):
        rows = [dict(info_hash=HASH,name='试用 Linux.iso',length=2048,file_count=2,announce_peer_count=8835),
                dict(info_hash='0'*40,name='bad'),dict(info_hash='x',name='bad'),dict(info_hash=HASH,name='18禁')]
        with patch.object(catalog,'_fetch',return_value=json.dumps(dict(results=rows,total=63))) as f:
            result = more.search('cilimo','ubuntu&size=1 中文',page=2)
            self.assertEqual(parse_qs(urlsplit(f.call_args.args[0]).query),
                             {'q':['ubuntu&size=1 中文'],'page':['1'],'size':['40']})
            row, = result
            self.assertIsNone(row['seeds'])
            self.assertEqual(row['size'],2048)
            self.assertEqual(row['kind'],'software')
            self.assertIn('2 个文件',row['description'])
            self.assertTrue(row['uri'].startswith(MAGNET))
            self.assertFalse(result.more)

    def test_ciligege_hash_matching(self):
        text=f'''<div class="search-total"></div>
        <div class="bt-card"><a href="/magnet/{HASH}" class="bt-title">Ubuntu &amp; Linux</a><span>大小:2.5GB</span></div>
        <div class="bt-card"><a href="/magnet/{'b'*40}" class="bt-title">Other</a></div>
        <a href="/search/q/2" rel="next">下一页</a>
        <script type="application/json">["{MAGNET}&ws=https://elsewhere.invalid/"]</script>'''
        with patch.object(catalog,'_fetch',return_value=text.encode()) as f:
            result=more.search('ciligege','软件/A')
            self.assertTrue(f.call_args.args[0].endswith('%2FA/1'))
            row,=result
            self.assertEqual(row['size'], int(2.5*1024**3))
            self.assertEqual(row['title'],'Ubuntu & Linux')
            self.assertTrue(result.more)
            self.assertNotIn('elsewhere',row['uri'])

    def test_wuji_bounded_batches_and_crosscheck(self):
        data = '<p>6 个结果</p>'+''.join(
            f'<tr><td><a href="/!b{i}"><mark>Linux</mark> {i}</a></td><td class="result-meta"><div>3MB</div></td></tr>'
            for i in range(6))
        data+='<tr><a href="//unknown.invalid/">bad</a></tr>'
        def fetch(address,limit):
            self.assertTrue(address.startswith('https://xcili.net/'))
            if 'search?' in address:
                return data.encode()
            target = MAGNET if not address.endswith('b2') else 'magnet:?xt=urn:btih:'+'5'*40
            return f'<input id="input-magnet" value="{target}&amp;xl=372"><a href="{MAGNET}">'.encode()
        with patch.object(catalog,'_fetch',side_effect=fetch) as f:
            first = more.search('wuji','Linux')
            self.assertTrue(first.more)
            self.assertEqual(f.call_count,5)
            self.assertEqual([r['title'] for r in first],['Linux 0','Linux 1','Linux 3'])
            self.assertEqual(first[0]['size'],372)
            second = more.search('wuji','Linux',2)
            self.assertFalse(second.more)
            self.assertEqual(len(second),2)
            self.assertEqual(f.call_count,7)

    def test_sobt_excludes_hidden(self):
        text='<div class="search-statu"></div>'+''.join(
            f'<div class="search-item"><a href="/doc/{i}.html"><em>Ubuntu</em> {i}</a>文件大小：<b >3.5 MB</b></div>'
            for i in range(2))
        def fetch(address,limit):
            if '/q/' in address:
                return text.encode()
            value=MAGNET if address.endswith('0.html') else '链接已屏蔽'
            return f'<input id="m_link" value="{value}"><a href="{MAGNET}">'.encode()
        with patch.object(catalog,'_fetch',side_effect=fetch):
            row,=more.search('sobt','ubuntu')
            self.assertEqual(row['title'],'Ubuntu 0')
            self.assertEqual(row['size'],int(3.5*1024**2))

    def test_empty_and_malformed(self):
        with patch.object(catalog,'_fetch',return_value=b'{"total":0,"results":null}'):
            self.assertEqual(more.search('cilimo','demo'),[])
        with patch.object(catalog,'_fetch',return_value=b'<title>Unexpected</title>'):
            for k in more.SOURCES:
                with self.assertRaises(ValueError):
                    more.search(k,'demo')
        with patch.object(catalog,'_fetch',side_effect=AssertionError):
            for k in more.SOURCES:
                self.assertFalse(more.search(k,'..'))

if __name__=='__main__':
    unittest.main()

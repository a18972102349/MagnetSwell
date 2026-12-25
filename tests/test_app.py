"""App-level offline checks, without making any public network connections."""
from pathlib import Path
import sys
import unittest
import tempfile
import json
from urllib.parse import urlsplit,parse_qs
from unittest.mock import patch

base=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(base/'app'))
import server, catalog, engine

class AppTests(unittest.TestCase):
    def test_pages(self):
        response={'response':{'docs':[dict(identifier='test%d'%i,title='result') for i in range(40)]}}
        with patch.object(catalog,'_fetch',return_value=json.dumps(response)) as call:
            data=catalog.search('result','archive',page=2)
        self.assertTrue(data['more'])
        self.assertEqual(len(data['items']),40)
        self.assertEqual(parse_qs(urlsplit(call.call_args.args[0]).query)['page'],['2'])
    def test_known_web_seed_and_metadata(self):
        record=catalog.search('Ubuntu','builtin')['items'][0]
        with patch.object(server,'get_params',return_value=engine.parse_source(record['magnet'].split('&')[0])):
            p=server.download_params(record['uri'],record['magnet'])
        self.assertTrue(p.url_seeds[0].endswith('.iso'))
        self.assertIn('&ws=',engine.magnet_for(p))
    def test_byte_ranges(self):
        for header,expected in [('',(0,9)),('bytes=2-5',(2,5)),('bytes=7-',(7,9)),
                                ('bytes=-7',(3,9)),('bytes=8-23',(8,9))]:
            self.assertEqual(server.range_spec(header,10),expected)
        for header in ('bytes=10-','bytes=-','bytes=0-2,4-6','bytes=4-1','bytes=-0'):
            with self.assertRaises(ValueError):
                server.range_spec(header,10)
    def test_no_automatic_metadata_url(self):
        with patch.object(server,'urlopen') as opener:
            server.download_params('magnet:?xt=urn:btih:'+'8'*40+'&xs=https://example.org/fake.torrent','')
            opener.assert_not_called()
    def test_settings(self):
        with tempfile.TemporaryDirectory(dir=base/'tests') as temp:
            app=server.App(Path(temp),True)
            try:
                self.assertRaises(ValueError,app.settings,{'connections':0})
                self.assertRaises(ValueError,app.settings,{'folder':'relative'})
                self.assertRaises(ValueError,app.settings,{'url':'file:///foo'})
                self.assertRaises(ValueError,app.settings,{'url':'http://localhost/api?apikey=test'})
                app.settings({'url':'http://127.0.0.1:8888/api','key':'dummy','token':'dummy'})
                self.assertNotIn('dummy',app.cfg_path.read_text('utf-8'))
                self.assertTrue(app.public()['config']['key'])
                app.settings({'url':'http://127.0.0.1:7777/api'})
                self.assertFalse(app.public()['config']['key'])
                self.assertTrue(app.public()['config']['token'])
            finally: app.engine.close()

if __name__=='__main__':
    unittest.main()

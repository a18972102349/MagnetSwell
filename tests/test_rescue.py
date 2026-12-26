"""Download recovery regression tests. No access to public swarms or real profiles."""
import base64, hashlib, sys, tempfile, threading, time, unittest
from pathlib import Path
from unittest.mock import patch, Mock
from urllib.parse import quote
root=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(root/'app'))
import engine, rescue, server
lt=engine.lt

def example(private=False):
    info={b'name':b'test.iso',b'length':1500,b'piece length':16384,
          b'pieces':hashlib.sha1(b'a'*1500).digest()}
    if private:
        info[b'private']=1
    raw=lt.bencode({b'info':info,b'announce':b'http://127.0.0.1:1/a',
                    b'url-list':b'http://127.0.0.1:1/other.iso'})
    return raw,hashlib.sha1(lt.bencode(info)).hexdigest()

class Recovery(unittest.TestCase):
    def test_builtin_magnet_add_does_not_block_on_origin(self):
        self.assertEqual(len(rescue.PUBLISHERS),7)
        for digest,row in rescue.PUBLISHERS.items():
            with patch.object(server,'urlopen',side_effect=TimeoutError) as fetch:
                p=server.download_params(digest,'',preview=False)
                fetch.assert_not_called()
                self.assertIn(digest,engine.hashes(p.info_hashes))
                self.assertTrue(p.trackers)
                alt=server.download_params(row['uri'],'')
                self.assertIn(digest,engine.hashes(alt.info_hashes))
                self.assertRaises(ValueError,server.download_params,row['uri']+'?x=1','')

    def test_publisher_refuses_unrelated_metadata(self):
        raw,digest=example()
        known=next(iter(rescue.PUBLISHERS))
        with patch.object(rescue,'build_opener') as build:
            response=build.return_value.open.return_value.__enter__.return_value
            response.status=200
            response.read.return_value=raw
            self.assertRaises(ValueError,rescue.fetch_publisher,[known])
            self.assertRaises(ValueError,rescue.fetch_publisher,[digest])
            self.assertEqual(build.call_count,1)

    def test_official_fetch_is_separate_from_cache_consent(self):
        digest=next(iter(rescue.PUBLISHERS))
        e=Mock(isolated=True,lock=threading.RLock(),cfg={'extra':True})
        request=rescue.MetadataLookup(e)
        e.isolated=False;e.end.is_set.return_value=False
        j={'publicMagnet':False,'paused':False,'done':False}
        e.jobs={digest:j};e.ready=set();e.private=set();e.errors={}
        h=Mock()
        h.status.return_value=Mock(paused=False,has_metadata=False)
        h.status.return_value.errc.value.return_value=0
        h.info_hashes.return_value=engine.parse_source(digest).info_hashes
        e.handles={digest:h}
        for allow in (False,True):
            j['publicMagnet']=allow
            rec=dict(job=j,attempt=1,pending=True,origin=True)
            request.running=1
            with patch.object(rescue,'fetch_publisher',side_effect=TimeoutError) as primary,patch.object(rescue,'fetch_checked') as cache:
                request._lookup(digest,rec,[digest])
                primary.assert_called_once_with([digest])
                self.assertEqual(cache.call_count,int(allow))
                self.assertEqual(e.add.call_count,int(allow))
            self.assertEqual(request.running,0)
        def stop(_):
            j['paused']=True
            raise TimeoutError
        rec=dict(job=j,attempt=1,pending=True,origin=True)
        request.entries[digest]=rec
        request.running=1
        with patch.object(rescue,'fetch_publisher',side_effect=stop),patch.object(rescue,'fetch_checked') as cache:
            request._lookup(digest,rec,[digest])
            cache.assert_not_called()
        self.assertFalse(request.entries)

    def test_input(self):
        raw,digest=example()
        link='magnet:?xt=urn:btih:'+digest
        case=['磁力链接： '+link+'。',link.replace(':?', '://?'),link.upper(),
              link[11:],digest,base64.b32encode(bytes.fromhex(digest)).decode().lower(),
              quote(link,safe=''),link.replace('urn:btih:','URN%3ABTIH%3A'),
              '“\u200b'+link+'”','thunder://'+base64.b64encode(('AA'+link+'ZZ').encode()).decode()]
        for v in case:
            self.assertEqual([digest],engine.hashes(server.get_params(v).info_hashes),v)
        p=server.get_params(link+'&amp;TR=https%3A%2F%2Fexample.org%2Fa&amp;x.pe=127.0.0.1%3A6881')
        self.assertEqual(p.peers,[('127.0.0.1',6881)])
        self.assertEqual(p.trackers,['https://example.org/a'])
        self.assertEqual(engine.hashes(server.get_params('b'*64).info_hashes),['b'*64])
        self.assertRaises(ValueError,server.get_params,'thunder://not-a-magnet')
        self.assertRaises(ValueError,server.get_params,'bad uri')
    def test_untrusted(self):
        raw,digest=example()
        p=rescue.checked(raw,[digest])
        self.assertEqual((p.trackers,p.url_seeds,p.peers),([],[],[]))
        self.assertEqual(p.ti.name(),'test.iso')
        self.assertRaises(ValueError,rescue.checked,raw,['a'*40])
        self.assertRaises(ValueError,rescue.checked,raw,[digest,'0'*64])
        self.assertRaises(ValueError,rescue.checked,b'<html></html>',[digest])
        self.assertRaises(ValueError,rescue.checked,b'x'*(12*1024*1024+1),[digest])
        raw,digest=example(True)
        self.assertRaises(ValueError,rescue.checked,raw,[digest])
        self.assertRaises(ValueError,rescue.fetch_checked,['a'*64])
    def test_webseed(self):
        raw,digest=example()
        p=engine.parse_source(data=raw)
        for url in ['https://releases.ubuntu.com.evil.example/test.iso.torrent',
                    'https://releases.ubuntu.com/test.iso.torrent?secret=1',
                    'https://releases.ubuntu.com/different.iso.torrent']:
            rescue.official_mirror(url,p)
            self.assertEqual(len(p.url_seeds),1)
        url='https://releases.ubuntu.com/24.04/test.iso.torrent'
        rescue.official_mirror(url,p)
        self.assertIn(url[:-8],p.url_seeds)
        fallback='magnet:?xt=urn:btih:'+digest+'&tr=https%3A%2F%2Fexample.org%2Fa'
        with patch.object(server,'get_params',return_value=p):
            self.assertIn('https://example.org/a',server.download_params(url,fallback).trackers)
            self.assertRaises(ValueError,server.download_params,url,fallback.replace(digest,'c'*40))
    def test_permissions_and_race(self):
        raw,digest=example()
        with tempfile.TemporaryDirectory(dir=root/'tests') as tmp:
            app=server.App(tmp,True)
            e=app.engine
            try:
                k=app.handle('add',{'uri':digest,'publicMagnet':'false'})['id']
                j=e.jobs[k]
                self.assertFalse(j['publicMagnet'])
                with patch.object(e,'isolated',False):
                    self.assertFalse(app.lookup._eligible(k,j))
                app.handle('act',dict(id=k,op='boost'))
                self.assertTrue(j['publicMagnet'])
                self.assertFalse(app.lookup._eligible(k,j))
                with patch.object(e,'isolated',False), patch.dict(e.cfg,extra=False):
                    self.assertFalse(app.lookup._eligible(k,j))
                # Simulate completion of an in-flight fetch while paused or removed.
                rec={'job':j,'attempt':1,'pending':True}
                app.handle('act',dict(id=k,op='pause'))
                app.lookup.running=1
                with patch.object(e,'isolated',False), patch.object(rescue,'fetch_checked',return_value=rescue.checked(raw,[digest])):
                    app.lookup._lookup(k,rec,[digest])
                self.assertFalse(e.handles[k].status().has_metadata)
                app.handle('act',dict(id=k,op='remove'))
                app.lookup.running=1
                with patch.object(e,'isolated',False), patch.object(rescue,'fetch_checked',return_value=rescue.checked(raw,[digest])):
                    app.lookup._lookup(k,rec,[digest])
                self.assertFalse(e.jobs)
                self.assertEqual(app.lookup.running,0)
            finally:
                e.close()

if __name__=='__main__':
    unittest.main()

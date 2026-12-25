"""Regression checks for the 1.1 preview, progress and upgrade flows."""
import json
import tempfile
import sys
import time
import unittest
from pathlib import Path
from unittest.mock import patch
base=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(base/'app'))
import server

class ReleaseTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory(dir=base/'tests')
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name)
        self.app=server.App(self.root,True)
        self.addCleanup(lambda: self.app.engine.close())
        self.binary=(base/'fixture'/'orbit.torrent').read_bytes()

    def call(self,op,data):
        return self.app.handle(op,data)

    def restart(self):
        self.app.engine.close()
        self.app=server.App(self.root,True)

    def test_legacy_settings_and_favorites(self):
        old={'down':480,'up':500,'extra':False,'connections':250,'url':'',
             'key':'','token':'','folder':str(self.root/'旧版下载目录')}
        self.app.cfg_path.write_text(json.dumps(old),encoding='utf-8')
        self.app.fav_path.write_text(server.protect(json.dumps([{'title':'old','uri':'magnet:?xt=test'}])),encoding='ascii')
        self.restart()
        current=self.app.public()
        self.assertEqual(current['favorites'][0]['title'],'old')
        for k,v in old.items():
            if k not in ('key','token'):
                self.assertEqual(current['config'][k],v)
        self.assertTrue(current['config']['autoRetry'])
        self.assertTrue(current['config']['remember'])

    def test_preview_before_network_and_commit(self):
        preview=self.call('prepare-file',self.binary)
        self.assertIsNone(self.app.engine.session)
        self.assertEqual(len(preview['files']),2)
        self.assertTrue(preview['files'][1]['media'])
        key=preview['draft']
        for indices in [[],[90],[-1],[True],['1']]:
            with self.assertRaises(ValueError):
                self.call('commit',dict(draft=key,selected=indices))
        self.assertFalse(self.app.engine.jobs)
        job=self.call('commit',dict(draft=key,selected=[0]))
        with self.assertRaises(ValueError):
            self.call('commit',dict(draft=key,selected=[0]))
        self.assertTrue(self.app.engine.jobs[job['id']]['partial'])
        self.assertEqual(self.app.engine.jobs[job['id']]['selectedSize'],61)
        self.restart()
        self.assertEqual(self.call('files',job)['files'][1]['priority'],0)
        self.call('act',dict(id=job['id'],op='select',link=[0,1]))
        self.assertFalse(self.call('files',job)['partial'])

    def test_draft_limit(self):
        first=self.call('prepare-file',self.binary)
        for _ in range(6):
            self.call('prepare-file',self.binary)
        self.assertLessEqual(len(self.app.drafts),5)
        self.assertNotIn(first['draft'],self.app.drafts)

    def test_saved_position_is_local_and_forgettable(self):
        job=self.call('upload',self.binary)
        k=job['id']
        def position(pos):
            self.call('position',dict(id=k,index=1,time=pos,duration=20))
        for invalid in (21,-1,float('nan')):
            with self.assertRaises(ValueError):
                position(invalid)
        position(7.3)
        self.restart()
        self.assertEqual(self.app.public()['positions'],{k+'/1':7.3})
        position(19)
        self.assertFalse(self.app.public()['positions'])
        position(6)
        self.call('config',dict(remember=False))
        self.assertFalse(self.app.progress_file.exists())
        position(8)
        self.assertFalse(self.app.public()['positions'])
        self.call('config',dict(remember=True))
        position(9)
        self.call('act',dict(id=k,op='remove'))
        self.assertFalse(self.app.public()['positions'])

    def test_progressive_search_no_external_calls(self):
        with patch.object(server.catalog,'_fetch',side_effect=AssertionError('unexpected remote request')):
            ans=self.call('search-one',dict(query='Sintel',source='builtin'))
            self.assertTrue(ans['items'][0]['dedupeKey'])
            self.assertFalse(ans['warnings'])

if __name__=='__main__':
    unittest.main()

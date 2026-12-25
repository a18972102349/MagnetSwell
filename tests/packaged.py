"""Exercise the actual packaged Win64 executable and a local seeder without a public swarm."""
import sys
import json
import subprocess
import re
import tempfile
import time
from http.client import HTTPConnection
from pathlib import Path
import libtorrent as lt

base=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(base/'fixture'))
import seed

exe=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else base/'dist/MagnetSwell.exe'
old=Path(sys.argv[2]).resolve() if len(sys.argv)>2 else None
sender=seed.loopback()
seed_params=lt.load_torrent_file(str(seed.TORRENT))
seed_params.upload_limit=320*1024
handle=seed.add(sender,seed_params,seed.MEDIA.parent)

def http(path,body=None,headers=None,expect=200,verb=None):
    client=HTTPConnection('127.0.0.1',port,timeout=28)
    try:
        client.request(verb or ('GET' if body is None else 'POST'),path,body,headers or {})
        response=client.getresponse()
        data=response.read()
        if response.status!=expect:
            raise AssertionError((response.status,path,data[:130]))
        return data
    finally:
        client.close()
def api(name,d=None):
    return json.loads(http('/api/'+name,json.dumps(d or {}),{'X-Session':secret}))

with tempfile.TemporaryDirectory(dir=base/'tests') as folder:
    root=Path(folder)
    def launch(binary=exe):
        global proc,port,secret
        proc=subprocess.Popen([str(binary),'--preview',str(root)],creationflags=subprocess.CREATE_NO_WINDOW)
        until=time.monotonic()+45
        while not (root/'port').exists():
            assert proc.poll() is None and time.monotonic()<until,'did not launch'
            time.sleep(.15)
        port=int((root/'port').read_text())
        secret=re.search('name="session" content="([^"]+)"',http('/').decode())[1]
        for target in ('/app.js','/style.css','/logo.svg','/licenses'):
            assert len(http(target))>180
        print('Boot and assets OK',flush=True)
    def shutdown():
        api('quit')
        proc.wait(15)
        assert proc.returncode==0 and not (root/'port').exists()
    try:
        launch(old or exe)
        http('/api/state','{}',expect=403)
        http('/api/state','{}',{'X-Session':secret,'Origin':'https://example.org'},403)
        http('/',headers={'Host':'example.org'},expect=403)
        assert not api('state')['tasks']
        item=api('search',{'query':'Sintel','source':'builtin'})['items'][0]
        assert item['stream'].startswith('https://')
        assert api('star',{'item':item})['favorites']==[item]
        config={'token':'dummy-key-test-only','key':'dummy-torznab-test-only','connections':302,'folder':str(root/'下载')}
        assert api('config',config)['config']['token'] is True
        assert 'dummy-' not in (root/'settings.json').read_text('utf-8')
        print('Session checks, search, settings, favorites OK',flush=True)
        magnet=lt.make_magnet_uri(seed_params.ti)+'&x.pe=127.0.0.1:'+str(sender.listen_port())
        k=api('add',{'uri':magnet})['id']
        deadline=time.monotonic()+22
        while not api('state')['tasks'][0]['meta']:
            assert time.monotonic()<deadline
            time.sleep(.08)
        assert api('files',{'id':k})['files'][1]['media']
        if old:
            api('act',dict(id=k,op='pause'))
            shutdown()
            launch()
            upgraded=api('init')
            assert upgraded['config']['autoRetry'] and upgraded['config']['connections']==302
            assert upgraded['favorites']==[item]
            assert api('state')['tasks'][0]['id']==k
            api('act',dict(id=k,op='resume'))
            print('Previous version settings, bookmarks and partial transfer restored',flush=True)
        assert api('search-one',{'query':'Sintel','source':'builtin'})['items']
        inventory=api('init')['sites']
        assert any(s['id']=='yuhua' and s['external'] and not s['enabled'] for s in inventory)
        assert api('site-url',dict(source='yuhua',query='Ubuntu'))['url']=='https://www.yuhuage.win/search/Ubuntu-1.html'
        rows=[s for s in inventory if not s.get('external')]
        assert len(rows)>=40 and sum(row['enabled'] for row in rows)>=14
        assert set(row['group'] for row in rows)=={'world','zh','domestic','open'}
        ext=dict(id='new_1',name='check',type='rss',url='https://example.invalid/feed?token=private-test-only')
        changed=api('sources',dict(switches=dict(kiwix=False),entries=[ext]))
        assert 'private-test-only' not in str(changed)+(root/'settings.json').read_text('utf-8')
        assert len(changed['sites'])==len(inventory)+1
        print('Bundled sites and encrypted endpoint OK',flush=True)
        draft=json.loads(http('/api/prepare-file',seed.TORRENT.read_bytes(),{'X-Session':secret}))
        assert draft['files'][1]['media']
        assert api('commit',dict(draft=draft['draft'],selected=[0,1]))['duplicate']
        media='/media/'+k+'/1'
        video=seed.VIDEO.read_bytes()
        try:
            assert http(media,headers={'Range':'bytes=8300-49199'},expect=206)==video[8300:49200]
        except Exception:
            print('Transfer diagnostics',api('state'),flush=True)
            print('Sender state',handle.status().num_peers,handle.status().state,flush=True)
            for file in (root/'bt').glob(k+'.*'):
                saved=lt.read_resume_data(file.read_bytes())
                print(file.suffix, bool(saved.ti),saved.peers,flush=True)
            raise
        assert api('state')['tasks'][0]['progress']<1.0
        print('Streaming across piece boundaries before completion OK',flush=True)
        assert http(media,headers={'Range':'bytes=-500'},expect=206)==video[-500:]
        http(media,headers={'Range':'bytes=5000000-'},expect=416)
        http('/media/'+k+'/0',expect=404)
        assert http(media)==video
        assert api('state')['tasks'][0]['state']=='done'
        assert json.loads(http('/api/upload',seed.TORRENT.read_bytes(),{'X-Session':secret}))['duplicate']
        print('Seeking, full byte comparison and duplicate detection OK',flush=True)
        api('position',dict(id=k,index=1,time=6.7,duration=20))
        shutdown()
        launch()
        init=api('init')
        assert init['sites']==changed['sites']
        assert init['favorites']==[item] and init['config']['connections']==302
        assert init['positions'][k+'/1']==6.7
        assert api('state')['tasks'][0]['id']==k
        assert http(media,headers={'Range':'bytes=62000-72000'},expect=206)==video[62000:72001]
        assert api('act',{'id':k,'op':'remove'})
        assert api('state')['tasks']==[]
        shutdown()
        print('Restart, persistence, removal and quit OK',flush=True)
    finally:
        if proc.poll() is None:
            try: shutdown()
            except Exception:
                proc.terminate()
                proc.wait(6)
        sender.remove_torrent(handle)

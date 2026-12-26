"""Loopback-only interface and Windows launcher for 磁涌."""
import base64
import ctypes
import json
import os
import re
import secrets
import select
import socket
import math
import shutil
import sys
import threading
import time
import traceback
import subprocess
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen

import catalog
import sources_registry as sites
import cloud
import rescue
from engine import merge_sources
from engine import Engine, parse_source, validate_http, save_json, magnet_for, hashes, lt, MEDIA

HERE=Path(__file__).resolve().parent
ASSETS={'/':('index.html','text/html; charset=utf-8'),'/style.css':('style.css','text/css; charset=utf-8'),
        '/app.js':('app.js','text/javascript; charset=utf-8'),'/logo.svg':('logo.svg','image/svg+xml'),
        '/licenses':('THIRD_PARTY.txt','text/plain; charset=utf-8')}
MAX_BODY=17*1024*1024

def protect(value,decode=False):
    """Windows DPAPI ties secrets to this Windows login."""
    if not value:
        return ''
    class Blob(ctypes.Structure):
        _fields_=[('length',ctypes.c_ulong),('data',ctypes.c_void_p)]
    data=base64.b64decode(value) if decode else value.encode('utf-8')
    buf=ctypes.create_string_buffer(data)
    src=Blob(len(data),ctypes.addressof(buf))
    dst=Blob()
    fn=ctypes.windll.crypt32.CryptUnprotectData if decode else ctypes.windll.crypt32.CryptProtectData
    if not fn(ctypes.byref(src),None,None,None,None,1,ctypes.byref(dst)):
        raise ValueError('当前 Windows 账户无法处理保存的密钥，请重新填写')
    try:
        out=ctypes.string_at(dst.data,dst.length)
        return out.decode('utf-8') if decode else base64.b64encode(out).decode('ascii')
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.c_void_p(dst.data))

def get_params(uri):
    uri=rescue.normalize(uri)
    if uri.lower().startswith(('http://','https://')):
        req=Request(validate_http(uri),headers={'User-Agent':'MagnetSwell/2.1.1'})
        try:
            with urlopen(req,timeout=15) as r:
                p=parse_source(data=r.read(16*1024*1024+1))
                rescue.official_mirror(uri,p)
                return p
        except HTTPError as exc:
            raise ValueError('获取种子失败，服务器返回 HTTP '+str(exc.code)) from None
        except OSError:
            raise ValueError('无法取得远程种子，请检查网络或尝试磁力链接') from None
    return parse_source(uri)

def download_params(uri, fallback, *, preview=True):
    # Fetch publisher metadata for recognized hashes only. Never visit arbitrary
    # links embedded in an untrusted magnet to resolve missing metadata.
    fallback=rescue.normalize(fallback)
    official=rescue.OFFICIAL_URLS.get(uri)
    if official and not fallback:
        fallback=official['magnet']
    try:
        p=get_params(uri)
    except ValueError:
        if not fallback.lower().startswith('magnet:?'):
            raise
        p=parse_source(fallback)
    if p.ti and fallback.lower().startswith('magnet:?'):
        alternate=parse_source(fallback)
        expected=set(hashes(alternate.info_hashes))
        if not expected.issubset(hashes(p.ti.info_hashes())):
            raise ValueError('种子与磁链的资源哈希不一致，已停止添加。请改用其他来源。')
        merge_sources(p,alternate)
    hs=p.ti.info_hashes() if p.ti else p.info_hashes
    if not hs.has_v1() or (p.ti and p.ti.priv()):
        return p
    digest=str(hs.v1)
    match=rescue.publisher(digest)
    if not match:
        return p
    if preview and not p.ti and not fallback:
        try:
            published=get_params(match['uri'])
            if published.ti and not published.ti.priv() and set(hashes(hs)).issubset(hashes(published.ti.info_hashes())):
                merge_sources(published,p)
                p=published
        except ValueError:
            pass
    merge_sources(p,parse_source(match['magnet']))
    return p

def range_spec(header,length):
    if not header:
        return 0,length-1
    m=re.fullmatch(r'bytes=(\d*)-(\d*)',header.strip(),re.I)
    if not m or not (m[1] or m[2]):
        raise ValueError
    if not m[1]:
        start=max(0,length-int(m[2]))
        end=length-1
    else:
        start=int(m[1])
        end=min(length-1,int(m[2])) if m[2] else length-1
    if end<start or start>=length:
        raise ValueError
    return start,end

class App:
    def __init__(self,root,isolated=False):
        self.root=Path(root)
        self.root.mkdir(exist_ok=True,parents=True)
        self.cfg_path=self.root/'settings.json'
        self.fav_path=self.root/'favorites.bin'
        self.lock=threading.Lock()
        self.secret=secrets.token_urlsafe(32)
        self.cfg=dict(down=0,up=0,connections=450,extra=True,autoRetry=True,remember=True,folder=str(
            self.root/'downloads' if isolated else Path.home()/'Downloads'/'磁涌'),
            url='',key='',token='')
        if self.cfg_path.exists():
            self.cfg.update(json.loads(self.cfg_path.read_text(encoding='utf-8')))
        self.fav=[]
        self.warning=''
        if self.fav_path.exists():
            try:
                self.fav=json.loads(protect(self.fav_path.read_text(encoding='ascii'),True))
            except Exception:
                self.warning='当前 Windows 用户无法读取收藏'
        self.drafts={}
        self.positions={}
        self.progress_file=self.root/'playback.json'
        if self.cfg['remember'] and self.progress_file.is_file():
            try:
                data=json.loads(self.progress_file.read_text(encoding='utf-8'))
                if isinstance(data,dict):
                    self.positions=data
            except (ValueError,OSError):
                self.warning='未能读取播放进度，其他功能仍可正常使用'
        self.disk_at=0
        self.disk=(0,0)
        self.engine=Engine(self.root,self.cfg,isolated)
        self.lookup=rescue.MetadataLookup(self.engine)

    def public(self):
        cfg={**self.cfg,'token':bool(self.cfg['token']),'key':bool(self.cfg['key'])}
        cfg.pop('endpoints',None)
        cfg.pop('switches',None)
        return dict(config=cfg,favorites=self.fav,warning=self.warning,version=lt.version,
                    positions=self.positions.copy(),sites=sites.listing(self.cfg),groups=sites.GROUPS)

    def settings(self,d):
        cfg=self.cfg.copy()
        for k,low,high in [('connections',50,2000),('down',0,2000000),('up',0,2000000)]:
            try:
                v=int(d.get(k,cfg[k]))
                if not low<=v<=high:
                    raise ValueError
            except (TypeError,ValueError,OverflowError):
                raise ValueError('连接数应在 50 至 2000 之间，限速应在 0 至 2000000 KiB/s 之间')
            cfg[k]=v
        cfg['extra']=bool(d.get('extra',cfg['extra']))
        cfg['autoRetry']=bool(d.get('autoRetry',cfg['autoRetry']))
        cfg['remember']=bool(d.get('remember',cfg['remember']))
        path=Path(d.get('folder',cfg['folder']).strip())
        if not path.is_absolute() or str(path).startswith('\\\\'):
            raise ValueError('请使用本地磁盘的绝对路径')
        path.mkdir(parents=True,exist_ok=True)
        cfg['folder']=str(path.resolve())
        url=d.get('url',cfg['url']).strip()
        if url:
            validate_http(url)
            if urlsplit(url).query or urlsplit(url).fragment:
                raise ValueError('接口请填写不带查询参数的地址，API Key 单独填写')
        if url!=cfg['url']:
            cfg['key']=''
        cfg['url']=url
        for key in ('token','key'):
            if key in d:
                cfg[key]=protect(d[key].strip())
        save_json(self.cfg_path,cfg)
        self.cfg=cfg
        self.disk_at=0
        if not cfg['remember']:
            self.positions.clear()
            self.progress_file.unlink(missing_ok=True)
        self.engine.apply(cfg)
        return self.public()

    def prepare(self,p):
        # Parse the file list without adding anything to the session. Hold the
        # params briefly in memory so confirm never re-fetches a remote torrent.
        files=[]
        if p.ti:
            fs=p.ti.layout()
            for i in range(fs.num_files()):
                if fs.file_flags(i) & (lt.file_storage.flag_pad_file | lt.file_storage.flag_symlink):
                    continue
                name=fs.file_path(i)
                files.append(dict(i=i,name=name,size=fs.file_size(i),media=Path(name).suffix.lower() in MEDIA))
            if not files:
                raise ValueError('种子中没有可下载的普通文件')
        with self.lock:
            now=time.monotonic()
            self.drafts={k:v for k,v in self.drafts.items() if now-v[0]<600}
            if len(self.drafts)>=5:
                self.drafts.pop(next(iter(self.drafts)))
            key=secrets.token_urlsafe(18)
            self.drafts[key]=(now,p)
        return dict(draft=key,name=p.ti.name() if p.ti else p.name or '磁力任务',
                    files=files,private=bool(p.ti and p.ti.priv()),mirrors=len(p.url_seeds))

    def commit(self,d):
        with self.lock:
            key=d.get('draft','')
            item=self.drafts.get(key)
            if not item or time.monotonic()-item[0]>600:
                raise ValueError('预览已过期，请重新打开种子')
            p=item[1]
            if p.ti:
                fs=p.ti.layout()
                selected=d.get('selected')
                if not isinstance(selected,list) or not selected:
                    raise ValueError('请至少选择一个文件')
                priorities=[0]*fs.num_files()
                for i in selected:
                    if type(i) is not int or i<0 or i>=fs.num_files() or fs.file_flags(i)&(
                            lt.file_storage.flag_pad_file|lt.file_storage.flag_symlink):
                        raise ValueError('文件选择无效，请重新选择')
                    priorities[i]=4
                p.file_priorities=priorities
            answer=self.engine.add(p,public_magnet=d.get('publicMagnet') is True)
            self.drafts.pop(key,None)
            return answer

    def save_position(self,d):
        k=d.get('id','')
        i=d.get('index')
        pos=float(d.get('time',0))
        length=float(d.get('duration',0))
        if not (math.isfinite(length) and math.isfinite(pos) and 0<=pos<=length<=31536000
                and type(i) is int and 0<=i<100000):
            raise ValueError('播放进度无效')
        with self.lock:
            if not self.cfg['remember'] or k not in self.engine.jobs:
                return {}
            key=f'{k}/{i}'
            self.positions.pop(key,None)
            if pos>=3 and length-pos>=2:
                self.positions[key]=round(pos,2)
            while len(self.positions)>100:
                self.positions.pop(next(iter(self.positions)))
            save_json(self.progress_file,self.positions)
        return {}

    def handle(self,action,d):
        uri=str(d.get('uri','')).strip() if isinstance(d,dict) else ''
        if action=='init':
            return self.public()
        if action=='site-url' and d.get('source')=='yuhua':
            from sources_yuhua import search_url
            return dict(url=search_url(str(d.get('query',''))))
        if action=='state':
            result=self.engine.summary()
            self.lookup.annotate(result['tasks'])
            if time.monotonic()>=self.disk_at:
                path=Path(self.cfg['folder'])
                try:
                    while not path.exists() and path!=path.parent:
                        path=path.parent
                    disk=shutil.disk_usage(path)
                    self.disk=(disk.free,disk.total)
                except OSError:
                    self.disk=(0,0)
                self.disk_at=time.monotonic()+8
            result.update(free=self.disk[0],total=self.disk[1])
            return result
        if action=='sources':
            with self.lock:
                changed=sites.validate(d,self.cfg,protect)
                save_json(self.cfg_path,changed)
                self.cfg=changed
                return self.public()
        if action in ('search','search-one'):
            custom=None
            cfg=self.cfg
            source=str(d['source'])
            if source=='all':
                # The desktop UI requests sources separately to show progressive results.
                # Aggregate API callers use the same settings, scope and per-site caches.
                ids=['builtin']
                if str(d.get('query','')).strip():
                    ids.extend(s['id'] for s in sites.listing(cfg) if s['enabled'] and not s.get('external'))
                def lookup(name):
                    try:
                        return self.handle('search-one',dict(d,source=name))
                    except ValueError:
                        return dict(items=[],warnings=['来源已变更，请刷新后重试'])
                with ThreadPoolExecutor(max_workers=5) as pool:
                    groups=list(pool.map(lookup,ids))
                return dict(items=catalog._merge(r for g in groups for r in g['items']),
                            warnings=[w for g in groups for w in g['warnings']],
                            more=any(g.get('more') for g in groups),
                            cached=all(g.get('cached') for g in groups[1:]) and len(groups)>1)
            enabled=cfg.get('switches',{})
            if not enabled.get('archive' if source=='archive_video' else source,True):
                raise ValueError('此来源已关闭，可在管理来源中开启')
            if source.startswith('user_'):
                custom=sites.resolve(cfg,source,protect)
                source='custom'
            elif cfg['url'] and source=='custom':
                custom={'url':cfg['url'],'key':protect(cfg['key'],True)}
            if action=='search-one':
                return catalog.quick_search(d['query'],source,custom,d.get('page',1),bool(d.get('fresh')))
            return catalog.search(d['query'],source,custom,d.get('page',1))
        if action=='prepare':
            return self.prepare(download_params(uri,d.get('fallback','')))
        if action=='prepare-file':
            return self.prepare(parse_source(data=d))
        if action=='commit':
            return self.commit(d)
        if action=='position':
            return self.save_position(d)
        if action=='add':
            return self.engine.add(download_params(uri,d.get('fallback',''),preview=False),public_magnet=d.get('publicMagnet') is True)
        if action=='upload':
            return self.engine.add(parse_source(data=d))
        if action=='magnet':
            return dict(magnet=magnet_for(get_params(uri)))
        if action=='files':
            return self.engine.details(d['id'])
        if action=='act':
            if d['op']=='boost' and not self.cfg.get('extra'):
                raise ValueError('请先在设置中启用补充公共 Tracker')
            message=self.engine.act(d['id'],d['op'],d.get('link',''))
            if d['op'] in ('refresh','boost','resume'):
                self.lookup.refresh(d['id'])
            if d['op']=='remove':
                with self.lock:
                    old=len(self.positions)
                    self.positions={k:v for k,v in self.positions.items() if not k.startswith(d['id']+'/')}
                    if len(self.positions)!=old:
                        save_json(self.progress_file,self.positions)
            return dict(message=message)
        if action=='folder':
            path=Path(self.cfg['folder'])
            path.mkdir(exist_ok=True,parents=True)
            os.startfile(str(path))
            return {}
        if action=='config':
            with self.lock:
                return self.settings(d)
        if action=='star':
            with self.lock:
                item=d['item']
                if not item['uri'] or len(json.dumps(item))>120000:
                    raise ValueError('资源信息过长，无法收藏')
                saved=[f for f in self.fav if f['uri']!=item['uri']]
                if len(saved)==len(self.fav):
                    saved.insert(0,item)
                from engine import atomic
                atomic(self.fav_path,protect(json.dumps(saved,ensure_ascii=False)).encode('ascii'))
                self.fav=saved
                return dict(favorites=saved)
        if action=='resolve':
            url=catalog.resolve_stream(uri)
            if not url:
                raise ValueError('没有找到可播放的公开直链，可以改用本地边下边播')
            return dict(url=validate_http(url))
        if action=='cloud':
            if not self.cfg['token']:
                raise ValueError('请先设置 Real-Debrid 令牌')
            p=get_params(uri)
            if p.ti and p.ti.priv():
                raise ValueError('不向云端提交私有种子')
            hs=p.ti.info_hashes() if p.ti else p.info_hashes
            topic='btih:'+str(hs.v1) if hs.has_v1() else 'btmh:1220'+str(hs.v2)
            return dict(id=cloud.submit(protect(self.cfg['token'],True),'magnet:?xt=urn:'+topic))
        if action=='poll':
            return cloud.poll(protect(self.cfg['token'],True),d['id'])
        raise ValueError('不支持此操作')

class Handler(BaseHTTPRequestHandler):
    server_version='MagnetSwell'
    def log_message(self,*args):
        pass
    def setup(self):
        super().setup()
        self.connection.settimeout(25)
    def allowed(self):
        addr='127.0.0.1:'+str(self.server.server_port)
        return self.headers.get('Host')==addr and self.headers.get('Origin','http://'+addr)=='http://'+addr and self.headers.get('Sec-Fetch-Site','none') in ('none','same-origin')
    def end_headers(self):
        self.send_header('Cache-Control','no-store')
        self.send_header('Referrer-Policy','no-referrer')
        self.send_header('X-Content-Type-Options','nosniff')
        self.send_header('Cross-Origin-Resource-Policy','same-origin')
        self.send_header('Content-Security-Policy',"default-src 'self'; object-src 'none'; style-src 'self' 'unsafe-inline'; media-src 'self' https: http:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
        super().end_headers()
    def send(self,body,mime='application/json; charset=utf-8',status=200):
        try:
            if not isinstance(body,bytes):
                body=json.dumps(body,ensure_ascii=False).encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type',mime)
            self.send_header('Content-Length',str(len(body)))
            self.end_headers()
            if self.command!='HEAD':
                self.wfile.write(body)
        except OSError:
            pass
    def disconnected(self):
        try:
            return bool(select.select([self.connection],[],[],0)[0]) and not self.connection.recv(1,socket.MSG_PEEK)
        except (OSError,ValueError):
            return True
    def do_GET(self):
        app=self.server.app
        if not self.allowed():
            return self.send({},status=403)
        path=urlsplit(self.path).path
        if path in ASSETS:
            file,mime=ASSETS[path]
            try:
                data=(HERE/file).read_bytes()
                if path=='/':
                    data=data.replace(b'__SECRET__',app.secret.encode())
                return self.send(data,mime)
            except OSError:
                return self.send({},status=404)
        m=re.fullmatch(r'/media/([\da-f]{40,64})/([0-9]{1,7})',path)
        if not m:
            return self.send({},status=404)
        try:
            length,mime,stream=app.engine.media(m[1],int(m[2]))
        except (ValueError,OSError,RuntimeError):
            return self.send({},status=404)
        requested=self.headers.get('Range','')
        try:
            start,end=range_spec(requested,length)
        except ValueError:
            self.send_response(416)
            self.send_header('Content-Range',f'bytes */{length}')
            self.end_headers()
            return
        try:
            self.send_response(206 if requested else 200)
            self.send_header('Content-Type',mime)
            self.send_header('Accept-Ranges','bytes')
            self.send_header('Content-Length',str(end-start+1))
            if requested:
                self.send_header('Content-Range',f'bytes {start}-{end}/{length}')
            self.end_headers()
            if self.command!='HEAD':
                chunks=stream(start,end,self.disconnected)
                try:
                    for chunk in chunks:
                        self.wfile.write(chunk)
                finally:
                    chunks.close()
        except (OSError, RuntimeError,ValueError):
            self.close_connection=True
    do_HEAD=do_GET
    def do_POST(self):
        app=self.server.app
        if not self.allowed() or not secrets.compare_digest(self.headers.get('X-Session','').encode(),app.secret.encode()):
            return self.send({'error':'本地会话已失效，请刷新页面'},status=403)
        try:
            length=int(self.headers.get('Content-Length','0'))
            if length<0 or length>MAX_BODY:
                raise ValueError('上传内容过大')
            action=self.path.removeprefix('/api/')
            raw=self.rfile.read(length)
            d=raw if action in ('upload','prepare-file') else json.loads(raw or b'{}')
            if action=='quit':
                self.send({})
                threading.Thread(target=self.server.shutdown,daemon=True).start()
                return
            result=app.handle(action,d)
        except ValueError as e:
            return self.send({'error':str(e)},status=400)
        except PermissionError:
            return self.send({'error':'目录无法写入，请在设置中更换下载目录'},status=400)
        except OSError as e:
            return self.send({'error':e.strerror or '操作失败，请检查网络与磁盘空间'},status=400)
        except Exception as e:
            return self.send({'error':'操作失败，请检查输入或重试（'+type(e).__name__+'）'},status=400)
        self.send(result)

def signal_window(name):
    kernel=ctypes.windll.kernel32
    open_event=kernel.OpenEventW
    open_event.restype=ctypes.c_void_p
    event=open_event(2,False,'Local\\MagnetSwell.'+name)
    if not event:
        return False
    try:
        return bool(kernel.SetEvent(ctypes.c_void_p(event)))
    finally:
        kernel.CloseHandle(ctypes.c_void_p(event))


def desktop_binary():
    if getattr(sys,'frozen',False):
        base=HERE/'desktop'
    else:
        base=HERE.parent/'build'/'desktop'
    return base/'MagnetSwell.Desktop.exe'


def serve(root,preview=False,window=None):
    # Headless mode exists solely for the loopback integration tests.
    if window is None:
        window=not preview
    srv=ThreadingHTTPServer(('127.0.0.1',0),Handler)
    srv.app=App(root,preview)
    addr=f'http://127.0.0.1:{srv.server_port}/'
    lock=root/'port'
    desktop=None
    try:
        lock.write_text(str(srv.server_port),encoding='ascii')
        if window:
            binary=desktop_binary()
            if not binary.is_file():
                raise RuntimeError('未找到桌面界面，请先运行 build.py')
            cmd=[str(binary),addr,str(root/'WebView2'),str(os.getpid())]
            if preview:
                cmd.append('isolated')
            desktop=subprocess.Popen(cmd,cwd=str(binary.parent),creationflags=subprocess.CREATE_NO_WINDOW)
            def monitor():
                desktop.wait()
                srv.shutdown()
            threading.Thread(target=monitor,daemon=True).start()
        srv.serve_forever(poll_interval=.15)
    finally:
        srv.server_close()
        if desktop and desktop.poll() is None:
            signal_window('Stop.'+str(os.getpid()))
        srv.app.engine.close()
        if desktop:
            # Do not remove the one-file bundle while the window is using it.
            if desktop.poll() is None:
                signal_window('Stop.'+str(os.getpid()))
            desktop.wait()
        lock.unlink(missing_ok=True)


def main():
    for option in ('--preview','--desktop-preview'):
        if option in sys.argv:
            root=Path(sys.argv[sys.argv.index(option)+1]).resolve()
            return serve(root,True,option=='--desktop-preview')
    root=Path(os.environ['LOCALAPPDATA'])/'MagnetSwell'
    create=ctypes.windll.kernel32.CreateMutexW
    create.restype=ctypes.c_void_p
    mutex=create(None,False,'Local\\MagnetSwellDesktop.v1')
    if mutex and ctypes.windll.kernel32.GetLastError()==183:
        for _ in range(25):
            if signal_window('Show.2'):
                return
            time.sleep(.12)
        ctypes.windll.user32.MessageBoxW(None,'已有磁涌正在运行或保存进度。如果是旧版，请先点「退出程序 → 保存并退出」，再打开客户端。','磁涌',0x40)
        return
    try:
        serve(root)
    finally:
        if mutex:
            ctypes.windll.kernel32.CloseHandle(ctypes.c_void_p(mutex))

if __name__=='__main__':
    try:
        main()
    except Exception:
        if '--preview' in sys.argv:
            raise
        ctypes.windll.user32.MessageBoxW(None,'磁涌启动失败\n'+traceback.format_exc()[-900:],'磁涌',0x10)

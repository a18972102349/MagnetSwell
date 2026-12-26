"""Opt-in HTTPS metadata fallback. Never send search terms, torrent URLs or names."""
import base64
import re
import threading
import time
from urllib.parse import unquote, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

import catalog
from engine import hashes, merge_sources, parse_source

LINK=re.compile(r'magnet(?::|%3a)(?:/{0,2}\?|%3f)',re.I)
def normalize(source):
    if len(source)>64000:
        raise ValueError('链接过长')
    uri=re.sub('[\u200b-\u200d\ufeff]','',source).strip().strip('“”"\'<>').strip()
    if uri.lower().startswith('thunder://'):
        try:
            raw=base64.b64decode(uri[10:],validate=True).decode('utf-8')
            uri=raw[2:-2].strip()
            if not (raw.startswith('AA') and raw.endswith('ZZ') and LINK.match(uri)):
                raise ValueError
        except ValueError:
            raise ValueError('仅支持封装磁力链接的迅雷链接') from None
    if uri.lower().startswith(('https://','http://')):
        return uri
    if re.fullmatch('[a-fA-F0-9]{40}|[a-zA-Z2-7]{32}',uri):
        uri='urn:btih:'+uri
    if re.fullmatch('[a-fA-F0-9]{64}',uri):
        uri='urn:btmh:1220'+uri
    if uri.lower().startswith('urn:bt'):
        uri='magnet:?xt='+uri
    match=LINK.search(uri)
    if not match:
        return uri
    uri=re.split('[\\r\\n<>"“”]',uri[match.start():],maxsplit=1)[0].strip()
    if uri[6]=='%':
        uri=unquote(uri)
    parts=[]
    for item in re.sub(r'&(?:amp|#38);','&',LINK.sub('',uri,count=1),flags=re.I).rstrip('。；，、').split('&'):
        k,sep,v=item.partition('=')
        if not sep or not k:
            continue
        k=k.strip().lower()
        if k=='xt':
            v=re.sub(r'^urn:bt(ih|mh):',lambda m:m[0].lower(),unquote(v),flags=re.I)
            v=re.split(r'\s',v,maxsplit=1)[0]
            if v.startswith('urn:btih:') and len(v)==41:
                v=v[:9]+v[9:].upper()
        elif k=='x.pe':
            v=re.sub(r'%(?:3a|5b|5d)',lambda m:unquote(m[0]),v,flags=re.I)
        parts.append(k+'='+v)
    return 'magnet:?'+'&'.join(parts)

# Exact built-in aliases only. Do not follow arbitrary URLs from magnet parameters.
PUBLISHERS={row['magnet'].split('btih:',1)[1].split('&',1)[0]:row
            for row,_ in catalog._featured()}
OFFICIAL_URLS={row['uri']:row for row in PUBLISHERS.values()}

def publisher(digest):
    return PUBLISHERS.get(digest)

def official_mirror(uri,p):
    """Only derive an ISO URL for single-file torrents on known release hosts."""
    u=urlsplit(uri)
    if (not p.ti or p.ti.priv() or p.ti.num_files()!=1 or u.scheme!='https' or
        u.query or u.fragment or u.netloc not in (
            'releases.ubuntu.com','cdimage.ubuntu.com','cdimage.debian.org',
            'mirrors.tuna.tsinghua.edu.cn','mirrors.ustc.edu.cn','mirrors.hust.edu.cn',
            'mirror.nju.edu.cn','mirror.sysu.edu.cn','mirrors.bfsu.edu.cn',
            'mirror.lzu.edu.cn','mirrors.aliyun.com') or
        not u.path.endswith('.iso.torrent') or u.path.rsplit('/',1)[-1]!=p.ti.name()+'.torrent'):
        return
    path=u.path[:-8].replace('/bt-cd/','/iso-cd/').replace('/bt-hybrid/','/iso-hybrid/')
    target=u._replace(path=path).geturl()
    if target not in p.url_seeds:
        p.url_seeds=[*p.url_seeds,target]

class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args):
        return None

def fetch_publisher(expected):
    match=publisher(expected[0])
    if not match:
        raise ValueError('没有匹配的内置来源')
    req=Request(match['uri'],headers={'User-Agent':'MagnetSwell/2.1.1'})
    with build_opener(_NoRedirect).open(req,timeout=6) as response:
        if response.status!=200:
            raise ValueError('原站未返回种子')
        result=parse_source(data=response.read(16*1024*1024+1))
    if result.ti.priv() or not set(expected).issubset(hashes(result.ti.info_hashes())):
        raise ValueError('原站文件与磁链不匹配')
    merge_sources(result,parse_source(match['magnet']))
    return result

def checked(raw,expected):
    # A cache has no authority over announce, nodes, web seeds or save paths.
    # Hash only the original bytes, never re-encode the supplied info dictionary.
    if len(raw)>12*1024*1024:
        raise ValueError('备用种子过大')
    candidate=parse_source(data=raw)
    if candidate.ti.priv() or not expected or not set(expected).issubset(hashes(candidate.ti.info_hashes())):
        raise ValueError('备用种子不是匹配的公开资源')
    return parse_source(data=b'd4:info'+bytes(candidate.ti.info_section())+b'e')

def fetch_checked(expected):
    digest=expected[0]
    if not re.fullmatch('[a-f0-9]{40}',digest):
        raise ValueError('仅查询含 v1 哈希的磁链')
    url='https://itorrents.net/torrent/'+digest.upper()+'.torrent'
    req=Request(url,headers={'User-Agent':'MagnetSwell/2.1.1','Accept':'application/x-bittorrent'})
    with build_opener(_NoRedirect).open(req,timeout=9) as response:
        if response.status!=200:
            raise ValueError('公共缓存未返回种子')
        result=checked(response.read(12*1024*1024+1),expected)
    match=publisher(digest)
    if match:
        merge_sources(result,parse_source(match['magnet']))
    return result

class MetadataLookup:
    """Use the engine lock for queue checks and updates, never for HTTP I/O."""
    def __init__(self,engine):
        self.engine=engine
        self.entries={}
        self.running=0
        if not engine.isolated:
            threading.Thread(target=self._watch,daemon=True).start()

    def _eligible(self,k,j):
        e=self.engine
        if (e.end.is_set() or e.isolated or k in e.ready or
                (k not in PUBLISHERS and not self._cache_allowed(j)) or
                j['paused'] or j['done'] or k in e.private or k in e.errors
                or e.jobs.get(k) is not j or k not in e.handles):
            return False
        h=e.handles[k]
        s=h.status(0)
        return not (s.paused or s.errc.value() or s.has_metadata) and h.info_hashes().has_v1()

    def _cache_allowed(self,j):
        return self.engine.cfg.get('extra') and j.get('publicMagnet')

    def annotate(self,tasks):
        with self.engine.lock:
            for row in tasks:
                rec=self.entries.get(row['id'])
                row['metadataStatus']=rec['status'] if (rec and row['state']=='metadata' and
                    self.engine.jobs.get(row['id']) is rec['job'] and
                    (row['id'] in PUBLISHERS or self._cache_allowed(rec['job']))) else ''

    def _watch(self):
        while not self.engine.end.wait(.75):
            self.poll()

    def refresh(self,k):
        with self.engine.lock:
            rec=self.entries.get(k)
            if rec and not rec.get('pending') and time.monotonic()-rec['started']>=30:
                del self.entries[k]

    def poll(self):
        e=self.engine
        with e.lock:
            for k,rec in list(self.entries.items()):
                if e.jobs.get(k) is not rec['job'] or k in e.ready:
                    del self.entries[k]
            for k,j in e.jobs.items():
                if self.running>=2:
                    break
                rec=self.entries.get(k)
                if rec and time.monotonic()<rec['next']:
                    continue
                try:
                    if not self._eligible(k,j):
                        continue
                    expected=hashes(e.handles[k].info_hashes())
                except RuntimeError:
                    continue
                origin=k in PUBLISHERS and not rec
                rec=self.entries[k]=dict(job=j,next=float('inf'),pending=True,started=time.monotonic(),origin=origin,
                                         attempt=1+(rec['attempt'] if rec else 0),
                                         status='正在从发布站获取文件列表' if origin else '正在通过 HTTPS 查询文件列表')
                self.running+=1
                threading.Thread(target=self._lookup,args=(k,rec,expected),daemon=True).start()

    def _lookup(self,k,rec,expected):
        e=self.engine
        try:
            result=None
            cached=False
            with e.lock:
                if not self._eligible(k,rec['job']):
                    return
            if rec.get('origin'):
                try:
                    result=fetch_publisher(expected)
                except (OSError,ValueError,RuntimeError):
                    pass
            if result is None:
                # Recheck consent and job identity *after* the first request.
                with e.lock:
                    if not self._eligible(k,rec['job']):
                        return
                    if not self._cache_allowed(rec['job']):
                        rec['status']='原站暂不可用，继续从节点获取'
                        return
                    rec['status']='正在通过 HTTPS 查询文件列表'
                cached=True
                result=fetch_checked(expected)
            with e.lock:
                if (not cached or self._cache_allowed(rec['job'])) and self._eligible(k,rec['job']) and hashes(e.handles[k].info_hashes())==expected:
                    e.add(result)
                    rec['status']='文件列表已核验，正在连接节点'
        except Exception:
            with e.lock:
                rec['status']='公共缓存未命中或不可用，继续从节点获取'
        finally:
            with e.lock:
                self.running-=1
                rec['pending']=False
                if rec['job'].get('paused') and self.entries.get(k) is rec:
                    del self.entries[k]
                if rec['attempt']<3 and self._cache_allowed(rec['job']):
                    rec['next']=time.monotonic()+(90 if rec['attempt']==1 else 600)

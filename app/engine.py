"""Torrent jobs and a seekable byte source for the local media server."""
import json
import math
from collections import OrderedDict
import os
import re
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit

import libtorrent as lt

MEDIA = {'.mp4':'video/mp4','.m4v':'video/mp4','.mov':'video/quicktime',
         '.webm':'video/webm','.mkv':'video/x-matroska','.ogv':'video/ogg',
         '.ogg':'audio/ogg','.wav':'audio/wav','.mp3':'audio/mpeg',
         '.flac':'audio/flac','.m4a':'audio/mp4','.aac':'audio/aac','.opus':'audio/ogg'}
EXTRA = ['udp://tracker.opentrackr.org:1337/announce',
         'udp://open.stealth.si:80/announce', 'udp://tracker.torrent.eu.org:451/announce',
         'udp://exodus.desync.com:6969/announce','udp://tracker.dler.org:6969/announce',
         'https://tracker.tamersunion.org:443/announce']
RETRY_DELAYS=(300,600,1200,1800)

def file_plan(info,priorities):
    """Keep the on-disk file order, including zero slots for invisible padding."""
    fs=info.layout()
    plan=[]
    size=0
    partial=False
    for i in range(fs.num_files()):
        if fs.file_flags(i) & (fs.flag_pad_file|fs.flag_symlink):
            plan.append(0)
            continue
        p=priorities[i] if i<len(priorities) else 4
        plan.append(p)
        if p:
            size+=fs.file_size(i)
        else:
            partial=True
    if not any(plan):
        raise ValueError('请至少选择一个文件')
    return dict(priorities=plan,partial=partial,selectedSize=size)

class Stall:
    def __init__(self,now,position):
        self.position=position
        self.since=now
        self.retries=0
        self.next=now+RETRY_DELAYS[0]

    def retry(self,now):
        self.retries+=1
        self.next=now+RETRY_DELAYS[min(self.retries,len(RETRY_DELAYS)-1)]

def atomic(path, content):
    temp = path.with_suffix(path.suffix+'.new')
    temp.write_bytes(content)
    os.replace(temp, path)

def save_json(path, obj):
    atomic(path, json.dumps(obj,ensure_ascii=False,indent=1).encode('utf-8'))

def hashes(h):
    return [str(v) for ok,v in ((h.has_v1(),h.v1),(h.has_v2(),h.v2)) if ok]

def parse_source(uri='', data=None):
    try:
        if data is not None:
            if len(data)>16*1024*1024:
                raise ValueError('种子文件不能超过 16 MB')
            p=lt.load_torrent_buffer(data)
            if p.ti.num_files()>100000:
                raise ValueError('种子中的文件过多')
            return p
        uri=uri.strip()
        if re.fullmatch('[a-fA-F0-9]{40}|[a-zA-Z2-7]{32}',uri):
            uri='magnet:?xt=urn:btih:'+uri
        if len(uri)>64000 or not uri.lower().startswith('magnet:?'):
            raise ValueError('请输入磁力链接、BT 哈希或 .torrent 地址')
        p=lt.parse_magnet_uri('magnet:'+uri[7:])
        if not hashes(p.info_hashes):
            raise ValueError('缺少有效的 BT 哈希')
        return p
    except (RuntimeError,TypeError,OverflowError) as e:
        raise ValueError('无法识别这个磁力链接或种子文件，请检查内容') from e

def validate_http(url):
    try:
        u=urlsplit(url)
        if u.scheme in ('http','https') and u.hostname and not (u.username or u.password) and len(url)<16384 and not re.search(r'[\x00-\x20\\]',url):
            return url
    except ValueError:
        pass
    raise ValueError('请输入有效的 HTTP 或 HTTPS 链接')

def magnet_for(p):
    if p.ti and not p.name:
        p.name=p.ti.name()
    return lt.make_magnet_uri(p)

class Engine:
    def __init__(self, state, cfg, isolated=False):
        self.state=Path(state)/'bt'
        self.state.mkdir(exist_ok=True,parents=True)
        self.file=self.state/'queue.json'
        self.cfg=cfg
        self.isolated=isolated
        self.lock=threading.RLock()
        self.end=threading.Event()
        self.session=None
        self.jobs={}
        self.handles={}
        self.ready=set()
        self.errors={}
        self.pending=set()
        self.save_again=set()
        self.adjusting=set()
        self.private=set()
        self.stalls={}
        self.blocks=OrderedDict()
        self.reading={}
        self.deadlines={}
        self.cache_size=0
        self.last_scan={}
        self.last_refresh={}
        self.nodes=0
        if self.file.exists():
            self.jobs=json.loads(self.file.read_text(encoding='utf-8'))
            for k,j in self.jobs.items():
                try:
                    try:
                        p=lt.read_resume_data((self.state/(k+'.fast')).read_bytes())
                        # Keep direct peers advertised in the original magnet even
                        # if a paused session's fast-resume snapshot omits them.
                        try:
                            initial=lt.read_resume_data((self.state/(k+'.start')).read_bytes())
                            p.peers=list(dict.fromkeys([*p.peers,*initial.peers]))
                        except (OSError,RuntimeError):
                            pass
                    except (OSError, RuntimeError):
                        p=lt.read_resume_data((self.state/(k+'.start')).read_bytes())
                    self._start(k,j,p)
                except Exception as e:
                    self.errors[k]=str(e)
        self.worker=threading.Thread(target=self._watch,daemon=True)
        self.worker.start()

    def _settings(self):
        return {'download_rate_limit':self.cfg['down']*1024,'upload_rate_limit':self.cfg['up']*1024,
                'connections_limit':self.cfg['connections']}

    def _init(self):
        if self.session is not None:
            return
        c=lt.alert.category_t
        settings=dict(self._settings(),listen_interfaces='0.0.0.0:0,[::]:0',
            enable_upnp=False,enable_natpmp=False,enable_lsd=False,enable_dht=True,
            dht_bootstrap_nodes='dht.libtorrent.org:25401,router.bittorrent.com:6881,router.utorrent.com:6881',
            ssrf_mitigation=True,announce_to_all_tiers=True,announce_to_all_trackers=True,
            max_web_seed_connections=6,connection_speed=35,
            alert_mask=int(c.status_notification|c.error_notification|c.storage_notification))
        if self.isolated:
            settings.update(listen_interfaces='127.0.0.1:0',outgoing_interfaces='127.0.0.1',
                            enable_dht=False,dht_bootstrap_nodes='')
        self.session=lt.session(settings)

    def apply(self,cfg):
        with self.lock:
            self.cfg=cfg
            if self.session:
                self.session.apply_settings(self._settings())

    def _start(self,k,j,p):
        self._init()
        p.save_path=j['path']
        # A file choice can change just before a restart, before libtorrent
        # has finished moving skipped data into its part file. Keep the
        # user's latest choice in the queue, independently of the checkpoint.
        if j.get('priorities'):
            p.file_priorities=j['priorities']
            p.piece_priorities=[]
        elif p.ti and p.file_priorities:
            j.update(file_plan(p.ti,p.file_priorities))
        p.flags &= ~(lt.torrent_flags.auto_managed | lt.torrent_flags.paused | lt.torrent_flags.upload_mode)
        if j.get('paused') or j.get('done'):
            p.flags |= lt.torrent_flags.paused
        h=self.session.add_torrent(p)
        self.handles[k]=h
        return h

    def add(self,p):
        hs=hashes(p.ti.info_hashes() if p.ti else p.info_hashes)
        if not hs:
            raise ValueError('种子没有可用的哈希')
        k=hs[0]
        with self.lock:
            for key,h in self.handles.items():
                if set(hs).intersection(hashes(h.info_hashes())):
                    if p.ti and not h.status().has_metadata:
                        h.set_metadata(bytes(p.ti.info_section()))
                    old=h.torrent_file()
                    if not (old and old.priv()) and not (p.ti and p.ti.priv()):
                        for s in p.url_seeds:
                            h.add_url_seed(s)
                        known={t['url'] for t in h.trackers()}
                        for t in p.trackers:
                            if t not in known:
                                h.add_tracker({'url':t,'tier':1})
                        for peer in list(p.peers)[:25]:
                            h.connect_peer(peer)
                        self._request_save(key,h)
                    return {'id':key,'duplicate':True}
            base=Path(self.cfg['folder'])/('CY-'+k[:12])
            base.mkdir(exist_ok=True,parents=True)
            j={'name':p.ti.name() if p.ti else (p.name or k),'path':str(base),'paused':False,
               'added':int(time.time()),'done':False}
            if p.ti and p.file_priorities:
                j.update(file_plan(p.ti,p.file_priorities))
            p.save_path=str(base)
            atomic(self.state/(k+'.start'),lt.write_resume_data_buf(p))
            self._start(k,j,p)
            self.jobs[k]=j
            self.errors.pop(k,None)
            save_json(self.file,self.jobs)
            return {'id':k,'duplicate':False}

    def _request_save(self,k,h):
        if k in self.pending:
            self.save_again.add(k)
            return
        self.pending.add(k)
        flags=lt.save_resume_flags_t.save_info_dict
        if self.end.is_set() or self.jobs[k]['paused'] or self.jobs[k]['done']:
            flags |= lt.save_resume_flags_t.flush_disk_cache
        h.save_resume_data(flags)

    def _alerts(self,flushing=None):
        if not self.session:
            return
        for a in self.session.pop_alerts():
            if flushing is not None and isinstance(a,lt.cache_flushed_alert):
                flushing.discard(a.handle)
            if isinstance(a,lt.read_piece_alert):
                key=(a.handle,a.piece)
                if self.reading.pop(key,None) is None:
                    continue
                buf=bytes(a.buffer) if a.size>0 and not a.ec.value() else b''
                self.cache_size-=len(self.blocks.pop(key,b''))
                self.blocks[key]=buf
                self.cache_size+=len(buf)
                while len(self.blocks)>1 and (self.cache_size>32*1024*1024 or len(self.blocks)>128):
                    self.cache_size-=len(self.blocks.popitem(last=False)[1])
            if isinstance(a,(lt.save_resume_data_alert,lt.save_resume_data_failed_alert)):
                k=next((key for key,h in self.handles.items() if h==a.handle),None)
                if k:
                    self.pending.discard(k)
                    if isinstance(a,lt.save_resume_data_alert):
                        try:
                            atomic(self.state/(k+'.fast'),lt.write_resume_data_buf(a.params))
                        except OSError:
                            self.errors[k]='无法保存续传数据，请检查磁盘空间'
                    if k in self.save_again:
                        self.save_again.discard(k)
                        self._request_save(k,self.handles[k])

    def _trackers(self,h):
        urls={t['url'] for t in h.trackers()}
        if len(urls)>80 or self.isolated:
            return
        for i,v in enumerate(EXTRA):
            if v not in urls:
                h.add_tracker({'url':v,'tier':min(240,len(urls)+i+1)})

    def _can_retry(self,k):
        return (not self.isolated and self.cfg.get('autoRetry',True)
                and k not in self.private and k not in self.errors)

    def _retry(self,k,h,s,now):
        # Only actual payload or metadata progress restarts the clock. A
        # connected but idle peer should not keep a cold transfer stuck.
        if (s.paused or s.errc.value() or self.jobs[k]['paused'] or self.jobs[k]['done']
                or s.state not in (lt.torrent_status.downloading,lt.torrent_status.downloading_metadata)):
            self.stalls.pop(k,None)
            return
        position=(s.has_metadata,s.total_payload_download,s.total_wanted_done)
        stall=self.stalls.get(k)
        if not stall or position!=stall.position:
            self.stalls[k]=Stall(now,position)
            return
        if now<stall.next or not self._can_retry(k):
            return
        # Tracker minimum intervals still apply. Never add trackers while
        # waiting for metadata, and never refresh private torrents here.
        if now-self.last_refresh.get(k,-1000)<RETRY_DELAYS[0]:
            stall.next=self.last_refresh[k]+RETRY_DELAYS[0]
            return
        stall.retry(now)
        self.last_refresh[k]=now
        if not (h.flags() & lt.torrent_flags.disable_dht):
            h.force_dht_announce()
        h.force_reannounce()

    def _tick(self,k,h,now):
        j=self.jobs[k]
        s=h.status(0)
        if not s.has_metadata:
            self._retry(k,h,s,now)
            return
        new=k not in self.ready
        if new:
            info=h.torrent_file()
            if not info:
                return
            if info.priv():
                self.private.add(k)
            elif self.cfg['extra'] and not j['done']:
                self._trackers(h)
            j['name']=info.name()
            if not j.get('priorities'):
                current=h.get_file_priorities()
                if current and any(current) and (0 in current or 7 in current):
                    j.update(file_plan(info,current))
            self.ready.add(k)
        if k in self.adjusting:
            # libtorrent applies priorities asynchronously. Do not let a
            # finished snapshot of the previous selection pause a new one.
            if h.get_file_priorities()!=j['priorities']:
                return
            self.adjusting.discard(k)
            s=h.status(0)
            new=True
        completed=s.is_finished and not j['done']
        if completed:
            j['done']=True
            j['paused']=False
            h.pause()
        if j['done'] and s.state==lt.torrent_status.downloading and not s.is_finished and not s.errc.value():
            j['done']=False
            j['paused']=True
            h.pause()
            new=True
        self._retry(k,h,s,now)
        if new or completed:
            save_json(self.file,self.jobs)
        if new or completed or (not s.paused and now-self.last_scan.get(k,0)>35):
            self._request_save(k,h)
            self.last_scan[k]=now

    def _watch(self):
        last=0
        while not self.end.wait(.7):
            with self.lock:
                if not self.session:
                    continue
                self._alerts()
                now=time.monotonic()
                if now-last>=5 and not self.isolated:
                    self.nodes=self.session.status().dht_nodes
                    last=now
                for k,h in self.handles.items():
                    try:
                        self._tick(k,h,now)
                    except Exception as exc:
                        self.errors[k]=str(exc)

    def summary(self):
        with self.lock:
            rows=[]
            for k,j in reversed(list(self.jobs.items())):
                h=self.handles.get(k)
                s=h.status(lt.torrent_handle.query_distributed_copies) if h else None
                err=self.errors.get(k,'') or (s.errc.message() if s and s.errc.value() else '')
                if err or not s:
                    state='error'
                elif k in self.adjusting:
                    state='checking'
                elif s.has_metadata and s.is_finished:
                    state='done'
                elif j['paused']:
                    state='paused'
                elif s.state in (lt.torrent_status.checking_files,lt.torrent_status.checking_resume_data):
                    state='checking'
                elif not s.has_metadata:
                    state='metadata'
                elif not s.num_peers and not s.download_payload_rate:
                    state='waiting'
                else:
                    state='downloading'
                size=s.total_wanted if s else 0
                received=s.total_wanted_done if s else 0
                progress=s.progress if s else 0
                partial=bool(j.get('partial'))
                if partial and s and s.has_metadata:
                    # Piece totals include bytes of adjacent skipped files.
                    size=j['selectedSize']
                    received=size if state=='done' else sum(
                        n for n,p in zip(h.file_progress(),j['priorities']) if p)
                    progress=1.0 if state=='done' else min(.99999,received/max(size,1))
                elif k in self.adjusting:
                    size=j['selectedSize']
                    received=sum(n for n,p in zip(h.file_progress(),j['priorities']) if p)
                    progress=min(.99999,received/max(size,1))
                stall=self.stalls.get(k) if state in ('metadata','downloading','waiting') else None
                now=time.monotonic()
                eta=None
                if state=='downloading' and s.download_payload_rate>0:
                    eta=max(1,math.ceil((s.total_wanted-s.total_wanted_done)/s.download_payload_rate))
                rows.append(dict(id=k,name=j['name'],state=state,error=err,meta=bool(s and s.has_metadata),
                  partial=partial,size=size,received=received,eta=eta,
                  stalled=max(0,int(now-stall.since)) if stall else 0,
                  retries=stall.retries if stall else 0,
                  retryIn=max(0,math.ceil(stall.next-now)) if stall and self._can_retry(k) else None,
                  progress=progress,down=s.download_payload_rate if s else 0,
                  up=s.upload_payload_rate if s else 0,seeds=s.num_seeds if s else 0,
                  peers=s.num_peers if s else 0,known=s.list_peers if s else 0,
                  copies=round(s.distributed_copies,2) if s and s.has_metadata else -1,added=j['added']))
            return dict(tasks=rows,nodes=self.nodes,port=self.session.listen_port() if self.session else 0)

    def _handle(self,k):
        if k not in self.handles:
            raise ValueError('任务不存在或加载失败')
        return self.handles[k]

    def details(self,k):
        with self.lock:
            h=self._handle(k)
            info=h.torrent_file()
            files=[]
            if info:
                fs=info.layout()
                done=h.file_progress()
                priorities=self.jobs[k].get('priorities') or h.get_file_priorities()
                for i in range(fs.num_files()):
                    if fs.file_flags(i) & (fs.flag_pad_file|fs.flag_symlink):
                        continue
                    name=fs.file_path(i)
                    files.append(dict(i=i,name=name,size=fs.file_size(i),received=done[i],
                                      priority=priorities[i] if i<len(priorities) else 4,
                                      media=Path(name).suffix.lower() in MEDIA))
            return dict(files=files,trackers=len(h.trackers()),webseeds=len(h.url_seeds()),
                partial=bool(self.jobs[k].get('partial')),
                private=bool(info and info.priv()),folder=self.jobs[k]['path'],magnet=lt.make_magnet_uri(h))

    def act(self,k,action,link=''):
        with self.lock:
            if action=='remove' and k in self.jobs:
                if k in self.handles:
                    self._forget_media(self.handles[k])
                    self.session.remove_torrent(self.handles.pop(k))
                del self.jobs[k]
                self.errors.pop(k,None)
                self.pending.discard(k)
                self.save_again.discard(k)
                self.adjusting.discard(k)
                self.private.discard(k)
                self.stalls.pop(k,None)
                self.last_refresh.pop(k,None)
                self.last_scan.pop(k,None)
                self.ready.discard(k)
                save_json(self.file,self.jobs)
                for ext in ('.start','.fast'):
                    (self.state/(k+ext)).unlink(missing_ok=True)
                return '已移除任务，下载文件保留在磁盘上'
            h=self._handle(k)
            j=self.jobs[k]
            msg='已更新'
            if action=='pause':
                self.stalls.pop(k,None)
                h.pause()
                j['paused']=True
                self._request_save(k,h)
                msg='已暂停'
            elif action in ('resume','recheck'):
                self.stalls.pop(k,None)
                self.errors.pop(k,None)
                j.update(paused=False,done=False)
                h.clear_error()
                if action=='recheck':
                    self._forget_media(h)
                    h.force_recheck()
                h.resume()
                msg='已开始校验' if action=='recheck' else '已继续下载'
            elif action=='refresh':
                info=h.torrent_file()
                if time.monotonic()-self.last_refresh.get(k,-100)<30:
                    raise ValueError('刚刚已刷新，请稍后再试')
                if not info or not info.priv():
                    h.force_dht_announce()
                    if info and self.cfg['extra']:
                        self._trackers(h)
                h.force_reannounce()
                self.last_refresh[k]=time.monotonic()
                if k in self.stalls:
                    self.stalls[k].next=self.last_refresh[k]+RETRY_DELAYS[0]
                msg='已请求重新发现节点，Tracker 可能限制刷新频率'
            elif action=='public':
                info=h.torrent_file()
                if info and info.priv():
                    raise ValueError('不能向私有任务添加公共 Tracker')
                self._trackers(h)
                h.force_reannounce()
                self._request_save(k,h)
                msg='已请求公共 Tracker 查找更多节点'
            elif action in ('priority','select'):
                info=h.torrent_file()
                if not info:
                    raise ValueError('请等待文件列表加载完成')
                fs=info.layout()
                count=fs.num_files()
                plan=list(j.get('priorities') or h.get_file_priorities())
                plan.extend([4]*(count-len(plan)))
                if action=='priority':
                    i=int(link)
                    if i<0 or i>=count or fs.file_flags(i)&(fs.flag_pad_file|fs.flag_symlink):
                        raise ValueError('文件索引无效')
                    if not plan[i]:
                        raise ValueError('请先勾选此文件再调整优先级')
                    reset=plan[i]==7
                    plan[i]=4 if reset else 7
                    msg='已恢复普通优先级' if reset else '将优先下载此文件'
                else:
                    if not isinstance(link,list) or not link:
                        raise ValueError('请至少选择一个文件')
                    if len(link)>count or any(type(i) is not int or not 0<=i<count
                            or fs.file_flags(i)&(fs.flag_pad_file|fs.flag_symlink) for i in link):
                        raise ValueError('文件索引无效，请重新打开文件列表')
                    wanted=set(link)
                    plan=[(plan[i] or 4) if i in wanted else 0 for i in range(count)]
                    msg='已更新选择，共下载 '+str(len(wanted))+' 个文件'
                choice=file_plan(info,plan)
                old=j.get('priorities') or h.get_file_priorities()
                expand=any(p and i<len(old) and not old[i] for i,p in enumerate(choice['priorities']))
                h.clear_piece_deadlines()
                h.prioritize_files(choice['priorities'])
                j.update(choice)
                self.adjusting.add(k)
                self.stalls.pop(k,None)
                if expand and j['done'] and not j['paused']:
                    j['done']=False
                    h.resume()
                self._request_save(k,h)
            elif action=='seed':
                info=h.torrent_file()
                if not info or info.priv():
                    raise ValueError('请先取得公开种子的文件信息')
                h.add_url_seed(validate_http(link.strip()))
                self._request_save(k,h)
                msg='已添加 HTTP 镜像，数据将按种子校验'
            elif action=='open':
                folder=Path(j['path'])
                if not folder.is_dir():
                    raise ValueError('未找到下载目录')
                os.startfile(str(folder))
                return '已打开目录'
            else:
                raise ValueError('操作无效')
            save_json(self.file,self.jobs)
            return msg

    def _forget_media(self,h):
        # Called under self.lock when removing a job or checking it again.
        for table in (self.blocks,self.reading,self.deadlines):
            for key in [key for key in table if key[0]==h]:
                value=table.pop(key)
                if table is self.blocks:
                    self.cache_size-=len(value)

    def _read_piece(self,h,n,size,ready):
        # Only request pieces already verified by libtorrent. They may still
        # reside in its write cache, so reading the file directly is unsafe.
        key=(h,n)
        until=time.monotonic()+12
        while not self.end.is_set() and time.monotonic()<until:
            with self.lock:
                session=self.session
                if not session or not h.is_valid():
                    raise OSError('播放任务已结束')
                if key not in self.blocks:
                    self._alerts()
                # Browser probes and parallel byte ranges share disk reads.
                # Limit speculative reads globally, including concurrent players.
                if ready or (key not in self.blocks and key not in self.reading):
                    now=time.monotonic()
                    for old in [x for x,v in self.reading.items() if now-v[0]>12]:
                        self.reading.pop(old)
                    queued=sum(v[1] for v in self.reading.values())
                    for target in (n,*ready):
                        request=(h,target)
                        if request in self.blocks or request in self.reading:
                            continue
                        # A single oversized piece can still be served on demand.
                        if self.reading and (len(self.reading)>=48 or queued+size>8*1024*1024):
                            break
                        h.read_piece(target)
                        self.reading[request]=(now,size)
                        queued+=size
                    ready=()
                buf=self.blocks.get(key)
                if buf is not None:
                    if not buf:
                        self.blocks.pop(key)
                        raise OSError('读取媒体分片失败')
                    self.blocks.move_to_end(key)
                    return buf
            # Wake on disk completion rather than sleeping for every piece.
            # The short timeout also handles another reader consuming the alert.
            session.wait_for_alert(10)
        with self.lock:
            self.reading.pop(key,None)
        raise TimeoutError('读取文件超时')

    def media(self,k,i):
        with self.lock:
            h=self._handle(k)
            ti=h.torrent_file()
            if not ti or not 0<=i<ti.num_files():
                raise ValueError('暂时无法读取文件列表')
            fs=ti.layout()
            root=Path(self.jobs[k]['path']).resolve()
            file=(root/fs.file_path(i)).resolve()
            mime=MEDIA.get(file.suffix.lower())
            if not file.is_relative_to(root) or fs.file_flags(i)&(fs.flag_symlink|fs.flag_pad_file) or not mime:
                raise ValueError('只允许播放此任务中的媒体文件')
            length=fs.file_size(i)
            if not h.file_priority(i) and h.file_progress(lt.torrent_handle.piece_granularity)[i]<length:
                raise ValueError('请先在文件列表勾选这个文件并应用选择')
            offset=fs.file_offset(i)
            piece=ti.piece_length()
        def stream(start,end,disconnected=None):
            if not 0<=start<=end<length:
                raise ValueError('播放范围无效')
            final=(offset+end)//piece
            pos=start
            ahead=max(1,min(40,6*1024*1024//piece))
            batch=max(1,min(20,4*1024*1024//piece))
            reader=object()
            reserved=set()
            verified=set()
            planned=-1
            queued=-1
            def release(m):
                key=(h,m)
                owners=self.deadlines.get(key)
                if owners is not None:
                    owners.discard(reader)
                    if not owners:
                        del self.deadlines[key]
                        if h.is_valid() and not h.have_piece(m):
                            h.reset_piece_deadline(m)
            try:
                while pos<=end and not self.end.is_set():
                    n,local=divmod(offset+pos,piece)
                    if planned<final and planned-n<ahead//2:
                        with self.lock:
                            if self.handles.get(k)!=h or not h.is_valid():
                                raise OSError('播放任务已结束')
                            for m in range(max(n,planned+1),min(n+ahead,final+1)):
                                if h.have_piece(m):
                                    verified.add(m)
                                else:
                                    if not h.file_priority(i):
                                        raise OSError('文件已取消选择')
                                    owners=self.deadlines.setdefault((h,m),set())
                                    if not owners or m==n:
                                        h.set_piece_deadline(m,150*(m-n))
                                    owners.add(reader)
                                    reserved.add(m)
                                planned=m
                    until=time.monotonic()+100
                    while n not in verified and not h.have_piece(n):
                        if disconnected and disconnected():
                            return
                        if self.end.wait(.05) or time.monotonic()>until or h.status(0).paused:
                            raise TimeoutError('等待分片超时')
                        if not h.file_priority(i):
                            raise OSError('文件已取消选择')
                    if n in reserved:
                        with self.lock:
                            release(n)
                            reserved.remove(n)
                    verified.discard(n)
                    ready=[]
                    if queued<n:
                        queued=n
                        for m in range(n+1,min(planned+1,n+batch)):
                            if m not in verified and not h.have_piece(m):
                                break
                            verified.add(m)
                            ready.append(m)
                            queued=m
                    buf=self._read_piece(h,n,piece,ready)
                    block=buf[local:local+end+1-pos]
                    if not block:
                        raise OSError('分片暂不可读')
                    pos+=len(block)
                    yield block
            finally:
                # A seek abandons a range. Drop only this reader's deadlines.
                with self.lock:
                    for m in reserved:
                        release(m)
        return length,mime,stream

    def close(self):
        self.end.set()
        self.worker.join(3)
        with self.lock:
            if not self.session:
                return
            self._alerts()
            self.session.pause()
            # A verified piece may still be queued for writing when the user
            # exits during playback. Wait for disk completion before asking for
            # a fresh snapshot, even if the pause itself had requested a save.
            flushing={h for h in self.handles.values() if h.status().has_metadata}
            for h in flushing:
                h.flush_cache()
            deadline=time.monotonic()+2
            while (flushing or self.pending) and time.monotonic()<deadline:
                self._alerts(flushing)
                if flushing or self.pending:
                    time.sleep(.025)
            for k,h in self.handles.items():
                self._request_save(k,h)
            until=time.monotonic()+4
            while self.pending and time.monotonic()<until:
                self._alerts()
                time.sleep(.04)
            self.handles.clear()
            self.session=None

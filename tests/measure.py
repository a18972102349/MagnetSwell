from pathlib import Path
import tempfile, sys, statistics, time, shutil, importlib
work=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(work/'app'))
sys.path.insert(0,str(work/'fixture'))
import seed
video=seed.VIDEO.read_bytes()
first,millis,seek=[],[],[]
def bench(name,iters):
    m=importlib.import_module(name)
    with tempfile.TemporaryDirectory(dir=work/'tests') as temp:
        root=Path(temp)
        tid=m.parse_source(data=seed.TORRENT.read_bytes())
        k=str(tid.ti.info_hashes().v1)
        shutil.copytree(seed.MEDIA.parent,root/('CY-'+k[:12]))
        e=m.Engine(root,dict(folder=str(root),up=0,down=0,connections=28,extra=False),True)
        try:
            e.add(tid)
            until=time.monotonic()+10
            while not e.handles[k].status().is_seeding:
                assert time.monotonic() < until
                time.sleep(.02)
            h=e.handles[k]
            h.pause()
            time.sleep(.15)
            def clear():
                with e.lock:
                    e._alerts()
                    e.blocks.clear()
                    e.cache_size=0
            def read(a,b):
                t=time.perf_counter()
                parts=e.media(k,1)[2](a,b)
                head=next(parts)
                t0=time.perf_counter()
                data=head+b''.join(parts)
                t1=time.perf_counter()
                assert data==video[a:b+1]
                return (t0-t)*1000, (t1-t)*1000
            for t in range(iters):
                clear()
                f,d=read(0,len(video)-1)
                first.append(f)
                millis.append(d)
                for i in range(5):
                    clear()
                    a=((i*127+5*t)*16384+559)%(len(video)-65536)
                    seek.append(read(a,a+65535)[1])
            for key,arr in zip(('First','All','Seek'),(first,millis,seek)):
                print(name,key,'n=',len(arr),'median=',round(statistics.median(arr),3),'min=',round(min(arr),3),'max=',round(max(arr),3),'ms',flush=True)
        finally:
            e.close()
bench('engine',5)

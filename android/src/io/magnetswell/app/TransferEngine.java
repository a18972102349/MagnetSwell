package io.magnetswell.app;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import org.libtorrent4j.*;
import org.libtorrent4j.alerts.*;
import org.libtorrent4j.swig.*;

/** Calls changing the queue run on a single executor. No Activity references in the engine. */
final class TransferEngine {
    static final String[] EXTRA = {"udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce","udp://tracker.torrent.eu.org:451/announce",
        "udp://tracker.dler.org:6969/announce"};
    static final class Item {
        final String path;
        final long size,offset;
        final int index;
        final boolean skip;
        Item(FileStorage f, int i, File root) throws IOException {
            index=i; size=f.fileSize(i); offset=f.fileOffset(i); path=f.filePath(i);
            skip=f.padFileAt(i) || size==0;
            if (size<0 || offset<0 || path.isEmpty() || f.fileAbsolutePath(i) ||
                f.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).non_zero()) throw new IOException("种子包含不支持的特殊路径");
            locate(root);
        }
        File locate(File root) throws IOException {
            File v=new File(root,path);
            if (!v.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator) ||
                Files.isSymbolicLink(v.toPath())) throw new IOException("文件不在任务目录内");
            return v;
        }
        String name(){return new File(path).getName();}
    }
    static final class Job {
        final String id;
        final File folder;
        final long created;
        final String uri;
        volatile String title, error="",phase="准备中";
        volatile boolean paused, complete, choose, waitingNetwork;
        volatile long total,done,rate;
        volatile int peers,seeds;
        volatile Item[] items={};
        volatile BitSet selected;
        volatile TorrentHandle handle;
        volatile int pieceBytes;
        boolean privateTorrent,addedTrackers;
        long savedAt,lastMove,notBefore;
        Job(Properties p,File base) {
            id=p.getProperty("id"); uri=p.getProperty("link","");
            title=p.getProperty("title",id); folder=new File(base,id);
            created=Long.parseLong(p.getProperty("created",""+System.currentTimeMillis()));
            paused=Boolean.parseBoolean(p.getProperty("paused"));
            choose=Boolean.parseBoolean(p.getProperty("choose"));
            complete=Boolean.parseBoolean(p.getProperty("complete"));
            done=Long.parseLong(p.getProperty("done","0")); total=Long.parseLong(p.getProperty("total","0"));
            if(p.containsKey("selected")) selected=BitSet.valueOf(Base64.getDecoder().decode(p.getProperty("selected")));
            if(complete) phase="已完成"; else if(paused) phase="已暂停";
        }
        boolean active(){return !paused&&!complete&&!waitingNetwork&&error.isEmpty();}
        String status(){return !error.isEmpty()?error:complete?"已完成":choose&&items.length>0?"待选择文件":paused?"已暂停":waitingNetwork?"等待可用网络":phase;}
        boolean picked(int i){return selected!=null&&selected.get(i);}
        int percent(){return complete?100:total<=0?0:(int)Math.min(99,done*100.0/total);}
    }

    private final File meta,base;
    final List<Job> queue = new CopyOnWriteArrayList<>();
    private SessionManager session;
    private volatile StreamServer streams;
    volatile boolean online=true,boost=true;
    volatile int nodes;
    final boolean testing;
    TransferEngine(File meta, File base,boolean testing) {
        this.meta=meta;this.base=base;this.testing=testing;
    }
    private static void write(File f,byte[] data) throws IOException {
        File temp=new File(f+".tmp");
        try(FileOutputStream out=new FileOutputStream(temp)){out.write(data);out.getFD().sync();}
        Files.move(temp.toPath(),f.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
    private File data(Job j,String ext){return new File(meta,j.id+ext);}
    private void save(Job j) throws IOException {
        Properties p=new Properties();
        p.setProperty("id",j.id);p.setProperty("title",j.title);p.setProperty("link",j.uri);
        p.setProperty("created",""+j.created);p.setProperty("paused",""+j.paused);
        p.setProperty("complete",""+j.complete);p.setProperty("choose",""+j.choose);
        p.setProperty("done",""+j.done);p.setProperty("total",""+j.total);
        if(j.selected!=null)p.setProperty("selected",Base64.getEncoder().encodeToString(j.selected.toByteArray()));
        ByteArrayOutputStream b=new ByteArrayOutputStream();p.store(b,null);write(data(j,".job"),b.toByteArray());
    }
    void load() throws IOException {
        if(!meta.isDirectory()&&!meta.mkdirs() || !base.isDirectory()&&!base.mkdirs())throw new IOException("无法创建本机下载目录");
        File[] files=meta.listFiles((d,s)->s.matches("[a-fA-F0-9]{40}\\.job"));
        if(files==null)return;
        List<Job> jobs=new ArrayList<>();
        for(File f:files)try(InputStream in=new FileInputStream(f)){
            Properties p=new Properties();p.load(in);
            if(!f.getName().equals(p.getProperty("id")+".job"))continue;
            Job j=new Job(p,base);
            if(j.complete || j.paused || data(j,".resume").isFile() || data(j,".torrent").isFile()){
                try{
                    AddTorrentParams a=parameters(j);
                    TorrentInfo info=a.getTorrentInfo();
                    if(info==null && data(j,".torrent").exists())info=new TorrentInfo(data(j,".torrent"));
                    if(info!=null&&info.isValid()) describe(j,info);
                    if(j.complete) {
                        if(j.items.length==0) throw new IOException();
                        for(Item i:j.items)if(j.picked(i.index)&&i.locate(j.folder).length()!=i.size)throw new IOException();
                    }
                }catch(Exception ignored){j.complete=false; j.paused=true;j.error="请继续任务以重新校验";}
            }
            if(!j.paused&&!j.complete){j.paused=true;j.phase="已暂停";}
            jobs.add(j);
        }catch(Exception ignored){}
        jobs.sort((a,b)->Long.compare(b.created,a.created));queue.addAll(jobs);
    }
    private void start() {
        if(session!=null)return;
        SettingsPack sp=new SettingsPack().connectionsLimit(160).maxPeerlistSize(1000).uploadRateLimit(512*1024);
        sp.setEnableDht(!testing);sp.setEnableLsd(false);sp.setMaxMetadataSize(12*1024*1024);
        sp.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(),false);
        sp.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(),false);
        sp.setBoolean(settings_pack.bool_types.ssrf_mitigation.swigValue(),true);
        sp.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(),true);
        sp.setBoolean(settings_pack.bool_types.validate_https_trackers.swigValue(),true);
        sp.setString(settings_pack.string_types.user_agent.swigValue(),"MagnetSwell/2.0");
        sp.listenInterfaces(testing?"127.0.0.1:0":"0.0.0.0:0,[::]:0");
        SessionParams params=new SessionParams(sp);
        params.setPosixDiskIO();
        SessionManager sm=new SessionManager();
        sm.addListener(new AlertListener(){
            public int[] types(){return new int[]{AlertType.SAVE_RESUME_DATA.swig()};}
            public void alert(Alert<?> alert){
                if(!(alert instanceof SaveResumeDataAlert))return;
                SaveResumeDataAlert saved=(SaveResumeDataAlert)alert;
                try{
                    TorrentHandle h=saved.handle();
                    for(Job j:queue) if(h.equals(j.handle)){
                        byte[] b=AddTorrentParams.writeResumeDataBuf(saved.params());
                        if(b!=null && b.length>0) synchronized(j) {
                            if(queue.contains(j))write(data(j,".resume"),b);
                        }
                        break;
                    }
                }catch(Exception ignored){}
            }
        });
        sm.start(params);session=sm;
    }
    static String hash(InfoHash ih) {
        if(!ih.hasV1()&&!ih.hasV2())throw new IllegalArgumentException("无效的 BT 哈希");
        return (ih.hasV1()?ih.getV1():ih.getBest()).toHex().toLowerCase(Locale.US);
    }
    Job add(String magnet,byte[] raw,String title,boolean choose) throws Exception {
        AddTorrentParams p; String id; TorrentInfo ti=null;
        if(raw!=null){
            ti=new TorrentInfo(raw);if(!ti.isValid()) throw new IOException("种子内容无效");
            p=new AddTorrentParams();p.setTorrentInfo(ti); id=hash(ti.infoHashes());title=ti.name();
        } else {
            p=AddTorrentParams.parseMagnetUri(magnet);id=hash(p.getInfoHashes());
            if(title.isEmpty())title=p.getName();
        }
        for(Job old:queue)if(old.id.equals(id))throw new IOException("任务已存在，请到下载页查看");
        Properties prop=new Properties();prop.setProperty("id",id);prop.setProperty("link",raw!=null?"":magnet);
        prop.setProperty("title",title==null||title.isEmpty()?id:title);prop.setProperty("choose",""+choose);
        Job j=new Job(prop,base);
        if(!j.folder.isDirectory()&&!j.folder.mkdirs())throw new IOException("无法创建任务目录");
        if(ti!=null){describe(j,ti);write(data(j,".torrent"),raw);}
        if(choose&&ti!=null)j.paused=true;
        j.waitingNetwork=!online;
        save(j);queue.add(0,j);
        if(j.active())attach(j,p);
        return j;
    }
    private AddTorrentParams parameters(Job j) throws Exception {
        File f=data(j,".resume");
        if(f.isFile()&&f.length()<32*1024*1024)try{
            error_code ec=new error_code();
            AddTorrentParams p=new AddTorrentParams(libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(Files.readAllBytes(f.toPath())),ec));
            if(ec.value()==0&&p.getTorrentInfo()!=null&&hash(p.getTorrentInfo().infoHashes()).equals(j.id))return p;
        }catch(Exception ignored){}
        if(!j.uri.isEmpty())return AddTorrentParams.parseMagnetUri(j.uri);
        AddTorrentParams p=new AddTorrentParams();p.setTorrentInfo(new TorrentInfo(data(j,".torrent")));return p;
    }
    private void describe(Job j,TorrentInfo ti)throws IOException{
        FileStorage fs=ti.files();int n=fs.numFiles();
        if(n<1 || n>20000 || ti.pieceLength()<=0)throw new IOException("不支持空种子或超过两万个文件的任务");
        Item[] list=new Item[n];BitSet set=j.selected==null?new BitSet():(BitSet)j.selected.clone();
        long size=0;
        for(int k=0;k<n;k++){
            Item item=list[k]=new Item(fs,k,j.folder);
            if(item.skip)set.clear(k);else if(j.selected==null)set.set(k);
            if(set.get(k))size+=item.size;
        }
        if(size==0)throw new IOException("种子没有可下载文件");
        j.total=size;j.selected=set;j.title=ti.name();j.pieceBytes=ti.pieceLength();j.privateTorrent=ti.isPrivate();j.items=list;
    }
    private Priority[] priorities(Job j) {
        Priority[] pr=new Priority[j.items.length];for(int i=0;i<pr.length;i++)pr[i]=j.picked(i)?Priority.DEFAULT:Priority.IGNORE;
        return pr;
    }
    private void attach(Job j,AddTorrentParams p)throws Exception{
        start();
        if(p==null)p=parameters(j);
        p.setSavePath(j.folder.getAbsolutePath());
        if(j.items.length==0&&p.getTorrentInfo()!=null)describe(j,p.getTorrentInfo());
        if(j.items.length>0){
            // A metadata-only resume can carry an all-IGNORE piece map overriding file selection.
            p.piecePriorities(new Priority[0]);
            p.filePriorities(priorities(j));
        }
        torrent_flags_t ignore=TorrentFlags.AUTO_MANAGED.or_(TorrentFlags.PAUSED).or_(TorrentFlags.UPLOAD_MODE)
           .or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD).or_(TorrentFlags.SEQUENTIAL_DOWNLOAD);
        torrent_flags_t fl=p.getFlags().and_(ignore.inv()).or_(TorrentFlags.DUPLICATE_IS_ERROR);
        if(j.items.length==0)fl=fl.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
        p.setFlags(fl);
        error_code ec=new error_code();
        torrent_handle raw=session.swig().add_torrent(p.swig(),ec);
        if(ec.value()!=0 || raw==null || !raw.is_valid()){j.error="无法启动任务，请检查链接或重复的种子";return;}
        j.handle=new TorrentHandle(raw); j.addedTrackers=false;j.lastMove=System.currentTimeMillis();
        j.notBefore=j.lastMove+1800;
        if(j.items.length>0){
            j.handle.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
            j.handle.prioritizeFiles(priorities(j));
        }
        j.handle.resume();
        if(j.choose&&j.items.length>0)pause(j);
    }
    private void resumeData(Job j){
        if(j.handle!=null&&j.handle.isValid()&&j.items.length>0)
            j.handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE));
    }
    void pause(Job j)throws IOException {
        j.paused=true;j.rate=0;j.peers=0;j.seeds=0;
        if(j.handle!=null){j.handle.pause();resumeData(j);}
        save(j);
    }
    void resume(Job j)throws Exception{
        j.error="";j.paused=false;j.complete=false;j.waitingNetwork=!online;j.phase="准备中";
        if(online){
            if(j.handle==null)attach(j,null);
            else{j.handle.resume();j.lastMove=System.currentTimeMillis();j.notBefore=j.lastMove+1600;announce(j);}
        }
        save(j);
    }
    void select(Job j,BitSet files)throws Exception{
        BitSet set=(BitSet)files.clone();long total=0;
        for(Item item:j.items){if(item.skip)set.clear(item.index);if(set.get(item.index))total+=item.size;}
        if(total<=0)throw new IOException("请至少选择一个文件");
        j.selected=set;j.total=total;j.done=0;j.choose=false;
        if(j.handle!=null){j.handle.clearPieceDeadlines();j.handle.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);j.handle.prioritizeFiles(priorities(j));}
        resume(j);
    }
    void announce(Job j){
        if(j.handle==null||!j.active())return;
        j.handle.forceReannounce();
        if(!j.privateTorrent&&!testing)j.handle.forceDHTAnnounce();
        j.lastMove=System.currentTimeMillis();
    }
    void remove(Job j,boolean delete)throws Exception{
        synchronized(j){
            queue.remove(j);
            if(j.handle!=null){j.handle.pause();session.remove(j.handle);j.handle=null;}
            for(String ext:new String[]{".job",".resume",".torrent"})Files.deleteIfExists(data(j,ext).toPath());
            if(delete && j.folder.isDirectory() && j.folder.getCanonicalFile().getParentFile().equals(base.getCanonicalFile()))erase(j.folder);
        }
    }
    private void erase(File f)throws IOException{
        if(!Files.isSymbolicLink(f.toPath())&&f.isDirectory()){
            File[] entries=f.listFiles();if(entries!=null) for(File child:entries)erase(child);
        }
        Files.deleteIfExists(f.toPath());
    }
    void tick(){
        long now=System.currentTimeMillis();
        for(Job j:queue)try {
            if(j.paused||j.complete||!j.error.isEmpty())continue;
            if(!online){
                if(!j.waitingNetwork&&j.handle!=null){j.handle.pause();resumeData(j);}
                j.waitingNetwork=true;j.rate=0;continue;
            }
            if(j.waitingNetwork){j.waitingNetwork=false;resume(j);}
            if(j.handle==null)attach(j,null);
            TorrentHandle h=j.handle;
            if(h==null)continue;
            TorrentStatus st=h.status(true);
            if(st.errorCode().getValue()!=0){j.error="下载出错 · "+st.errorCode().getMessage();pause(j);continue;}
            j.peers=st.numPeers();j.seeds=st.numSeeds();j.rate=st.downloadPayloadRate();
            if(j.done!=st.totalWantedDone())j.lastMove=now;
            if(now-j.lastMove>180000)announce(j);
            if(!st.hasMetadata()){j.phase="正在获取文件列表";continue;}
            if(j.items.length==0){
                TorrentInfo info=h.torrentFile();if(info==null)continue;
                describe(j,info);h.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
                if(j.choose) {pause(j);continue;}
                h.prioritizeFiles(priorities(j));j.notBefore=now+2000;save(j);resumeData(j);continue;
            }
            if(!j.addedTrackers && boost&&!testing&&!j.privateTorrent){
                for(String url:EXTRA)h.addTracker(new AnnounceEntry(url));
                j.addedTrackers=true;announce(j);
            }
            boolean checking=st.state()==TorrentStatus.State.CHECKING_FILES||st.state()==TorrentStatus.State.CHECKING_RESUME_DATA;
            j.phase=checking?"正在校验":j.rate>0?"下载中":j.peers>0?"已连接节点":"正在寻找节点";
            if(!checking&&now>j.notBefore){
                if(st.totalWanted()==0 && j.total>0){
                    h.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
                    h.prioritizeFiles(priorities(j));j.notBefore=now+2000;continue;
                }
                j.done=Math.min(j.total,st.totalWantedDone());
                if(st.isFinished()&&st.totalWanted()>0&&j.done>=j.total){
                    j.complete=true;pause(j);continue;
                }
            }
            if(now-j.savedAt>30000){j.savedAt=now;save(j);resumeData(j);}
        }catch(Exception e){j.error=e instanceof IOException?e.getMessage():"任务异常，请重试";try{pause(j);}catch(Exception ignored){}}
        nodes=session==null?0:(int)session.dhtNodes();
    }
    String stream(Job j,Item item,String mime)throws IOException{
        if(streams==null)streams=new StreamServer();
        final TorrentHandle h=j.handle;
        if(h==null||!j.picked(item.index)||!j.active())throw new IOException("请先恢复该文件的下载");
        h.clearPieceDeadlines();
        return streams.open(item.locate(j.folder),item.size,mime,(offset,count)->{
            long end=System.currentTimeMillis()+65000;
            int first=(int)((item.offset+offset)/j.pieceBytes);
            int last=(int)((item.offset+offset+count-1)/j.pieceBytes);
            int max=(int)((item.offset+item.size-1)/j.pieceBytes);
            for(int k=first;k<=last;k++){
                if(j.handle!=h || !h.isValid())return false;
                if(!h.havePiece(k)){
                    for(int a=k;a<=Math.min(k+10,max);a++)if(!h.havePiece(a))h.setPieceDeadline(a,(a-k)*180);
                    while(j.active()&&j.handle==h&&!h.havePiece(k)){
                        if(System.currentTimeMillis()>end||Thread.currentThread().isInterrupted())return false;
                        try{Thread.sleep(120);}catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
                    }
                    if(j.handle!=h||!h.havePiece(k))return false;
                }
            }
            return true;
        });
    }
    void shutdown(){
        if(streams!=null){try{streams.close();}catch(Exception ignored){}streams=null;}
        for(Job j:queue)if(j.handle!=null)try{pause(j);}catch(Exception ignored){}
        if(session!=null){session.stop();session=null;}for(Job j:queue)j.handle=null;
    }
}

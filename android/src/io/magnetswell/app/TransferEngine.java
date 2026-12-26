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
    private static final long[] RETRIES={30_000,60_000,120_000,240_000,480_000,900_000};
    private static long clock(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}
    // StateUpdateAlert owns the native status vector until the listener returns.
    // Only these Java values may cross over to the service's serial executor.
    private static final class Snapshot {
        final TorrentHandle owner;
        final long time,payload,verified,wanted;
        final int peers,seeds,rate;
        final boolean metadata,checking,finished;
        final String error;
        Snapshot(TorrentHandle owner,TorrentStatus st){
            this.owner=owner;time=clock();
            payload=st.totalPayloadDownload();verified=st.totalWantedDone();wanted=st.totalWanted();
            peers=st.numPeers();seeds=st.numSeeds();rate=st.downloadPayloadRate();
            metadata=st.hasMetadata();finished=st.isFinished();
            TorrentStatus.State state=st.state();
            checking=state==TorrentStatus.State.CHECKING_FILES||state==TorrentStatus.State.CHECKING_RESUME_DATA;
            error=st.errorCode().getValue()==0?"":"下载出错 · "+st.errorCode().getMessage();
        }
    }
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
        private volatile Snapshot snapshot;
        private long requestedAt,watchFrom;
        private volatile long finishingAt;
        private volatile boolean flushed;
        private boolean delayed;
        volatile int pieceBytes;
        volatile int trackerCount,webSeedCount,retries;
        volatile boolean publicMagnet,privateTorrent;
        volatile String diagnosis="",v1Hash="",v2Hash="";
        final Set<String> extraTrackers=new LinkedHashSet<>(), extraSeeds=new LinkedHashSet<>(), extraPeers=new LinkedHashSet<>();
        boolean supplemented;
        long savedAt,lastMove,notBefore,retryAt,lastAnnounce,lastBytes,lastVerified;
        private static void readHints(Set<String> out,Properties props,String key){
            for(String s:props.getProperty(key,"").split("\n"))if(!s.isEmpty())out.add(s);
        }
        Job(Properties p,File base) {
            id=p.getProperty("id"); uri=p.getProperty("link","");
            title=p.getProperty("title",id); folder=new File(base,id);
            created=Long.parseLong(p.getProperty("created",""+System.currentTimeMillis()));
            paused=Boolean.parseBoolean(p.getProperty("paused"));
            choose=Boolean.parseBoolean(p.getProperty("choose"));
            complete=Boolean.parseBoolean(p.getProperty("complete"));
            done=Long.parseLong(p.getProperty("done","0")); total=Long.parseLong(p.getProperty("total","0"));
            publicMagnet=Boolean.parseBoolean(p.getProperty("publicMagnet"));
            readHints(extraTrackers,p,"trackers");
            readHints(extraSeeds,p,"webSeeds");
            readHints(extraPeers,p,"peerHints");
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
    private final Map<TorrentHandle,Job> subscriptions=new ConcurrentHashMap<>();
    private static final long STALE_MS=8_000;
    private long dhtSavedAt,lastReopen;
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
        p.setProperty("publicMagnet",""+j.publicMagnet);
        p.setProperty("trackers",String.join("\n",j.extraTrackers));
        p.setProperty("webSeeds",String.join("\n",j.extraSeeds));
        p.setProperty("peerHints",String.join("\n",j.extraPeers));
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
            if(!j.uri.isEmpty())identify(j,AddTorrentParams.parseMagnetUri(j.uri).getInfoHashes());
            if(j.complete || j.paused || data(j,".resume").isFile() || data(j,".torrent").isFile()){
                try{
                    AddTorrentParams a=parameters(j);
                    TorrentInfo info=a.getTorrentInfo();
                    if(info!=null&&info.isValid()) describe(j,info);
                    counts(j,a);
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
        SettingsPack sp=new SettingsPack().connectionsLimit(220).maxPeerlistSize(1600).uploadRateLimit(512*1024);
        sp.setEnableDht(!testing);sp.setEnableLsd(false);sp.setMaxMetadataSize(12*1024*1024);
        sp.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(),false);
        sp.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(),false);
        sp.setBoolean(settings_pack.bool_types.ssrf_mitigation.swigValue(),true);
        sp.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(),true);
        sp.setBoolean(settings_pack.bool_types.use_dht_as_fallback.swigValue(),false);
        sp.setInteger(settings_pack.int_types.connection_speed.swigValue(),35);
        sp.setInteger(settings_pack.int_types.min_reconnect_time.swigValue(),20);
        sp.setInteger(settings_pack.int_types.max_web_seed_connections.swigValue(),5);
        sp.setInteger(settings_pack.int_types.urlseed_wait_retry.swigValue(),45);
        if(testing)sp.setDhtBootstrapNodes("");
        sp.setBoolean(settings_pack.bool_types.validate_https_trackers.swigValue(),true);
        sp.setString(settings_pack.string_types.user_agent.swigValue(),"MagnetSwell/2.1");
        sp.listenInterfaces(testing?"127.0.0.1:0":"0.0.0.0:0,[::]:0");
        SessionParams params=new SessionParams(sp);
        File cache=new File(meta,"dht.cache");
        if(!testing && cache.isFile() && cache.length()<1024*1024
                && System.currentTimeMillis()-cache.lastModified()<7*86_400_000L)try{
            // Restore only DHT routing data. Never load connection or rate settings from disk.
            SessionParams prior=new SessionParams(cache);
            params.swig().setDht_state(prior.swig().getDht_state());
        }catch(Exception ignored){}
        dhtSavedAt=clock();
        // Allow libtorrent to select its threaded disk backend on supported
        // 64-bit targets. It falls back to POSIX where mmap is unavailable.
        params.setDefaultDiskIO();
        SessionManager sm=new SessionManager();
        sm.addListener(new AlertListener(){
            public int[] types(){return new int[]{AlertType.SAVE_RESUME_DATA.swig(),AlertType.STATE_UPDATE.swig(),AlertType.TORRENT_PAUSED.swig()};}
            public void alert(Alert<?> alert){
                if(alert instanceof TorrentPausedAlert){
                    Job j=subscriptions.get(((TorrentPausedAlert)alert).handle());
                    // libtorrent posts this only after outstanding I/O is done
                    // and the torrent's file handles have been closed.
                    if(j!=null&&j.finishingAt!=0)j.flushed=true;
                    return;
                }
                if(alert instanceof StateUpdateAlert){
                    torrent_status_vector rows=((StateUpdateAlert)alert).swig().getStatus();
                    for(int i=0;i<rows.size();i++){
                        torrent_status row=rows.get(i);
                        TorrentHandle key=new TorrentHandle(row.getHandle());
                        Job j=subscriptions.get(key);
                        if(j==null||!j.active())continue;
                        TorrentHandle owner=j.handle;
                        if(owner!=null&&owner.equals(key))j.snapshot=new Snapshot(owner,new TorrentStatus(row));
                    }
                    return;
                }
                if(!(alert instanceof SaveResumeDataAlert))return;
                SaveResumeDataAlert saved=(SaveResumeDataAlert)alert;
                try{
                    TorrentHandle h=saved.handle();
                    for(Job j:queue) if(h.equals(j.handle)){
                        byte[] b=AddTorrentParams.writeResumeDataBuf(saved.params());
                        if(b!=null && b.length>0) synchronized(j) {
                            if(queue.contains(j)&&h.equals(j.handle))write(data(j,".resume"),b);
                        }
                        break;
                    }
                }catch(Exception ignored){}
            }
        });
        sm.start(params);session=sm;
    }
    // post_status is asynchronous, including for unchanged torrents which are
    // absent from libtorrent's regular changed-only state update alerts.
    private void requestStatus(Job j,long now){
        long previous=j.requestedAt;
        Snapshot s=j.snapshot;
        if(previous!=0&&now-previous<(s!=null&&s.time>=previous?800:STALE_MS))return;
        j.requestedAt=now;
        j.handle.swig().post_status(new status_flags_t());
    }
    private void watch(Job j,long now){
        j.watchFrom=now;j.requestedAt=0;j.snapshot=null;j.delayed=false;
        subscriptions.put(j.handle,j);
        requestStatus(j,now);
    }
    private void detach(Job j){
        TorrentHandle old=j.handle;
        if(old==null)return;
        subscriptions.remove(old);
        j.handle=null;j.snapshot=null;
        old.pause();session.remove(old);
    }
    private void checkpointDht(){
        if(session==null||testing||session.dhtNodes()==0)return;
        try{
            save_state_flags_t flags=session_handle.save_dht_state;
            session_params p=session.swig().session_state(flags);
            byte[] bytes=Vectors.byte_vector2bytes(session_params.write_session_params_buf(p,flags));
            if(bytes.length>0 && bytes.length<1024*1024)write(new File(meta,"dht.cache"),bytes);
        }catch(Exception ignored){}
    }
    static String hash(InfoHash ih) {
        if(!ih.hasV1()&&!ih.hasV2())throw new IllegalArgumentException("无效的 BT 哈希");
        return (ih.hasV1()?ih.getV1():ih.getBest()).toHex().toLowerCase(Locale.US);
    }
    private static String v1(InfoHash ih){return ih.hasV1()?ih.getV1().toHex().toLowerCase(Locale.US):"";}
    private static String v2(InfoHash ih){return ih.hasV2()?ih.swig().getV2().to_hex().toLowerCase(Locale.US):"";}
    private static void identify(Job j,InfoHash ih){
        j.v1Hash=v1(ih);j.v2Hash=v2(ih);
    }
    private static boolean matches(Job j,InfoHash ih){
        String a=v1(ih), b=v2(ih);
        boolean one=!j.v1Hash.isEmpty()&&!a.isEmpty(), two=!j.v2Hash.isEmpty()&&!b.isEmpty();
        if(j.v1Hash.isEmpty()&&j.v2Hash.isEmpty())return j.id.equals(hash(ih));
        return (one||two)&&(!one||j.v1Hash.equals(a))&&(!two||j.v2Hash.equals(b));
    }
    // TorrentInfo(byte[]) decodes only "info" in libtorrent4j 2.1. The full loader
    // retains announce-list, URL seeds, v2 piece layers and the publisher's DHT nodes.
    static AddTorrentParams decodeTorrent(byte[] raw)throws IOException{
        if(raw==null||raw.length==0||raw.length>12*1024*1024)throw new IOException("无效种子或文件超过 12 MB");
        error_code ec=new error_code();
        add_torrent_params decoded=add_torrent_params.load_torrent_buffer(Vectors.bytes2byte_vector(raw),ec);
        if(ec.value()!=0||decoded==null)throw new IOException("种子内容无效，请检查文件或下载地址");
        AddTorrentParams p=new AddTorrentParams(decoded);
        if(p.getTorrentInfo()==null)throw new IOException("种子缺少文件列表");
        return p;
    }
    private static void counts(Job j,AddTorrentParams p){
        j.trackerCount=new HashSet<>(p.getTrackers()).size();
        j.webSeedCount=new HashSet<>(p.getUrlSeeds()).size();
    }
    private static void counts(Job j){
        j.trackerCount=j.handle.swig().trackers().size();
        j.webSeedCount=j.handle.urlSeeds().size();
    }
    private static String endpoint(TcpEndpoint e){return e.address().toString()+"|"+e.port();}
    private static TcpEndpoint endpoint(String s){
        int k=s.lastIndexOf('|');return new TcpEndpoint(s.substring(0,k),Integer.parseInt(s.substring(k+1)));
    }
    private static void combine(AddTorrentParams p,Collection<String> trackers,Collection<String> seeds,Collection<String> peers){
        List<String> current=p.getTrackers();
        Set<String> seen=new HashSet<>(current);
        List<Integer> tiers=p.getTrackerTiers();
        while(tiers.size()<current.size())tiers.add(tiers.isEmpty()?0:tiers.get(tiers.size()-1));
        int tier=tiers.isEmpty()?0:Collections.max(tiers)+1;
        for(String s:trackers)if(seen.add(s)){current.add(s);tiers.add(Math.min(tier++,240));}
        p.setTrackers(current);p.setTrackerTiers(tiers);
        Set<String> urls=new LinkedHashSet<>(p.getUrlSeeds());urls.addAll(seeds);
        p.setUrlSeeds(new ArrayList<>(urls));
        if(!peers.isEmpty()){
            List<TcpEndpoint> all=p.peers();
            Set<String> known=new HashSet<>();for(TcpEndpoint e:all)known.add(endpoint(e));
            for(String item:peers)if(known.add(item))all.add(endpoint(item));
            p.peers(all);
        }
    }
    private static void combine(AddTorrentParams p,AddTorrentParams extra){
        Set<String> peers=new LinkedHashSet<>();for(TcpEndpoint e:extra.peers())peers.add(endpoint(e));
        combine(p,extra.getTrackers(),extra.getUrlSeeds(),peers);
    }
    boolean eligible(Job j){return boost&&!j.privateTorrent&&(j.items.length!=0||j.publicMagnet);}
    void prepareSources(Job j,AddTorrentParams p){
        if(!eligible(j))return;
        Set<String> automatic=new LinkedHashSet<>(Arrays.asList(TrackerPool.URLS));
        automatic.removeAll(p.getTrackers());
        String url=MagnetInput.publisherSeed(j.v1Hash);
        combine(p,automatic,url.isEmpty()?Collections.emptyList():Collections.singletonList(url),Collections.emptyList());
    }
    private static void inject(TorrentHandle h,Collection<String> trackers,Collection<String> urls,Collection<String> peers){
        Set<String> current=new HashSet<>();
        // SWIG entries are borrowed references. Retain their owning vector until
        // the last URL has been copied into Java.
        announce_entry_vector entries=h.swig().trackers();
        for(int i=0;i<entries.size();i++)current.add(entries.get(i).getUrl());
        for(String url:trackers)if(current.add(url)){
            AnnounceEntry entry=new AnnounceEntry(url);entry.tier((short)Math.min(240,current.size()));
            h.addTracker(entry);
        }
        Set<String> seeds=new HashSet<>(h.urlSeeds());
        for(String url:urls)if(seeds.add(url))h.addUrlSeed(url);
        for(String peer:peers)h.swig().connect_peer(endpoint(peer).swig());
    }
    private void supplement(Job j){
        if(testing||!eligible(j)||j.supplemented||j.handle==null||!j.active())return;
        String url=MagnetInput.publisherSeed(j.v1Hash);
        inject(j.handle,Arrays.asList(TrackerPool.URLS),url.isEmpty()?Collections.emptyList():Collections.singletonList(url),Collections.emptyList());
        j.supplemented=true;counts(j);
    }
    void boostPublic(Job j)throws IOException{
        if(!queue.contains(j)||j.complete||j.privateTorrent)throw new IOException("此任务不能使用公共寻源");
        if(!boost)throw new IOException("请先在设置中启用公共 Tracker");
        j.publicMagnet=true;save(j);supplement(j);announce(j);
    }
    Job add(String magnet,byte[] raw,String title,boolean choose) throws Exception {
        return add(magnet,raw,title,choose,false);
    }
    Job add(String magnet,byte[] raw,String title,boolean choose,boolean publicMagnet) throws Exception {
        AddTorrentParams p; TorrentInfo ti=null;
        if(raw!=null){
            p=decodeTorrent(raw);ti=p.getTorrentInfo();title=ti.name();
        } else {
            p=AddTorrentParams.parseMagnetUri(magnet);
            if(title==null||title.isEmpty())title=p.getName();
        }
        InfoHash ih=ti==null?p.getInfoHashes():ti.infoHashes();
        String id=hash(ih);
        for(Job old:queue){
            if(matches(old,ih))return merge(old,p,raw,publicMagnet);
            if(old.id.equals(id))throw new IOException("资源哈希冲突，请核对来源");
        }
        Properties prop=new Properties();prop.setProperty("id",id);prop.setProperty("link",raw!=null?"":magnet);
        prop.setProperty("title",title==null||title.isEmpty()?id:title);prop.setProperty("choose",""+choose);
        Job j=new Job(prop,base);
        identify(j,ih);j.publicMagnet=publicMagnet&&ti==null;
        if(!j.folder.isDirectory()&&!j.folder.mkdirs())throw new IOException("无法创建任务目录");
        if(ti!=null)describe(j,ti,raw);
        counts(j,p);
        if(choose&&ti!=null)j.paused=true;
        j.waitingNetwork=!online;
        save(j);queue.add(0,j);
        if(j.active())attach(j,p);
        return j;
    }
    // Runs on the service's serial executor, after untrusted metadata has been
    // reduced to the info dictionary. Reject a deleted, paused or changed job.
    void supplyMetadata(Job j,byte[] raw)throws Exception{
        if(!queue.contains(j)||!online||!j.active()||j.items.length>0||!j.publicMagnet||!boost)return;
        // A peer can supply metadata between the last UI tick and the cache callback.
        if(j.handle!=null&&j.handle.isValid()&&j.handle.status(true).hasMetadata())return;
        AddTorrentParams p=decodeTorrent(raw);
        TorrentInfo ti=p.getTorrentInfo();
        if(ti.isPrivate())throw new IOException("不接受外部私有种子");
        if(!matches(j,ti.infoHashes()))throw new IOException("文件列表与任务哈希不符");
        merge(j,p,raw,false);
    }
    private Job merge(Job j,AddTorrentParams supplied,byte[] raw,boolean publicMagnet)throws Exception{
        if(j.complete)throw new IOException("任务已完成，请到下载页查看");
        TorrentInfo ti=supplied.getTorrentInfo();
        if(ti!=null&&j.items.length==0){
            if((!j.v1Hash.isEmpty()&&!j.v1Hash.equals(v1(ti.infoHashes())))||
                    (!j.v2Hash.isEmpty()&&!j.v2Hash.equals(v2(ti.infoHashes()))))
                throw new IOException("种子哈希不一致");
            describe(j,ti,raw);
            // This binding does not expose set_metadata. There is no payload to
            // lose on a metadata-only handle. Reopen it from the verified torrent.
            detach(j);
            if(j.choose)j.paused=true;
            if(j.privateTorrent){
                j.extraTrackers.clear();j.extraSeeds.clear();j.extraPeers.clear();
            }
            AddTorrentParams full=parameters(j);
            counts(j,full);save(j);
            if(j.active()&&online)attach(j,full);
            return j;
        }
        if(j.privateTorrent||(ti!=null&&ti.isPrivate()))throw new IOException("私有任务不合并外部来源");
        AddTorrentParams original=parameters(j);
        Set<String> trackers=new LinkedHashSet<>(supplied.getTrackers());
        Set<String> urls=new LinkedHashSet<>(supplied.getUrlSeeds());
        Set<String> peers=new LinkedHashSet<>();
        for(TcpEndpoint e:supplied.peers())peers.add(endpoint(e));
        trackers.removeAll(original.getTrackers());urls.removeAll(original.getUrlSeeds());
        for(TcpEndpoint e:original.peers())peers.remove(endpoint(e));
        if(trackers.size()+j.extraTrackers.size()>128||urls.size()+j.extraSeeds.size()>64||peers.size()+j.extraPeers.size()>64)
            throw new IOException("补充来源数量超限");
        boolean upgrade=publicMagnet&&!j.publicMagnet&&j.items.length==0;
        if(!upgrade&&trackers.isEmpty()&&urls.isEmpty()&&peers.isEmpty())throw new IOException("任务已存在，没有新的来源");
        if(upgrade)j.publicMagnet=true;
        j.extraTrackers.addAll(trackers);j.extraSeeds.addAll(urls);j.extraPeers.addAll(peers);
        save(j);
        if(j.handle!=null){
            inject(j.handle,trackers,urls,j.active()?peers:Collections.emptyList());
            supplement(j);counts(j);announce(j);resumeData(j);
        }else{
            combine(original,trackers,urls,peers);counts(j,original);
        }
        return j;
    }
    private AddTorrentParams parameters(Job j) throws Exception {
        AddTorrentParams original=null,p=null;
        File torrent=data(j,".torrent");
        if(torrent.isFile()){
            original=decodeTorrent(Files.readAllBytes(torrent.toPath()));
            if(!matches(j,original.getTorrentInfo().infoHashes()))throw new IOException("本地种子与任务不匹配");
        }
        AddTorrentParams magnet=j.uri.isEmpty()?null:AddTorrentParams.parseMagnetUri(j.uri);
        File f=data(j,".resume");
        if(f.isFile()&&f.length()<32*1024*1024)try{
            error_code ec=new error_code();
            AddTorrentParams resume=new AddTorrentParams(libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(Files.readAllBytes(f.toPath())),ec));
            if(ec.value()==0&&resume.getTorrentInfo()!=null&&matches(j,resume.getTorrentInfo().infoHashes()))p=resume;
        }catch(Exception ignored){}
        if(p==null)p=original==null?magnet:original;
        if(p==null)throw new IOException("未找到种子文件，请重新导入");
        TorrentInfo ti=p.getTorrentInfo();
        if(ti!=null&&ti.isPrivate()){
            AddTorrentParams source=original!=null?original:magnet;
            if(source!=null&&p!=source) {
                p.setTrackers(source.getTrackers());p.setTrackerTiers(source.getTrackerTiers());
                p.setUrlSeeds(source.getUrlSeeds());
            }
            return p;
        }
        if(original!=null&&p!=original)combine(p,original);
        if(magnet!=null&&p!=magnet)combine(p,magnet);
        combine(p,j.extraTrackers,j.extraSeeds,j.extraPeers);
        return p;
    }
    private void describe(Job j,TorrentInfo ti)throws IOException{describe(j,ti,null);}
    private void describe(Job j,TorrentInfo ti,byte[] raw)throws IOException{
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
        // Keep the old magnet usable if there is not enough space to cache metadata.
        if(raw!=null)write(data(j,".torrent"),raw);
        identify(j,ti.infoHashes());
        j.total=size;j.selected=set;j.title=ti.name();j.pieceBytes=ti.pieceLength();j.privateTorrent=ti.isPrivate();
        if(j.privateTorrent)j.publicMagnet=false;
        j.items=list;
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
        if(j.privateTorrent)fl=fl.or_(TorrentFlags.DISABLE_DHT).or_(TorrentFlags.DISABLE_PEX).or_(TorrentFlags.DISABLE_LSD);
        p.setFlags(fl);
        j.supplemented=false;
        if(!testing&&eligible(j)){prepareSources(j,p);j.supplemented=true;}
        error_code ec=new error_code();
        torrent_handle raw=session.swig().add_torrent(p.swig(),ec);
        if(ec.value()!=0 || raw==null || !raw.is_valid()){j.error="无法启动任务，请检查链接或重复的种子";return;}
        j.handle=new TorrentHandle(raw);counts(j);moved(j,clock());j.lastAnnounce=0;
        j.notBefore=j.lastMove+1800;
        if(j.items.length>0){
            j.handle.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
            j.handle.prioritizeFiles(priorities(j));
        }
        j.handle.resume();
        if(j.choose&&j.items.length>0)pause(j);
        else watch(j,clock());
    }
    private void resumeData(Job j){
        if(j.handle!=null&&j.handle.isValid()&&j.items.length>0)
            j.handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE));
    }
    void pause(Job j)throws IOException {
        j.finishingAt=0;
        j.paused=true;j.rate=0;j.peers=0;j.seeds=0;j.diagnosis="";
        if(j.handle!=null){j.handle.pause();resumeData(j);}
        save(j);
    }
    void resume(Job j)throws Exception{
        j.finishingAt=0;
        j.error="";j.paused=false;j.complete=false;j.waitingNetwork=!online;j.phase="准备中";
        if(online){
            if(j.handle==null)attach(j,null);
            else{
                j.handle.swig().clear_error();j.handle.resume();moved(j,clock());j.notBefore=j.lastMove+1600;
                supplement(j);announce(j);
                if(!j.privateTorrent)for(String peer:j.extraPeers)j.handle.swig().connect_peer(endpoint(peer).swig());
                watch(j,clock());
            }
        }else if(j.handle!=null){
            j.handle.pause();resumeData(j);j.rate=0;j.peers=0;j.seeds=0;j.diagnosis="";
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
    private void moved(Job j,long now){
        j.retries=0;j.lastMove=now;j.retryAt=now+RETRIES[0];j.diagnosis="";
    }
    private void retry(Job j,Snapshot st,long now){
        if(st.payload!=j.lastBytes||st.verified!=j.lastVerified){
            j.lastBytes=st.payload;j.lastVerified=st.verified;moved(j,now);
        }
        if(now<j.lastMove+8000)return;
        if(j.privateTorrent){
            j.diagnosis="私有种子只使用原站提供的来源";return;
        }
        if(now>=j.retryAt){
            announce(j);j.retries++;j.retryAt=now+RETRIES[Math.min(j.retries,RETRIES.length-1)];
        }
        if(j.items.length==0&&!j.publicMagnet&&boost)
            j.diagnosis="尚未取得文件列表。可导入同一资源的种子，或确认公开后增强寻源";
        else if(j.peers>0)j.diagnosis=j.seeds==0?"已连到节点，暂未发现完整做种者":"已连接做种者，正在等待可用分片";
        else if(nodes==0&&j.trackerCount==0&&j.webSeedCount==0)j.diagnosis="暂无可用节点，建议切换网络或导入同一资源的种子";
        else if(j.items.length==0)j.diagnosis="未找到提供文件列表的节点，可补充同一资源的种子";
        else j.diagnosis=j.webSeedCount>0?"正在尝试网页源与可用节点":"尚未连接到节点，可补充同一资源的磁链或种子";
    }
    void announce(Job j){
        if(!online||j.handle==null||!j.active()||j.privateTorrent)return;
        long now=clock();
        if(j.lastAnnounce!=0&&now-j.lastAnnounce<10_000)return;
        j.handle.forceReannounce();
        if(!testing&&!j.handle.getFlags().and_(TorrentFlags.DISABLE_DHT).non_zero())j.handle.forceDHTAnnounce();
        j.lastAnnounce=now;
    }
    void changedNetwork(){
        if(!online||session==null)return;
        long now=clock();
        if(lastReopen!=0&&now-lastReopen<5_000)return;
        lastReopen=now;
        if(!testing)session.reopenNetworkSockets();
        for(Job j:queue)if(j.active()&&j.handle!=null&&!j.privateTorrent){
            moved(j,now);announce(j);
        }
    }
    void remove(Job j,boolean delete)throws Exception{
        synchronized(j){
            queue.remove(j);
            detach(j);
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
        long now=clock();
        boolean stale=false;
        for(Job j:queue)try {
            if(j.paused||j.complete||!j.error.isEmpty())continue;
            if(j.finishingAt!=0){
                if(j.flushed){
                    Snapshot last=j.snapshot;
                    if(last!=null&&!last.error.isEmpty())j.error=last.error;
                    else j.complete=true;
                    pause(j);
                }else if(now-j.finishingAt>=90_000){
                    j.error="保存文件超时，请检查存储空间后继续校验";pause(j);
                }
                continue;
            }
            if(!online){
                if(!j.waitingNetwork&&j.handle!=null){j.handle.pause();resumeData(j);}
                j.waitingNetwork=true;j.rate=0;j.peers=0;j.seeds=0;j.diagnosis="";continue;
            }
            if(j.waitingNetwork){j.waitingNetwork=false;resume(j);}
            if(j.handle==null)attach(j,null);
            TorrentHandle h=j.handle;
            if(h==null)continue;
            requestStatus(j,now);
            Snapshot st=j.snapshot;
            if(st!=null&&st.owner!=h)st=null;
            if(now-(st==null?j.watchFrom:st.time)>=STALE_MS){
                stale=true;j.delayed=true;
                j.phase="等待引擎响应";j.diagnosis="状态更新延迟，已保留上次校验进度";
                j.rate=0;j.seeds=0;j.peers=0;
                continue;
            }
            if(st==null)continue;
            if(j.delayed){j.delayed=false;moved(j,now);}
            if(!st.error.isEmpty()){j.error=st.error;pause(j);continue;}
            j.peers=st.peers;j.seeds=st.seeds;j.rate=st.rate;
            if(!st.metadata){
                supplement(j);j.phase="正在获取文件列表";retry(j,st,now);continue;
            }
            if(j.items.length==0){
                TorrentInfo info=h.torrentFile();if(info==null)continue;
                describe(j,info);moved(j,now);
                if(j.privateTorrent){
                    h.setFlags(TorrentFlags.DISABLE_DHT.or_(TorrentFlags.DISABLE_PEX).or_(TorrentFlags.DISABLE_LSD));
                    // A user-marked magnet may turn out to be private after metadata.
                    // Keep only the trackers originally present in that magnet.
                    List<AnnounceEntry> own=new ArrayList<>();
                    AddTorrentParams original=AddTorrentParams.parseMagnetUri(j.uri);
                    for(String url:original.getTrackers())own.add(new AnnounceEntry(url));
                    h.replaceTrackers(own);
                    for(String url:h.urlSeeds())if(!original.getUrlSeeds().contains(url))h.removeUrlSeed(url);
                    j.extraTrackers.clear();j.extraSeeds.clear();j.extraPeers.clear();
                    counts(j);
                }
                if(j.choose) {pause(j);continue;}
                h.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
                h.prioritizeFiles(priorities(j));j.notBefore=now+2000;save(j);resumeData(j);continue;
            }
            supplement(j);
            boolean checking=st.checking;
            j.phase=checking?"正在校验":j.rate>0?"下载中":j.peers>0?"已连接节点":"正在寻找节点";
            if(checking)moved(j,now);else retry(j,st,now);
            if(!checking&&st.time>j.notBefore){
                if(st.wanted==0 && j.total>0){
                    h.unsetFlags(TorrentFlags.DEFAULT_DONT_DOWNLOAD);
                    h.prioritizeFiles(priorities(j));j.notBefore=now+2000;continue;
                }
                j.done=Math.min(j.total,st.verified);
                if(st.finished&&st.wanted>0&&j.done>=j.total){
                    // The last verified piece may still be in libtorrent's
                    // write cache. Do not expose the file for export yet.
                    j.flushed=false;j.finishingAt=now;j.phase="正在保存文件";
                    j.diagnosis="";j.rate=0;j.peers=0;j.seeds=0;
                    h.pause();continue;
                }
            }
            if(now-j.savedAt>30000){
                j.savedAt=now;save(j);
                // Keep periodic checkpoints light. Explicit pause still
                // requests a flushed checkpoint with its original metadata.
                h.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.ONLY_IF_MODIFIED));
            }
        }catch(Exception e){j.error=e instanceof IOException?e.getMessage():"任务异常，请重试";try{pause(j);}catch(Exception ignored){}}
        nodes=session==null?0:(int)session.dhtNodes();
        if(!stale&&now-dhtSavedAt>=120_000){dhtSavedAt=now;checkpointDht();}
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
        subscriptions.clear();
        if(session!=null){checkpointDht();session.stop();session=null;}
        for(Job j:queue){j.handle=null;j.snapshot=null;}
    }
}

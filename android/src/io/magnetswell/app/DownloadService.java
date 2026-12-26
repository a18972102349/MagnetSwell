package io.magnetswell.app;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;
import static io.magnetswell.app.TransferEngine.Job;

public final class DownloadService extends Service {
    static final String CHANNEL="transfer-v1";
    static final String HOLD="io.magnetswell.app.PAUSE";
    final class Local extends Binder { DownloadService get(){return DownloadService.this;} }
    private final Local binder=new Local();
    private final Handler ui=new Handler(Looper.getMainLooper());
    final ScheduledExecutorService loop=Executors.newSingleThreadScheduledExecutor();
    final ExecutorService http=Executors.newFixedThreadPool(3);
    private Network previous;
    private boolean networkSeen;
    private static class Lookup {
        int attempts;
        long next,started;
        boolean pending;
        volatile String status="";
    }
    private final Map<Job,Lookup> lookups=new ConcurrentHashMap<>();
    private int inFlight;
    private NotificationManager notes;
    private ConnectivityManager connectivity;
    SharedPreferences prefs;
    TransferEngine engine;
    volatile boolean ready,foreground,closed;
    volatile int starting;
    private volatile int pauseGeneration;
    private volatile long lastTick;
    volatile String issue="";
    private int idle;
    private int lastStart;
    private String lastMessage="";
    public IBinder onBind(Intent i){return binder;}
    public void onCreate(){
        super.onCreate();
        prefs=getSharedPreferences("swell",MODE_PRIVATE);
        notes=getSystemService(NotificationManager.class);
        connectivity=getSystemService(ConnectivityManager.class);
        NotificationChannel ch=new NotificationChannel(CHANNEL,"下载进度",NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);notes.createNotificationChannel(ch);
        File base=getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if(base==null)base=getFilesDir();
        engine=new TransferEngine(new File(getFilesDir(),"jobs"),new File(base,"Swell"),false);
        loop.execute(()->{try{engine.load();lastTick=SystemClock.elapsedRealtime();ready=true;}catch(Throwable e){issue="任务列表加载失败，请检查设备存储和 CPU 架构";}});
        loop.scheduleWithFixedDelay(()->{
            if(!ready||closed)return;
            try{
                tune();engine.tick();checkLists();
                lastTick=SystemClock.elapsedRealtime();
                int running=0,waiting=0;long speed=0;
                for(Job j:engine.queue)if(j.active()){running++;speed+=j.rate;}else if(!j.complete&&!j.paused&&j.waitingNetwork)waiting++;
                final int count=running+waiting;
                final String msg=running>0?running+" 个下载任务  ·  "+bytes(speed)+"/s":waiting>0?"等待可用网络":"已停止传输";
                ui.post(()->{
                    if(closed||!foreground)return;
                    if(count==0&&starting==0){
                        if(++idle>=3)endForeground();
                    }else{
                        idle=0;
                        if(!lastMessage.equals(msg)){notes.notify(72,note(msg));lastMessage=msg;}
                    }
                });
            }catch(Throwable e){issue="当前设备暂时无法运行下载引擎";ui.post(this::endForeground);}
        },500,1000,TimeUnit.MILLISECONDS);
    }
    void tune(){
        Network current=connectivity.getActiveNetwork();
        engine.online=current!=null&&(!prefs.getBoolean("unmetered",false)||!connectivity.isActiveNetworkMetered());
        engine.boost=prefs.getBoolean("boost",true);
        Network allowed=engine.online?current:null;
        if(networkSeen&&allowed!=null&&!Objects.equals(previous,allowed))engine.changedNetwork();
        networkSeen=true;previous=allowed;
    }
    String metadataStatus(Job j){
        Lookup l=lookups.get(j);
        return l!=null&&j.items.length==0&&j.active()&&engine.boost?l.status:"";
    }
    boolean delayed(){
        return ready&&!closed&&SystemClock.elapsedRealtime()-lastTick>12_000;
    }
    void refresh(Job j,boolean confirm)throws IOException{
        if(confirm)engine.boostPublic(j);else engine.announce(j);
        Lookup l=lookups.get(j);
        if(l!=null&&!l.pending&&SystemClock.elapsedRealtime()-l.started>=30_000)lookups.remove(j);
    }
    private boolean mayFetch(Job j){
        return !closed&&engine.online&&engine.boost&&prefs.getBoolean("boost",true)
            &&(!prefs.getBoolean("unmetered",false)||!connectivity.isActiveNetworkMetered())
            &&engine.queue.contains(j)&&j.active()
            &&j.publicMagnet&&!j.privateTorrent&&j.items.length==0&&j.v1Hash.length()==40;
    }
    private void checkLists(){
        for(Job j:lookups.keySet())if(!engine.queue.contains(j)||j.items.length>0)lookups.remove(j);
        if(!engine.online||!engine.boost)return;
        long now=SystemClock.elapsedRealtime();
        for(Job j:engine.queue){
            if(inFlight>=2)break;
            if(!mayFetch(j))continue;
            Lookup l=lookups.computeIfAbsent(j,k->new Lookup());
            if(l.pending||l.attempts>=3||now<l.next)continue;
            l.attempts++;l.started=now;l.pending=true;inFlight++;
            l.status="正在通过 HTTPS 查询文件列表";
            http.execute(()->{
                byte[] raw=null;
                try{
                    String hash=j.v1Hash;
                    String url=MagnetInput.publisherTorrent(hash);
                    if(!url.isEmpty()&&mayFetch(j)){
                        try{
                            byte[] official=fetch(url,false);
                            CheckedMetadata.clean(official,hash);
                            raw=official;
                        }catch(IOException ignored){}
                    }
                    if(raw==null&&mayFetch(j))raw=CheckedMetadata.clean(
                        fetch("https://itorrents.net/torrent/"+hash.toUpperCase(Locale.ROOT)+".torrent",false),hash);
                }catch(Exception ignored){}
                final byte[] result=raw;
                if(!closed)try{loop.execute(()->{
                    inFlight--;l.pending=false;
                    l.next=SystemClock.elapsedRealtime()+(l.attempts==1?90_000:600_000);
                    l.status="公共缓存未命中或不可用，继续从节点获取";
                    if(result!=null&&mayFetch(j))try{
                        tune();engine.supplyMetadata(j,result);
                    }catch(Exception ignored){}
                });}catch(RejectedExecutionException ignored){}
            });
        }
    }
    private Notification note(String status){
        Intent show=new Intent(this,MainActivity.class).putExtra("downloads",true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent main=PendingIntent.getActivity(this,0,show,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,DownloadService.class).setAction(HOLD),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.notification)
            .setContentTitle("磁涌 · 下载").setContentText(status).setContentIntent(main)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null,"全部暂停",pause).build()).build();
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        lastStart=startId;
        if(i!=null&&HOLD.equals(i.getAction())){pauseAll();return START_NOT_STICKY;}
        idle=0;
        startForeground(72,note("正在准备任务"));lastMessage="";foreground=true;
        return START_NOT_STICKY;
    }
    void endForeground(){
        if(foreground){foreground=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(lastStart);}
    }
    @Override public void onTimeout(int startId,int type){pauseAll();endForeground();stopSelf();}
    void pauseAll(){
        // A .torrent can still be on its way from the web or the file picker.
        // Ignore that stale result even if the user starts another download.
        pauseGeneration++;
        submit(false,()->{
            int failures=0;
            for(Job j:engine.queue)if(!j.paused&&!j.complete)try{engine.pause(j);}catch(Exception e){failures++;}
            if(failures>0)say(failures+" 个任务无法保存暂停记录，请检查存储空间");
        });
    }
    static boolean resumable(Job j){
        return j.paused&&!j.complete&&j.error.isEmpty()&&!(j.choose&&j.items.length>0);
    }
    void resumeAll(){
        boolean any=false;
        for(Job j:engine.queue)if(resumable(j)){any=true;break;}
        if(!any){say("没有可批量继续的任务，出错或待选文件的任务请单独处理");return;}
        submit(true,()->{
            int started=0,failed=0;
            for(Job j:engine.queue)if(resumable(j)){
                try{
                    engine.resume(j);
                    if(j.error.isEmpty())started++;else failed++;
                }catch(Exception e){
                    failed++;j.paused=true;j.error="恢复失败，请检查文件与剩余空间后重试";
                }
            }
            say("已恢复 "+started+" 个任务"+(failed>0?"，"+failed+" 个需单独重试":""));
        });
    }
    interface Action {void run() throws Exception;}
    void submit(boolean active,Action action){
        enqueue(active,action,null);
    }
    void prepare(Callable<Action> readFile){
        enqueue(true,null,readFile);
    }
    private void enqueue(boolean active,Action action,Callable<Action> readFile){
        if(!ready||closed){say(issue.isEmpty()?"任务列表加载中，请稍后重试":issue);return;}
        if(active){
            idle=0;
            try{startForegroundService(new Intent(this,DownloadService.class));}
            catch(Exception e){say("无法启动前台下载，请保持应用在前台并重试");return;}
        }
        starting++;
        if(readFile==null){runAction(action);return;}
        final int generation=pauseGeneration;
        http.execute(()->{
            try{
                if(generation!=pauseGeneration){ui.post(()->starting--);return;}
                Action readyAction=readFile.call();
                if(!closed)runAction(()->{
                    if(generation==pauseGeneration)readyAction.run();
                    else say("已取消尚未加入队列的任务");
                });
            }catch(Exception e){if(generation==pauseGeneration)failed(e);ui.post(()->starting--);}
        });
    }
    private void failed(Throwable e){
        if(!closed)say(e instanceof IOException&&e.getMessage()!=null&&!e.getMessage().contains("://")?
            e.getMessage(): e instanceof LinkageError?"此设备无法加载 BT 引擎":"无法处理任务，请检查种子、链接或存储空间");
    }
    private void runAction(Action action){
        loop.execute(()->{
            try{if(!closed){tune();action.run();}}
            catch(Throwable e){failed(e);}
            finally{ui.post(()->starting--);}
        });
    }
    void say(String s){ui.post(()->Toast.makeText(this,s,Toast.LENGTH_LONG).show());}
    static String bytes(long b){
        if(b<1024)return Math.max(0,b)+" B";
        double v=b;int i=0;String[] suffix={"B","KB","MB","GB","TB","PB"};
        while(v>=1024&&i<suffix.length-1){v/=1024;i++;}
        return String.format(Locale.US,v>=100?"%.0f %s":"%.1f %s",v,suffix[i]);
    }
    static String normalize(String input) {
        return MagnetInput.normalize(input);
    }
    static byte[] read(InputStream input)throws IOException{
        if(input==null)throw new IOException("无法打开文件");
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] block=new byte[32768];int n;
            while((n=in.read(block))!=-1){
                if(out.size()+n>12*1024*1024)throw new IOException("种子文件不能超过 12 MB");
                out.write(block,0,n);
            }
            return out.toByteArray();
        }
    }
    static byte[] fetch(String location)throws IOException{
        return fetch(location,true);
    }
    static byte[] fetch(String location,boolean redirects)throws IOException{
        URL url=new URL(location);
        for(int step=0;step<4;step++){
            if(!"https".equals(url.getProtocol())||url.getHost().isEmpty()||url.getUserInfo()!=null) throw new IOException("需要 HTTPS 种子链接");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            try{
                c.setConnectTimeout(8000);c.setReadTimeout(12000);c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent","MagnetSwell/2.1.1 (Android)");
                int response=c.getResponseCode();
                if(redirects&&response>=300&&response<400&&c.getHeaderField("Location")!=null){
                    url=new URL(url,c.getHeaderField("Location"));continue;
                }
                if(response!=200)throw new IOException("种子站返回 HTTP "+response);
                return read(c.getInputStream());
            }finally{c.disconnect();}
        }
        throw new IOException("种子链接跳转次数过多");
    }
    @Override public void onDestroy(){
        closed=true;http.shutdownNow();
        loop.execute(()->engine.shutdown());loop.shutdown();super.onDestroy();
    }
}

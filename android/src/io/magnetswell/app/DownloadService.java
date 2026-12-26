package io.magnetswell.app;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.util.Locale;
import java.util.concurrent.*;
import static io.magnetswell.app.TransferEngine.Job;

public final class DownloadService extends Service {
    static final String CHANNEL="transfer-v1";
    static final String HOLD="io.magnetswell.app.PAUSE";
    final class Local extends Binder { DownloadService get(){return DownloadService.this;} }
    private final Local binder=new Local();
    private final Handler ui=new Handler(Looper.getMainLooper());
    final ScheduledExecutorService loop=Executors.newSingleThreadScheduledExecutor();
    private NotificationManager notes;
    private ConnectivityManager connectivity;
    SharedPreferences prefs;
    TransferEngine engine;
    volatile boolean ready,foreground,closed;
    volatile int starting;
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
        loop.execute(()->{try{engine.load();ready=true;}catch(Throwable e){issue="任务列表加载失败，请检查设备存储和 CPU 架构";}});
        loop.scheduleWithFixedDelay(()->{
            if(!ready||closed)return;
            try{
                tune();engine.tick();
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
        engine.online=connectivity.getActiveNetwork()!=null&&(!prefs.getBoolean("unmetered",false)||!connectivity.isActiveNetworkMetered());
        engine.boost=prefs.getBoolean("boost",true);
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
    void pauseAll(){submit(false,()->{for(Job j:engine.queue)if(!j.paused&&!j.complete)engine.pause(j);});}
    interface Action {void run() throws Exception;}
    void submit(boolean active,Action action){
        if(!ready||closed){say(issue.isEmpty()?"任务列表加载中，请稍后重试":issue);return;}
        if(active){
            idle=0;
            try{startForegroundService(new Intent(this,DownloadService.class));}
            catch(Exception e){say("无法启动前台下载，请保持应用在前台并重试");return;}
        }
        starting++;
        loop.execute(()->{
            try{tune();action.run();}
            catch(Throwable e){say(e instanceof IOException && e.getMessage()!=null && !e.getMessage().contains("://")?
                e.getMessage(): e instanceof LinkageError?"此设备无法加载 BT 引擎":"无法处理任务，请检查种子、链接或存储空间");}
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
        String s=input.trim();
        if(s.matches("(?i)[0-9a-f]{40}|[a-z2-7A-Z]{32}")) return "magnet:?xt=urn:btih:"+s;
        if(s.matches("(?i)[0-9a-f]{64}"))return "magnet:?xt=urn:btmh:1220"+s;
        if(s.regionMatches(true,0,"magnet:?",0,8))return "magnet:?"+s.substring(8);
        return s;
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
        URL url=new URL(location);
        for(int step=0;step<4;step++){
            if(!"https".equals(url.getProtocol())||url.getHost().isEmpty()||url.getUserInfo()!=null) throw new IOException("需要 HTTPS 种子链接");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            try{
                c.setConnectTimeout(8000);c.setReadTimeout(12000);c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent","MagnetSwell/2.0 (Android)");
                int response=c.getResponseCode();
                if(response>=300&&response<400&&c.getHeaderField("Location")!=null){
                    url=new URL(url,c.getHeaderField("Location"));continue;
                }
                if(response!=200)throw new IOException("种子站返回 HTTP "+response);
                return read(c.getInputStream());
            }finally{c.disconnect();}
        }
        throw new IOException("种子链接跳转次数过多");
    }
    @Override public void onDestroy(){
        closed=true;
        loop.execute(()->engine.shutdown());loop.shutdown();super.onDestroy();
    }
}

package io.magnetswell.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.MimeTypeMap;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import static io.magnetswell.app.SearchIndex.*;
import static io.magnetswell.app.TransferEngine.*;
import static io.magnetswell.app.DownloadService.bytes;

public final class MainActivity extends Ui {
    final Handler ui=new Handler(Looper.getMainLooper());
    final ExecutorService files=Executors.newSingleThreadExecutor();
    ExecutorService pool;
    DownloadService service;
    SharedPreferences prefs;
    int page=0,filter=0,gen,limit=25,done,wanted;
    boolean searching=false,bySeeds=true,visible,bound;
    String query="",scope="",queryScope="",sourceGroup="",titleFilter="";
    final LinkedHashMap<String,Hit> hits=new LinkedHashMap<>();
    final Map<String,Integer> report=new LinkedHashMap<>();
    LinearLayout body,nav,root,results,siteList,downloadList;
    ScrollView scroller;
    EditText search;
    TextView stats,activityLabel;

    String exportPath="";
    final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){
            service=((DownloadService.Local)binder).get();
            refreshTransfers(true);
        }
        public void onServiceDisconnected(ComponentName name){service=null;}
    };
    final Runnable pulse=new Runnable(){
        public void run(){if(!visible)return;refreshTransfers(false);ui.postDelayed(this,1100);}
    };
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        prefs=getSharedPreferences("swell",MODE_PRIVATE);
        root=col();root.setBackgroundColor(PAPER);
        if(Build.VERSION.SDK_INT>=35){
            root.setOnApplyWindowInsetsListener((v,i)->{
                android.graphics.Insets bar=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime()|WindowInsets.Type.displayCutout());
                v.setPadding(bar.left,bar.top,bar.right,bar.bottom);return i;
            });
        }
        setContentView(root);
        scroller=put(root,new ScrollView(this),FULL,0,0,1);scroller.setVerticalScrollBarEnabled(false);
        body=col();body.setPadding(d(18),d(13),d(18),d(30));scroller.addView(body);
        divider(root);nav=put(root,row(),FULL,68,0,0);nav.setBackgroundColor(WHITE);
        if(state!=null){page=state.getInt("page",0);exportPath=state.getString("export","");}
        bound=bindService(new Intent(this,DownloadService.class),connection,BIND_AUTO_CREATE);
        screen(page);
        if(state==null)receive(getIntent());
    }
    @Override public void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putInt("page",page);b.putString("export",exportPath);}
    @Override public void onNewIntent(Intent intent){super.onNewIntent(intent);receive(intent);}
    void receive(Intent i){
        if(i==null)return;
        if(i.getBooleanExtra("downloads",false))screen(2);
        String text=Intent.ACTION_SEND.equals(i.getAction())?i.getStringExtra(Intent.EXTRA_TEXT):
            Intent.ACTION_VIEW.equals(i.getAction())&&"magnet".equals(i.getScheme())?i.getDataString():null;
        if(text!=null&&text.length()<64000)task(text,"");
    }
    @Override public void onResume(){super.onResume();visible=true;ui.removeCallbacks(pulse);ui.post(pulse);}
    @Override public void onPause(){visible=false;ui.removeCallbacks(pulse);super.onPause();}
    @Override public void onDestroy(){if(bound)unbindService(connection);cancel();files.shutdown();super.onDestroy();}
    @Override public void onBackPressed(){
        if(page!=0)screen(0);else if(searching){cancel();searching=false;scope="";screen(0);}else super.onBackPressed();
    }
    void hideKeyboard(){getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);}
    void screen(int to){
        hideKeyboard();page=to;
        cards.clear();downloadList=null;
        scroller.scrollTo(0,0);body.removeAllViews();nav.removeAllViews();
        String[] ids={"find","sites","download","play"},labels={"搜索","站点","下载","播放"};
        for(int k=0;k<4;k++){
            int n=k,c=page==k?TEAL:MUTED;
            LinearLayout item=put(nav,col(),0,FULL,0,1);item.setGravity(Gravity.CENTER);
            put(item,icon(ids[k],c),26,26,0,0);TextView t=put(item,txt(labels[k],12,c,page==k),AUTO,AUTO,3,0);
            item.setContentDescription(labels[k]);item.setSelected(page==k);action(item,()->{
                if(n==0&&page==0&&searching){searching=false;cancel();scope="";}screen(n);
            });
        }
        if(page==0)home();else if(page==1)sites();else if(page==2)transfers();else player();
        scroller.post(()->scroller.scrollTo(0,0));
    }
    void bar(String name,boolean plus){
        LinearLayout b=add(body,row(),0);
        if(page==0&&!searching){
            Icon logo=put(b,icon("logo",0xff0a3040),34,34,0,0);logo.setBackground(bg(MINT,11,0));gap(b,9);
        }else if(page==0){
            put(b,tap("back",INK,"返回首页",()->{cancel();searching=false;scope="";screen(0);}),38,42,0,0);
        }
        wrap(b,txt(name,22,INK,true));
        TextView sub=flex(b,txt(page==0&&!searching?"MagnetSwell":"",12,MUTED,false));pad(sub,8,0);
        if(plus){Icon plusView=put(b,tap("plus",WHITE,"新建下载",()->task("","")),38,38,0,0);plusView.setBackground(bg(INK,13,0));gap(b,4);}
        put(b,tap("filter",INK,"设置",this::settings),42,43,0,0);
    }
    boolean enabled(Source s){return !s.webOnly&&prefs.getBoolean("src."+s.id,s.recommended);}
    int count(){int n=0;for(Source s:sources())if(enabled(s))n++;return n;}
    Source find(String id){for(Source s:sources())if(s.id.equals(id))return s;return null;}
    void home(){
        bar(searching?"搜索结果":"磁涌",true);
        if(!searching){
            Sea sea=add(body,new Sea(this),16);pad(sea,17,19);
            add(sea,txt("搜索资源",23,WHITE,true),0);
            TextView intro=add(sea,txt("已启用 "+count()+" 个来源    ·    管理站点  ›",13,0xffb9e9e4,false),6);
            action(intro,()->screen(1));
            searchBar(sea,21);
            LinearLayout quick=add(body,row(),13);
            for(int k=0;k<3;k++){
                int n=k;if(k!=0)gap(quick,8);LinearLayout choice=flex(quick,col());choice.setGravity(Gravity.CENTER);
                choice.setBackground(bg(WHITE,16,LINE));pad(choice,1,12);
                put(choice,icon(new String[]{"plus","file","cloud"}[k],TEAL),25,25,0,0);
                put(choice,txt(new String[]{"添加磁链","打开种子","直链播放"}[k],13,INK,true),AUTO,AUTO,6,0);
                action(choice,()->{if(n==0)task("","");else if(n==1)pick(false);else direct();});
            }
            head(body,"常用站点","全部 "+sources().size()+" 个  ›",()->screen(1));
            LinearLayout sites=add(body,panel(),7);pad(sites,7,6);
            String[] shown={"yuhua","magivo","cilimo","kitty","knaben","btdig"};
            for(int r=0;r<2;r++){
                LinearLayout line=add(sites,row(),0);
                for(int k=0;k<3;k++){
                    Source s=find(shown[r*3+k]);if(s==null)continue;
                    LinearLayout one=put(line,row(),0,48,0,1);one.setGravity(Gravity.CENTER);
                    TextView name=wrap(one,txt(s.id.equals("kitty")?"Torrent Kitty":s.name,13,s.webOnly?TEAL:INK,true));
                    if(s.webOnly)put(one,icon("link",TEAL),16,16,0,0);
                    action(one,()->chooseSite(s));
                }
                if(r==0)divider(sites);
            }
            head(body,"开放资源","我的收藏  ›",this::favorites);
            LinearLayout samples=add(body,panel(),7);pad(samples,12,3);
            for(Hit h:local(""))result(samples,h);
            add(body,small("本地目录 · 点击查看详情，在线播放和下载需要联网。"),12);
        }else{
            searchBar(body,10);
            LinearLayout options=add(body,row(),10);
            Source s=find(queryScope);
            wrap(options,chip(s==null?"聚合搜索":s.name,true,this::scopes));gap(options,8);
            TextView sort=wrap(options,chip(bySeeds?"做种数优先":"返回顺序",false,()->{bySeeds=!bySeeds;screen(0);}));
            flex(options,new Space(this));
            TextView log=wrap(options,txt("来源明细",13,TEAL,true));pad(log,3,9);action(log,this::reports);
            stats=add(body,small(""),16);results=add(body,col(),7);renderResults();
        }
    }
    void searchBar(LinearLayout p,int gap){
        LinearLayout line=add(p,row(),gap);line.setBackground(bg(WHITE,15,p==body?LINE:0));pad(line,6,6);
        gap(line,6);put(line,icon("find",MUTED),23,23,0,0);
        search=put(line,edit("输入关键词或磁力链接",true),0,44,0,1);
        search.setBackground(null);pad(search,7,1);search.setText(query);
        search.setSelection(search.length());search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v,i,e)->{
            if(i==EditorInfo.IME_ACTION_SEARCH||e!=null&&e.getKeyCode()==KeyEvent.KEYCODE_ENTER&&e.getAction()==KeyEvent.ACTION_UP){go(search.getText().toString(),scope);return true;}return false;
        });
        Icon arrow=put(line,tap("arrow",0xff123443,"开始搜索",()->go(search.getText().toString(),scope)),42,42,0,0);
        arrow.setBackground(bg(MINT,12,0));
    }
    void cancel(){gen++;if(pool!=null)pool.shutdownNow();pool=null;}
    void chooseSite(Source s){
        String word=page==0?search.getText().toString().trim():"";
        if(s.webOnly){web(s,word);return;}
        if(word.isEmpty()){
            EditText q=edit("输入关键词",true);
            LinearLayout form=col();pad(form,21,10);add(form,q,0);
            new AlertDialog.Builder(this).setTitle("单站搜索 · "+s.name).setView(form)
                .setPositiveButton("搜索",(w,i)->go(q.getText().toString(),s.id)).setNeutralButton("官网",(w,i)->web(s,"")).setNegativeButton("取消",null).show();
        }else go(word,s.id);
    }
    void web(Source s,String word){
        String url=s.browse(word);if(!url.startsWith("https://"))return;
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
        catch(Exception e){toast("未找到可用浏览器");}
    }
    void scopes(){
        ArrayList<String> labels=new ArrayList<>();labels.add("全部已启用来源");
        ArrayList<String> ids=new ArrayList<>();ids.add("");
        for(Source s:sources())if(!s.webOnly){labels.add(s.name);ids.add(s.id);}
        new AlertDialog.Builder(this).setTitle("选择搜索范围").setItems(labels.toArray(new String[0]),(w,k)->go(search.getText().toString(),ids.get(k))).show();
    }
    void go(String term,String specific){
        String q=term.trim();
        if(q.isEmpty()){toast("请输入搜索词");return;}
        if(DownloadService.normalize(q).startsWith("magnet:")||q.contains("://")){task(q,"");return;}
        if(safeTerm(q).isEmpty()){toast("请使用普通关键词，最多 256 个字符");return;}
        cancel(); final int run=gen;
        searching=true;query=q;queryScope=scope=specific;limit=25;done=0;report.clear();hits.clear();
        if(specific.isEmpty())for(Hit h:local(q))merge(h);
        ArrayList<Source> list=new ArrayList<>();
        for(Source s:sources())if(specific.isEmpty()?enabled(s):specific.equals(s.id)&&!s.webOnly){list.add(s);report.put(s.name,-1);}
        wanted=list.size();screen(0);
        if(list.isEmpty())return;
        pool=Executors.newFixedThreadPool(5);
        for(Source site:list)pool.execute(()->{
            List<Hit> batch=null;
            try{batch=SearchIndex.search(site,q);}catch(Exception ignored){}
            final List<Hit> rows=batch;
            ui.post(()->{
                if(gen!=run||isDestroyed())return;
                done++;report.put(site.name,rows==null?-2:rows.size());
                if(rows!=null)for(Hit h:rows)merge(h);
                if(page==0&&searching)renderResults();
            });
        });
        pool.shutdown();
    }
    String identity(String link){
        Matcher m=Pattern.compile("(?i)urn:bt(ih|mh):([a-z2-7]{32}|[a-f0-9]{40,68})(?:&|$)").matcher(Uri.decode(link));
        return m.find()?m.group(2).toLowerCase(Locale.ROOT):link;
    }
    void merge(Hit h){
        String id=identity(h.link);Hit last=hits.get(id);
        if(last==null)hits.put(id,h);
        else{last.seeds=Math.max(last.seeds,h.seeds);if(!last.source.contains(h.source))last.source+=" · "+h.source;}
    }
    void reports(){
        StringBuilder b=new StringBuilder();
        for(Map.Entry<String,Integer> entry:report.entrySet()){
            int n=entry.getValue();
            b.append(entry.getKey()).append("　").append(n==-1?"查询中":n==-2?"暂不可用":n+" 条").append('\n');
        }
        new AlertDialog.Builder(this).setTitle("本次查询").setMessage(b.length()==0?"尚未启用联网来源":b.toString())
            .setPositiveButton("好",null).setNeutralButton("管理来源",(a,i)->screen(1)).show();
    }
    void renderResults(){
        stats.setText(hits.size()+" 条结果   ·   "+(done<wanted?"正在查询 ":"查询完成 ")+done+" / "+wanted);
        results.removeAllViews();
        if(hits.isEmpty()){
            LinearLayout empty=add(results,panel(),7);
            add(empty,txt(wanted==0?"尚未启用联网来源":done==wanted?"没有匹配结果":"正在检索「"+query+"」",16,INK,true),0);
            if(done<wanted){ProgressBar loading=add(empty,new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal),15);loading.setIndeterminate(true);}
            else {add(empty,small("可以试试英文原名，或在站点页启用更多来源。"),8);add(empty,button("管理站点",TEAL,SOFT,()->screen(1)),15);}
            return;
        }
        ArrayList<Hit> sorted=new ArrayList<>(hits.values());
        if(bySeeds)sorted.sort((a,b)->Integer.compare(b.seeds,a.seeds));
        LinearLayout list=add(results,panel(),5);pad(list,12,3);
        for(int k=0;k<Math.min(limit,sorted.size());k++)result(list,sorted.get(k));
        if(limit<sorted.size())add(results,button("显示更多结果",TEAL,WHITE,()->{limit+=30;renderResults();}),12);
    }
    void result(LinearLayout p,Hit h){
        if(p.getChildCount()>0)divider(p);
        LinearLayout line=add(p,row(),0);pad(line,0,13);
        boolean film=!TextUtils.isEmpty(h.stream);
        Icon type=put(line,icon(film?"play":"file",film?TEAL:0xff46729f),38,38,0,0);type.setBackground(bg(film?SOFT:0xffebf1f9,12,0));gap(line,11);
        if(film){type.setContentDescription("在线播放");action(type,()->watch(Uri.parse(h.stream),h.title,h.link));}
        LinearLayout col=flex(line,col());
        add(col,limit(txt(h.title,15,INK,true),2),0);
        add(col,limit(small((h.seeds>=0?h.seeds+" 做种   ":"")+(TextUtils.isEmpty(h.size)?"":h.size+"   ")+h.source),1),5);
        put(line,tap("download",TEAL,"新建下载",()->task(h.link,h.title)),39,42,0,0);action(line,()->detail(h));
    }
    String record(Hit h){return Uri.encode(h.title)+"|"+Uri.encode(h.link)+"|"+Uri.encode(h.source)+"|"+Uri.encode(h.stream==null?"":h.stream);}
    void detail(Hit h){
        Set<String> fav=new HashSet<>(prefs.getStringSet("fav",Collections.emptySet()));
        String key=record(h);boolean saved=fav.contains(key);
        LinearLayout p=col();add(p,txt(h.title,16,INK,true),4);add(p,small(h.source+"   "+h.size),8);
        TextView link=add(p,limit(txt(h.link,12,MUTED,false),3),10);
        AlertDialog a=sheet("资源详情",p);
        if(!TextUtils.isEmpty(h.stream))add(p,button("在线播放",INK,MINT,()->{a.dismiss();watch(Uri.parse(h.stream),h.title,h.link);}),16);
        add(p,button("新建下载",WHITE,INK,()->{a.dismiss();task(h.link,h.title);}),10);
        LinearLayout options=add(p,row(),10);flex(options,button("复制链接",TEAL,SOFT,()->{copy(h.link);a.dismiss();}));gap(options,9);
        flex(options,button(saved?"取消收藏":"收藏",TEAL,SOFT,()->{
            if(saved)fav.remove(key);else fav.add(key);prefs.edit().putStringSet("fav",fav).apply();a.dismiss();toast(saved?"已取消收藏":"已收藏");
        }));
    }
    void copy(String text){getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("磁涌",text));toast("已复制");}
    void favorites(){
        LinearLayout p=col();AlertDialog a=sheet("我的收藏",p);
        for(String saved:prefs.getStringSet("fav",Collections.emptySet())){
            String[] s=saved.split("\\|",-1);if(s.length!=4)continue;
            Hit h=new Hit(Uri.decode(s[0]),Uri.decode(s[1]),Uri.decode(s[2]),"",-1);h.stream=Uri.decode(s[3]);
            TextView line=add(p,txt(h.title,15,INK,true),3);pad(line,0,13);action(line,()->{a.dismiss();detail(h);});divider(p);
        }
        if(p.getChildCount()==0)add(p,small("在搜索结果中点开资源详情，即可收藏。"),8);
    }

    void sites(){
        bar("磁力站点",false);
        activityLabel=add(body,small(""),7);sourceSummary();
        LinearLayout actions=add(body,row(),12);
        flex(actions,button("恢复推荐",TEAL,WHITE,()->sourcesSet(false)));gap(actions,9);
        flex(actions,button("全部启用",TEAL,SOFT,()->sourcesSet(true)));
        EditText term=add(body,edit("按站名或域名筛选",true),12);term.setBackground(bg(WHITE,13,LINE));term.setText(titleFilter);
        term.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence c,int a,int b,int d){} public void afterTextChanged(Editable e){}
            public void onTextChanged(CharSequence t,int s,int before,int count){titleFilter=t.toString();drawSites();}
        });
        LinearLayout filters=rail(body,12);
        for(String g:new String[]{"","中文搜索","海外搜索","国内镜像","开源与知识"}){
            TextView b=wrap(filters,chip(g.isEmpty()?"全部":g,g.equals(sourceGroup),()->{sourceGroup=g;screen(1);}));gap(filters,8);
            if(g.equals(sourceGroup))filters.post(()->((HorizontalScrollView)filters.getParent()).scrollTo(b.getLeft()-d(20),0));
        }
        siteList=add(body,col(),12);drawSites();
    }
    void sourceSummary(){activityLabel.setText("已启用 "+count()+" / "+(sources().size()-1)+" 个聚合来源，另有雨花阁独立网页。\n点站名可单独搜索，关键词会发送给对应站点。");}
    void sourcesSet(boolean all){
        SharedPreferences.Editor p=prefs.edit();
        for(Source s:sources())if(!s.webOnly)p.putBoolean("src."+s.id,all||s.recommended);
        p.apply();drawSites();sourceSummary();
    }
    void drawSites(){
        siteList.removeAllViews();
        for(Source s:sources()){
            if(!sourceGroup.isEmpty()&&!sourceGroup.equals(s.group))continue;
            if(!(s.name+s.url).toLowerCase(Locale.ROOT).contains(titleFilter.trim().toLowerCase(Locale.ROOT)))continue;
            LinearLayout b=add(siteList,row(),6);pad(b,13,8);b.setBackground(bg(WHITE,15,LINE));
            TextView letter=put(b,txt(s.name.substring(0,1).toUpperCase(Locale.ROOT),16,TEAL,true),36,36,0,0);
            letter.setGravity(Gravity.CENTER);letter.setBackground(bg(SOFT,11,0));gap(b,11);
            LinearLayout info=flex(b,col());pad(info,0,5);
            add(info,limit(txt(s.name,15,INK,true),1),0);add(info,limit(small(Uri.parse(s.url).getHost()),1),5);
            action(info,()->chooseSite(s));action(letter,()->chooseSite(s));
            if(s.webOnly){TextView open=wrap(b,button("网页 ↗",TEAL,SOFT,()->web(s,"")));open.setTextSize(12);}
            else{
                put(b,tap("link",MUTED,"打开官网",()->web(s,"")),40,45,0,0);
                Switch sw=wrap(b,new Switch(this));colorSwitch(sw);sw.setContentDescription(s.name+" 聚合开关");sw.setChecked(enabled(s));
                sw.setOnCheckedChangeListener((v,on)->{prefs.edit().putBoolean("src."+s.id,on).apply();sourceSummary();});
            }
        }
        if(siteList.getChildCount()==0)add(siteList,small("未找到站点，请换一个名称。"),15);
    }
    void settings(){
        LinearLayout p=col();AlertDialog dlg=sheet("设置",p);
        add(p,txt("磁涌  MagnetSwell   2.1.1",17,INK,true),0);
        add(p,small("Android 版   /   本机下载与播放"),4);
        for(String key:new String[]{"unmetered","boost"}){
            Switch s=add(p,new Switch(this),18);colorSwitch(s);boolean extra=key.equals("boost");
            s.setText(extra?"补充公共 Tracker":"仅在非计费网络下载");s.setTextColor(INK);
            s.setChecked(prefs.getBoolean(key,extra));s.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean(key,on).apply());
            add(p,small(extra?"公开种子可补充公共 Tracker。对勾选增强寻源的磁链，还会提前寻找节点，并尝试从发布站或 iTorrents 获取文件列表。关闭后不再发起新查询，已添加的地址仍可用。":"开启后，移动数据等计费网络会暂停 BT 传输。搜索和直链播放仍可使用流量。"),6);
        }
        add(p,txt("存储与隐私",15,INK,true),22);
        add(p,small("文件保存在应用专属目录。点已完成文件可另存到手机，卸载前请先导出。BT 下载期间会向其他节点上传已获得的分片，并暴露网络地址。任务完成后自动停止做种。"),6);
        add(p,button("第三方许可与源码",TEAL,SOFT,()->{
            try{
                String s=new String(DownloadService.read(getAssets().open("NOTICE.txt")),java.nio.charset.StandardCharsets.UTF_8);
                LinearLayout v=col();TextView t=add(v,txt(s,12,INK,false),0);t.setTextIsSelectable(true);sheet("第三方许可与源码",v);
            }catch(Exception e){toast("无法读取许可文件");}
        }),18);
        add(p,button("项目主页  ↗",INK,WHITE,()->{
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/a18972102349/MagnetSwell")));}catch(Exception e){toast("未找到浏览器");}
        }),8);
    }
    boolean available(){
        if(service==null||!service.ready){toast(service!=null&&!service.issue.isEmpty()?service.issue:"正在加载，请稍后重试");return false;}return true;
    }
    static final String PUBLIC_HINT="仅用于公开磁链。公共 Tracker 和 iTorrents 可能收到资源哈希和你的 IP 地址。私有资源请勿开启。";
    void task(String link,String name){
        LinearLayout p=col();AlertDialog a=sheet("新建下载",p);
        if(!name.isEmpty())add(p,limit(txt(name,15,INK,true),3),2);
        EditText address=add(p,edit("粘贴磁链、BT 哈希或 HTTPS 种子地址",false),9);address.setText(link);
        TextView pick=wrap(p,txt("从手机导入 .torrent 文件",14,TEAL,true));pad(pick,0,13);action(pick,()->{a.dismiss();pick(false);});
        CheckBox extra=add(p,new CheckBox(this),7);
        extra.setText("增强寻源 · 公开磁链");extra.setTextColor(INK);
        boolean enabled=prefs.getBoolean("boost",true);
        extra.setEnabled(enabled);
        String known=MagnetInput.publisherHash(link);
        extra.setChecked(enabled&&!name.isEmpty()&&(link.startsWith("magnet:?")||!known.isEmpty()));
        String disabled="如需增强寻源，请先在设置中开启「补充公共 Tracker」。";
        String fallbackNote="原站连接失败时，使用内置哈希继续下载。";
        TextView hint=add(p,small((known.isEmpty()?"":fallbackNote)+(enabled?PUBLIC_HINT:disabled)),2);
        address.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int count,int after){}
            public void onTextChanged(CharSequence s,int st,int before,int count){}
            public void afterTextChanged(Editable s){
                extra.setChecked(false);
                String value=s.toString().trim();
                boolean builtIn=!MagnetInput.publisherHash(value).isEmpty();
                hint.setText((builtIn?fallbackNote:"")+(enabled?PUBLIC_HINT:disabled));
                int visibility=value.startsWith("https://")&&!builtIn?View.GONE:View.VISIBLE;
                extra.setVisibility(visibility);hint.setVisibility(visibility);
            }
        });
        if(link.startsWith("https://")&&known.isEmpty()){extra.setVisibility(View.GONE);hint.setVisibility(View.GONE);}
        add(p,small("仅下载有权访问的内容。BT 会使用流量并共享已下载的分片，手机卸载应用时会清除未导出的文件。"),6);
        add(p,button("开始下载",WHITE,INK,()->begin(a,address.getText().toString(),link.contentEquals(address.getText())?name:"",null,false,extra.isChecked())),17);
        add(p,button("先获取列表，再选文件",TEAL,SOFT,()->begin(a,address.getText().toString(),link.contentEquals(address.getText())?name:"",null,true,extra.isChecked())),9);
    }
    void begin(AlertDialog dlg,String input,String name,Uri fromFile,boolean choose){
        begin(dlg,input,name,fromFile,choose,false);
    }
    void begin(AlertDialog dlg,String input,String name,Uri fromFile,boolean choose,boolean extra){
        if(!available())return;
        String s=DownloadService.normalize(input);
        if(fromFile==null && (s.length()>64000 || !s.startsWith("magnet:?")&&!s.startsWith("https://"))){toast("请输入有效磁力链接、BT 哈希或 HTTPS 种子地址");return;}
        if(s.startsWith("https://")&&prefs.getBoolean("unmetered",false)&&getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered()){
            toast("请切换到非计费网络再获取种子");return;
        }
        dlg.dismiss();filter=0;transferSearch="";screen(2);
        notifyPermission();
        DownloadService srv=service;
        srv.prepare(()->{
            String known=MagnetInput.publisherHash(s);
            byte[] data=null;
            if(fromFile!=null)data=DownloadService.read(srv.getContentResolver().openInputStream(fromFile));
            else if(s.startsWith("https://")){
                try{data=DownloadService.fetch(s);}
                catch(IOException ex){if(known.isEmpty())throw ex;}
                if(data!=null&&!known.isEmpty())CheckedMetadata.clean(data,known);
            }
            final byte[] raw=data;
            final boolean fallback=raw==null&&!known.isEmpty();
            final String source=fallback?"magnet:?xt=urn:btih:"+known:s;
            return ()->{
                int before=srv.engine.queue.size();
                Job j=srv.engine.add(source,raw,name,choose,extra);
                if(srv.engine.queue.size()==before)srv.say("已为原任务补充来源"+(j.paused?"，请点继续":""));
                else if(fallback)srv.say("原站暂不可用，已改用对应的公开磁链");
                ui.post(()->{if(!isDestroyed()&&page==2){
                    refreshTransfers(true);
                    TransferCard target=cards.get(j);
                    if(target!=null)scroller.post(()->{
                        if(page==2&&cards.get(j)==target)scroller.smoothScrollTo(0,downloadList.getTop()+target.panel.getTop()-d(12));
                    });
                    if(j.choose&&j.items.length>0)selection(j);
                }});
            };
        });
    }
    void notifyPermission(){
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=PackageManager.PERMISSION_GRANTED&&
            !prefs.getBoolean("askedNotice",false)){
            prefs.edit().putBoolean("askedNotice",true).apply();requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},99);
        }
    }
    String transferSearch="";
    final Map<Job,TransferCard> cards=new IdentityHashMap<>();
    TextView pendingLabel,emptyLabel,emptyButton,queueTools;
    LinearLayout emptyPanel;
    EditText transferQuery;
    static boolean matchesJob(Job j,String query,int filter){
        if((filter==1&&j.complete)||(filter==2&&!j.complete)||(filter==3&&j.error.isEmpty()))return false;
        String key=query.trim().toLowerCase(Locale.ROOT);
        return key.isEmpty()||j.title.toLowerCase(Locale.ROOT).contains(key)||j.id.contains(key)||
            j.v1Hash.contains(key)||j.v2Hash.contains(key);
    }
    void transfers(){
        bar("下载",true);
        activityLabel=add(body,small("正在读取任务…"),8);
        LinearLayout tools=add(body,row(),13);
        transferQuery=flex(tools,edit("查找任务名称或哈希",true));
        transferQuery.setBackground(bg(WHITE,13,LINE));transferQuery.setText(transferSearch);
        transferQuery.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        transferQuery.setOnEditorActionListener((v,id,e)->{hideKeyboard();return true;});
        transferQuery.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int count,int after){}
            public void onTextChanged(CharSequence s,int st,int before,int count){}
            public void afterTextChanged(Editable s){transferSearch=s.toString();refreshTransfers(true);}
        });
        gap(tools,8);
        queueTools=wrap(tools,button("批量操作",TEAL,SOFT,()->{
            if(!available())return;
            new AlertDialog.Builder(this).setTitle("全部任务 · 包含筛选外的任务")
                .setItems(new String[]{"全部暂停","继续已暂停的任务"},(dialog,which)->{
                    if(!available())return;
                    if(which==0)service.pauseAll();else {notifyPermission();service.resumeAll();}
                }).setNegativeButton("取消",null).show();
        }));
        LinearLayout options=rail(body,12);
        String[] labels={"全部","未完成","已完成","异常"};
        for(int i=0;i<labels.length;i++){
            int n=i;
            TextView item=wrap(options,chip(labels[i],i==filter,()->{filter=n;screen(2);}));
            if(i==filter)options.post(()->((HorizontalScrollView)options.getParent()).scrollTo(item.getLeft()-d(16),0));
            gap(options,8);
        }
        pendingLabel=add(body,small("正在处理任务…"),8);pendingLabel.setVisibility(View.GONE);
        downloadList=add(body,col(),3);
        emptyPanel=add(body,panel(),11);pad(emptyPanel,18,30);emptyPanel.setGravity(Gravity.CENTER);
        Icon down=put(emptyPanel,icon("download",TEAL),60,60,0,0);down.setBackground(bg(SOFT,24,0));
        emptyLabel=put(emptyPanel,txt("",17,INK,true),AUTO,AUTO,16,0);
        emptyButton=put(emptyPanel,button("新建下载",INK,MINT,()->{
            if(!transferSearch.trim().isEmpty()){transferQuery.setText("");return;}
            if(filter!=0){filter=0;screen(2);return;}
            task("","");
        }),AUTO,AUTO,18,0);
        emptyPanel.setVisibility(View.GONE);
        refreshTransfers(true);
    }
    static void updateText(TextView view,String value){
        if(!value.contentEquals(view.getText()))view.setText(value);
        int show=value.isEmpty()?View.GONE:View.VISIBLE;
        if(view.getVisibility()!=show)view.setVisibility(show);
    }
    final class TransferCard {
        final Job job;
        final LinearLayout panel,actions;
        final TextView title,phase,percent,counts,detail,lookup,diagnosis;
        final ProgressBar progress;
        int actionState=-1;
        TransferCard(Job j){
            job=j;
            panel=add(downloadList,panel(),11);
            LinearLayout row=add(panel,row(),0);
            title=flex(row,limit(txt("",16,INK,true),2));
            put(row,tap("more",MUTED,"任务选项",()->jobMenu(j)),39,37,0,0);
            action(row,()->jobMenu(j));
            LinearLayout info=add(panel,row(),8);
            phase=flex(info,limit(txt("",13,TEAL,true),2));percent=wrap(info,small(""));
            progress=put(panel,new ProgressBar(MainActivity.this,null,android.R.attr.progressBarStyleHorizontal),FULL,10,9,0);
            progress.setMax(1000);
            detail=add(panel,small(""),8);counts=add(panel,small(""),5);
            lookup=add(panel,small(""),5);diagnosis=add(panel,small(""),5);
            actions=add(panel,row(),12);
        }
        void update(boolean delayed){
            Job j=job;
            boolean active=j.active(),has=j.items.length>0;
            updateText(title,j.title);
            updateText(phase,active&&delayed?"等待引擎响应":j.status());
            phase.setTextColor(j.error.isEmpty()?TEAL:BERRY);
            updateText(percent,j.total==0?"":j.percent()+"%");
            progress.setIndeterminate(active&&j.total==0);
            progress.setProgress(j.total>0?(int)Math.min(1000,1000d*j.done/j.total):0);
            String speed=active&&!delayed?"    "+bytes(j.rate)+"/s":"";
            updateText(detail,bytes(j.done)+" / "+(j.total==0?"未知大小":bytes(j.total))+speed);
            updateText(counts,active&&!delayed?j.peers+" 节点  ·  "+j.seeds+" 做种  ·  "+j.trackerCount+" Tracker  ·  "+j.webSeedCount+" 网页源":"");
            updateText(lookup,delayed?"":service.metadataStatus(j));
            String note=j.diagnosis;
            updateText(diagnosis,active&&!delayed&&!note.isEmpty()?note+(j.retries>0?" · 已重试 "+j.retries+" 次":""):"");
            boolean pause=!j.paused&&j.error.isEmpty();
            int state=(has?1:0)|(j.choose?2:0)|(j.complete?4:0)|(pause?8:0)|(j.publicMagnet?16:0)|(j.privateTorrent?32:0);
            if(actionState==state)return;
            actionState=state;actions.removeAllViews();
            if(!j.complete&&!(j.choose&&has)){
                flex(actions,button(pause?"暂停":"继续",INK,PAPER,()->{
                    if(!available())return;
                    TransferEngine engine=service.engine;
                    if(!pause)notifyPermission();
                    service.submit(!pause,()->{
                        if(!engine.queue.contains(j)||j.complete||j.choose&&j.items.length>0)return;
                        if(pause)engine.pause(j);else engine.resume(j);
                    });
                }));
                gap(actions,9);
            }
            if(has)flex(actions,button(j.choose?"选择文件":j.complete?"查看 / 导出文件":"文件与播放",TEAL,SOFT,()->{if(j.choose)selection(j);else fileList(j);}));
            else if(!j.publicMagnet&&!j.privateTorrent)flex(actions,button("增强寻源",INK,MINT,()->enhance(j)));
            else flex(actions,button("重新寻源",TEAL,SOFT,()->reannounce(j)));
        }
    }
    void refreshTransfers(boolean force){
        if(page!=2||downloadList==null||service==null)return;
        if(!service.issue.isEmpty()){activityLabel.setText(service.issue);return;}
        if(!service.ready)return;
        TransferEngine eng=service.engine;
        boolean delayed=service.delayed();
        int count=0;long speed=0;
        ArrayList<Job> visibleJobs=new ArrayList<>();
        for(Job j:eng.queue){
            if(j.active()){count++;speed+=j.rate;}
            if(matchesJob(j,transferSearch,filter))visibleJobs.add(j);
        }
        String progress=delayed?"状态更新延迟，正在等待下载引擎响应":bytes(speed)+"/s   ·   "+count+" 个任务传输中   ·   DHT "+eng.nodes+" 节点";
        updateText(activityLabel,progress);
        pendingLabel.setVisibility(service.starting>0?View.VISIBLE:View.GONE);
        Set<Job> keep=new HashSet<>(visibleJobs);
        for(Iterator<Map.Entry<Job,TransferCard>> it=cards.entrySet().iterator();it.hasNext();){
            Map.Entry<Job,TransferCard> entry=it.next();
            if(!keep.contains(entry.getKey())){downloadList.removeView(entry.getValue().panel);it.remove();}
        }
        int index=0;
        for(Job j:visibleJobs){
            TransferCard card=cards.get(j);
            if(card==null){card=new TransferCard(j);cards.put(j,card);}
            if(downloadList.getChildAt(index)!=card.panel){
                downloadList.removeView(card.panel);downloadList.addView(card.panel,index);
            }
            card.update(delayed||"等待引擎响应".equals(j.phase));index++;
        }
        boolean empty=visibleJobs.isEmpty()&&service.starting==0;
        emptyPanel.setVisibility(empty?View.VISIBLE:View.GONE);
        if(empty){
            boolean query=!transferSearch.trim().isEmpty();
            updateText(emptyLabel,query?"没有匹配的任务":new String[]{"还没有下载任务","没有未完成的任务","暂无已完成的文件","没有异常任务"}[filter]);
            updateText(emptyButton,query?"清除搜索":filter!=0?"查看全部":"新建下载");
        }
    }
    void enhance(Job j){
        if(!available())return;
        if(!prefs.getBoolean("boost",true)){toast("请先在设置中开启「补充公共 Tracker」");return;}
        new AlertDialog.Builder(this).setTitle("确认这是公开磁链？").setMessage(PUBLIC_HINT)
            .setNegativeButton("取消",null).setPositiveButton("增强寻源",(d,i)->{
                if(!available())return;
                DownloadService srv=service;
                srv.submit(false,()->{
                    srv.refresh(j,true);
                    srv.say(j.paused?"增强寻源已开启，点继续开始下载":"已开启增强寻源");
                });
            }).show();
    }
    void reannounce(Job j){
        if(!j.active()){toast("请先继续下载并检查网络");return;}
        if(available()){DownloadService srv=service;srv.submit(false,()->srv.refresh(j,false));toast("已请求重新寻找节点");}
    }
    void jobMenu(Job j){
        LinearLayout p=col();AlertDialog a=sheet("任务详情",p);
        add(p,txt(j.title,16,INK,true),5);add(p,small(j.status()+"   ·   "+bytes(j.done)+" / "+bytes(j.total)),7);
        add(p,small(j.trackerCount+" 个 Tracker   ·   "+j.webSeedCount+" 个网页源   ·   重试 "+j.retries+" 次"),6);
        if(!j.complete&&j.items.length==0&&!j.publicMagnet&&!j.privateTorrent)
            add(p,button("增强寻源",INK,MINT,()->{a.dismiss();enhance(j);}),12);
        if(j.items.length>0)add(p,button("选择下载文件",TEAL,SOFT,()->{a.dismiss();selection(j);}),17);
        if(!j.complete)add(p,button("重新寻找节点",TEAL,SOFT,()->{a.dismiss();reannounce(j);}),8);
        if(!j.uri.isEmpty())add(p,button("复制原始磁链",TEAL,SOFT,()->copy(j.uri)),8);
        add(p,button("移除任务",BERRY,WHITE,()->{
            a.dismiss();CheckBox erase=new CheckBox(this);erase.setText("同时删除应用内已下载的文件");erase.setTextColor(INK);
            new AlertDialog.Builder(this).setTitle("移除此任务？").setMessage("不勾选会保留本地数据，重新添加同一种子时可校验。另存到手机的文件不受影响。")
                .setView(erase).setNegativeButton("取消",null).setPositiveButton("移除",(w,i)->{
                    boolean delete=erase.isChecked();if(available()){TransferEngine e=service.engine;service.submit(false,()->e.remove(j,delete));}
                }).show();
        }),14);
    }
    void selection(Job j){
        ArrayList<String> labels=new ArrayList<>();ArrayList<Integer> ids=new ArrayList<>();
        BitSet set=(BitSet)j.selected.clone();
        for(Item f:j.items)if(!f.skip){labels.add(f.path+"   ·   "+bytes(f.size));ids.add(f.index);}
        boolean[] state=new boolean[labels.size()];for(int i=0;i<state.length;i++)state[i]=set.get(ids.get(i));
        AlertDialog a=new AlertDialog.Builder(this).setTitle("选择下载文件")
            .setMultiChoiceItems(labels.toArray(new String[0]),state,(w,i,yes)->set.set(ids.get(i),yes))
            .setNeutralButton("全选 / 清空",null).setNegativeButton("取消",null).setPositiveButton("开始下载",null).show();
        a.getButton(-3).setOnClickListener(v->{boolean on=set.cardinality()<ids.size();
            for(int k=0;k<state.length;k++){state[k]=on;set.set(ids.get(k),on);a.getListView().setItemChecked(k,on);}});
        a.getButton(-1).setOnClickListener(v->{
            if(set.isEmpty()){toast("请至少选择一个文件");return;}
            if(available()){a.dismiss();TransferEngine e=service.engine;service.submit(true,()->e.select(j,set));}
        });
    }
    String mime(Item i){
        String name=i.name();String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        String m=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if(m==null&&ext.equals("mkv"))m="video/x-matroska";
        return m==null?"application/octet-stream":m;
    }
    boolean playable(Item i){return mime(i).startsWith("video/")||mime(i).startsWith("audio/");}
    void fileList(Job j){
        ArrayList<String> labels=new ArrayList<>();ArrayList<Item> shown=new ArrayList<>();
        for(Item f:j.items)if(!f.skip&&j.picked(f.index)){
            labels.add(f.name()+"\n"+bytes(f.size)+"   ·   "+(playable(f)?"播放":j.complete?"另存":"下载中"));shown.add(f);
        }
        new AlertDialog.Builder(this).setTitle("已选文件  ·  "+shown.size()).setItems(labels.toArray(new String[0]),(w,n)->fileOptions(j,shown.get(n)))
            .setNegativeButton("关闭",null).setNeutralButton("修改选择",(w,n)->selection(j)).show();
    }
    void fileOptions(Job j,Item f){
        LinearLayout p=col();AlertDialog dlg=sheet("文件",p);
        add(p,txt(f.path,15,INK,true),0);add(p,small(bytes(f.size)+"   ·   "+j.status()),7);
        if(playable(f))add(p,button(j.complete?"播放":"边下边播",WHITE,INK,()->{dlg.dismiss();playFile(j,f);}),15);
        if(j.complete)add(p,button("另存到手机",TEAL,SOFT,()->{
            try{File file=f.locate(j.folder);exportPath=file.getAbsolutePath();
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime(f)).putExtra(Intent.EXTRA_TITLE,f.name()),12);dlg.dismiss();}
            catch(Exception e){toast("无法打开保存位置");}
        }),9);
        else add(p,small("任务完成后可另存。播放需要足够的可用节点和设备支持的编码。"),12);
    }

    void player(){
        bar("播放",false);
        Sea sea=add(body,new Sea(this),16);pad(sea,18,20);
        add(sea,txt("在线播放",23,WHITE,true),0);
        add(sea,txt("HTTPS 直链  /  本地视频",13,0xffbeeee4,false),5);
        LinearLayout ops=add(sea,row(),28);
        flex(ops,button("输入链接",INK,MINT,this::direct));gap(ops,10);
        flex(ops,button("本地视频",WHITE,0x333cc6bb,()->pick(true)));
        head(body,"任务中的影音","全部任务  ›",()->screen(2));
        int n=0;LinearLayout media=add(body,panel(),7);
        if(service!=null)for(Job j:service.engine.queue)for(Item item:j.items){
            if(n>=40||!j.picked(item.index)||!playable(item))continue;
            LinearLayout r=add(media,row(),0);
            LinearLayout info=flex(r,col());add(info,limit(txt(item.name(),15,INK,true),2),0);add(info,small(j.status()+"   ·   "+j.percent()+"%"),5);
            put(r,icon("play",TEAL),44,48,0,0);action(r,()->playFile(j,item));n++;
        }
        if(n==0){add(media,txt("边下边播",15,INK,true),0);add(media,small("添加含视频的任务后，可在这里播放已选文件。拖动时间轴时，会优先下载对应分片。"),7);}
        head(body,"开放短片",null,null);
        LinearLayout open=add(body,panel(),7);pad(open,12,3);
        for(Hit h:local(""))if(!TextUtils.isEmpty(h.stream))result(open,h);
        add(body,small("点播放图标可从原站预览。支持的音视频编码取决于手机系统。"),16);
    }
    void direct(){
        LinearLayout p=col();AlertDialog a=sheet("直链播放",p);
        EditText input=add(p,edit("https://…/video.mp4",false),4);
        add(p,small("使用可直接播放的 HTTPS 视频地址。磁链请先添加至下载任务。"),10);
        add(p,button("开始播放",WHITE,INK,()->{
            Uri url=Uri.parse(input.getText().toString().trim());
            if(!"https".equals(url.getScheme())||TextUtils.isEmpty(url.getHost())||url.getUserInfo()!=null){toast("请输入有效的 HTTPS 视频直链");return;}
            a.dismiss();watch(url,"在线播放",url.toString());
        }),14);
    }
    void playFile(Job j,Item f){
        if(!available())return;
        if(!j.complete&&!j.active()){toast("请在下载页恢复任务后播放");return;}
        String key=j.id+"/"+f.index;
        TransferEngine e=service.engine;
        service.submit(false,()->{
            Uri u=j.complete?Uri.fromFile(f.locate(j.folder)):Uri.parse(e.stream(j,f,mime(f)));
            ui.post(()->{if(visible&&!isDestroyed())watch(u,f.name(),key);});
        });
    }
    void watch(Uri url,String title,String key){
        Intent i=new Intent(this,PlayerActivity.class);i.setData(url);i.putExtra("title",title);i.putExtra("key",key);
        try{startActivity(i);}catch(Exception ex){toast("无法启动播放器");}
    }
    void pick(boolean media){
        Intent open=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(media?"video/*":"*/*");
        try{startActivityForResult(open,media?11:10);}catch(Exception e){toast("未找到系统文件选择器");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri u=data.getData();if(!"content".equals(u.getScheme())){toast("请选择本机文档");return;}
        if(req==10){
            LinearLayout p=col();AlertDialog a=sheet("导入种子文件",p);
            add(p,small("请选择不超过 12 MB 的 .torrent 种子。仅下载有权访问的文件，BT 传输会共享分片并消耗流量。"),4);
            add(p,button("先选文件",WHITE,INK,()->begin(a,"","",u,true)),14);
            add(p,button("下载全部",TEAL,SOFT,()->begin(a,"","",u,false)),10);
        }else if(req==11)watch(u,"本地视频",u.toString());
        else if(req==12&&!exportPath.isEmpty()){
            File file=new File(exportPath);exportPath="";
            toast("正在另存，请保持应用运行");
            files.execute(()->{
                try(InputStream in=new FileInputStream(file);OutputStream out=getContentResolver().openOutputStream(u,"w")){
                    if(out==null)throw new IOException();
                    byte[] buf=new byte[262144];int n;
                    while((n=in.read(buf))!=-1)out.write(buf,0,n);
                    out.flush();
                }catch(Exception ex){ui.post(()->toast("另存失败，请检查剩余空间"));return;}
                ui.post(()->toast("已另存到手机"));
            });
        }
    }
}

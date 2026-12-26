package io.magnetswell.app;
import android.graphics.*;
import android.view.View;
import android.app.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Properties;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="zh-rCN-w384dp-h800dp-xhdpi",manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RenderAndroid {
  static android.widget.CheckBox checkbox(View v){
    if(v instanceof android.widget.CheckBox)return (android.widget.CheckBox)v;
    if(v instanceof android.view.ViewGroup){
      android.view.ViewGroup g=(android.view.ViewGroup)v;
      for(int i=0;i<g.getChildCount();i++){
        android.widget.CheckBox c=checkbox(g.getChildAt(i));
        if(c!=null)return c;
      }
    }
    return null;
  }
  @Test public void drawPages() throws Exception {
    DownloadService srv=Robolectric.buildService(DownloadService.class).create().get();
    srv.loop.submit(()->{}).get();
    Assert.assertTrue(srv.ready);
    org.robolectric.shadows.ShadowApplication.getInstance().setComponentNameAndServiceForBindService(
        new android.content.ComponentName(srv, DownloadService.class),srv.onBind(new android.content.Intent()));
    MainActivity a=Robolectric.buildActivity(MainActivity.class).create().get();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    Assert.assertSame(srv,a.service);
    int width=768, height=1600;
    for(int i:new int[]{0,1,3,2}){
      a.screen(i);
      a.root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
      a.root.layout(0,0,width,height);
      Bitmap frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
      a.root.draw(new Canvas(frame));
      try(OutputStream out=new FileOutputStream("page"+i+".png")){
        if(!frame.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException();
      }
      System.out.println("page="+i+" density="+a.getResources().getDisplayMetrics().density+" height="+a.body.getHeight());
    }
    srv.onStartCommand(new android.content.Intent(),0,1);
    Assert.assertTrue(srv.foreground);
    srv.endForeground();
    Assert.assertFalse(srv.foreground);
    // Exercise a queue without loading the native library on an Android host.
    Properties props=new Properties();
    props.setProperty("title","Ubuntu 公开测试");props.setProperty("paused","true");
    props.setProperty("id","a3b4136a174e30b121a6bb6ab75b577ea7eda5f3");
    TransferEngine.Job job=new TransferEngine.Job(props,srv.getFilesDir());
    srv.engine.queue.add(job);
    a.refreshTransfers(true);
    Assert.assertTrue(DownloadService.resumable(job));
    View card=a.downloadList.getChildAt(0);
    Assert.assertNotNull(card);
    job.total=1024;job.done=512;
    a.refreshTransfers(false);
    Assert.assertSame(card,a.downloadList.getChildAt(0));
    a.transferQuery.setText("UBUNTU");
    Assert.assertSame(card,a.downloadList.getChildAt(0));
    a.transferQuery.setText("A3B4136A");
    Assert.assertEquals(1,a.downloadList.getChildCount());
    a.transferQuery.setText("nomatch");
    Assert.assertEquals(0,a.downloadList.getChildCount());
    a.transferQuery.setText("");
    Assert.assertEquals(1,a.downloadList.getChildCount());
    job.error="测试异常";
    Assert.assertFalse(DownloadService.resumable(job));
    Assert.assertTrue(MainActivity.matchesJob(job,"",3));
    job.error="";job.complete=true;
    Assert.assertFalse(DownloadService.resumable(job));
    srv.engine.queue.remove(job);
    a.refreshTransfers(false);
    Assert.assertEquals(0,a.cards.size());
    CountDownLatch reading=new CountDownLatch(1),release=new CountDownLatch(1),returned=new CountDownLatch(1);
    AtomicBoolean ran=new AtomicBoolean(false);
    srv.prepare(()->{
        reading.countDown();release.await(5,TimeUnit.SECONDS);
        returned.countDown();return ()->ran.set(true);
    });
    Assert.assertTrue(reading.await(5,TimeUnit.SECONDS));
    srv.pauseAll();
    release.countDown();
    Assert.assertTrue(returned.await(5,TimeUnit.SECONDS));
    srv.http.shutdown();Assert.assertTrue(srv.http.awaitTermination(5,TimeUnit.SECONDS));
    srv.loop.submit(()->{}).get();
    Assert.assertFalse(ran.get());
    a.screen(0);
    a.search.setText("ubuntu");
    a.screen(1);a.sourcesSet(false);a.screen(0);
    Assert.assertEquals(15,a.count());
    a.task("","");
    Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
    Assert.assertFalse(checkbox(dialog.getWindow().getDecorView()).isChecked());
    dialog.dismiss();
    a.task("magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c","Big Buck Bunny");
    dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
    Assert.assertTrue(checkbox(dialog.getWindow().getDecorView()).isChecked());
    dialog.dismiss();
    a.service=null;
    srv.onDestroy();
  }
}

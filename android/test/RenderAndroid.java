package io.magnetswell.app;
import android.graphics.*;
import android.view.View;
import android.app.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="zh-rCN-w384dp-h800dp-xhdpi",manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RenderAndroid {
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
    a.screen(0);
    a.search.setText("ubuntu");
    a.screen(1);a.sourcesSet(false);a.screen(0);
    Assert.assertEquals(15,a.count());
    a.task("","");
    org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss();
    a.service=null;
    srv.onDestroy();
  }
}

package io.magnetswell.app;
import android.app.Dialog;
import android.view.View;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE)
public class Smoke {
  @Test public void screens() {
    MainActivity a=Robolectric.buildActivity(MainActivity.class).create().get();
    assertNotNull(a.search);
    for(int i=0;i<4;i++){
      a.screen(i);
      assertEquals(i,a.page);
      assertEquals(4,a.nav.getChildCount());
      assertTrue(a.nav.getChildAt(i).isSelected());
      assertTrue(a.body.getChildCount()>0);
      a.root.measure(View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2200,View.MeasureSpec.EXACTLY));
      a.root.layout(0,0,1080,2200);
      System.out.println("page="+i+" title="+a.nav.getChildAt(i).getContentDescription()+" body="+a.body.getChildCount());
    }
    a.screen(0);
    a.task("","");
    Dialog d=ShadowDialog.getLatestDialog();
    assertNotNull(d);
    assertTrue(d.isShowing());
    System.out.println("taskDialog=true");
    d.dismiss();
  }
}

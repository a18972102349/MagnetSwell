package io.magnetswell.app;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.*;
import android.util.*;
import android.view.*;
import android.widget.*;

abstract class Ui extends Activity {
    static final int INK=0xff122539,TEAL=0xff007a6b,MINT=0xff40ebc8,SOFT=0xffdff7f0,MUTED=0xff5b6e7c,
        PAPER=0xfff4f7fa,LINE=0xffe1e9ee,WHITE=Color.WHITE,BERRY=0xffc84f46;
    static final int FULL=-1,AUTO=-2;
    int d(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    void pad(View v,int h,int w){v.setPadding(d(h),d(w),d(h),d(w));}
    GradientDrawable bg(int color,int corner,int border){
        GradientDrawable a=new GradientDrawable();a.setColor(color);a.setCornerRadius(d(corner));
        if(border!=0)a.setStroke(d(1),border);return a;
    }
    LinearLayout box(boolean horiz){
        LinearLayout l=new LinearLayout(this);l.setOrientation(horiz?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(horiz){l.setGravity(Gravity.CENTER_VERTICAL);l.setBaselineAligned(false);}return l;
    }
    LinearLayout row(){return box(true);}
    LinearLayout col(){return box(false);}
    <T extends View> T put(LinearLayout p,T v,int w,int h,int top,float weight){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(w<=0?w:d(w),h<=0?h:d(h),weight);
        lp.topMargin=d(top);p.addView(v,lp);return v;
    }
    <T extends View> T add(LinearLayout p,T v,int top){return put(p,v,FULL,AUTO,top,0);}
    <T extends View> T flex(LinearLayout p,T v){return put(p,v,0,AUTO,0,1);}
    <T extends View> T wrap(LinearLayout p,T v){return put(p,v,AUTO,AUTO,0,0);}
    void gap(LinearLayout p,int n){put(p,new Space(this),n,1,0,0);}
    void divider(LinearLayout p){View v=new View(this);v.setBackgroundColor(LINE);p.addView(v,new LinearLayout.LayoutParams(FULL,1));}
    TextView txt(String s,float size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        t.setIncludeFontPadding(false);t.setGravity(Gravity.CENTER_VERTICAL);t.setLineSpacing(d(2),1f);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL),Typeface.BOLD);
        return t;
    }
    TextView small(String s){return txt(s,12,MUTED,false);}
    <T extends TextView> T limit(T t,int lines){t.setMaxLines(lines);t.setEllipsize(TextUtils.TruncateAt.END);return t;}
    void action(View v,Runnable call){
        v.setClickable(true);v.setFocusable(true);
        if(v instanceof LinearLayout || v instanceof FrameLayout || v instanceof TextView || v instanceof Icon)
            v.setForeground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x200c8677),null,bg(WHITE,13,0)));
        v.setOnClickListener(x->call.run());
    }
    TextView button(String s,int color,int fill,Runnable run){
        TextView t=txt(s,14,color,true);t.setGravity(Gravity.CENTER);t.setMinHeight(d(43));pad(t,14,9);
        t.setBackground(bg(fill,13,fill==WHITE?LINE:0));action(t,run);return t;
    }
    TextView chip(String s,boolean chosen,Runnable run){
        TextView t=button(s,chosen?WHITE:INK,chosen?TEAL:WHITE,run);t.setMinHeight(d(36));t.setTextSize(13);pad(t,13,8);
        t.setBackground(bg(chosen?TEAL:WHITE,20,chosen?0:LINE));return t;
    }
    TextView label(String s,int c,int fill){
        TextView t=txt(s,11,c,true);pad(t,7,4);t.setBackground(bg(fill,7,0));return t;
    }
    LinearLayout panel(){LinearLayout x=col();x.setBackground(bg(WHITE,19,LINE));pad(x,15,14);return x;}
    LinearLayout rail(LinearLayout p,int y){
        HorizontalScrollView s=new HorizontalScrollView(this);s.setHorizontalScrollBarEnabled(false);s.setOverScrollMode(2);
        LinearLayout x=row();s.addView(x);add(p,s,y);return x;
    }
    LinearLayout head(LinearLayout p,String s,String a,Runnable r){
        LinearLayout line=add(p,row(),20);flex(line,txt(s,18,INK,true));
        if(a!=null){TextView t=wrap(line,txt(a,13,TEAL,true));pad(t,2,9);action(t,r);}
        return line;
    }
    EditText edit(String hint,boolean single){
        EditText text=new EditText(this);text.setTextColor(INK);text.setTextSize(15);text.setHint(hint);
        text.setHintTextColor(0xff788a96);text.setBackground(bg(PAPER,13,0));pad(text,12,12);
        text.setSingleLine(single);if(!single){text.setMinLines(2);text.setMaxLines(5);text.setGravity(Gravity.TOP);}
        text.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|(single?0:InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        return text;
    }
    void colorSwitch(Switch sw){
        int[][] states={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{TEAL,0xff93a4b0}));
        sw.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{0xff8cdfce,0xffd8e0e5}));
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    void alert(String title,String msg){new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("好",null).show();}
    AlertDialog sheet(String title,LinearLayout body){
        ScrollView scroll=new ScrollView(this);pad(body,20,12);scroll.addView(body);
        AlertDialog a=new AlertDialog.Builder(this).setTitle(title).setView(scroll).setNegativeButton("关闭",null).create();
        a.show();return a;
    }
    Icon icon(String kind,int c){return new Icon(this,kind,c);}
    Icon tap(String kind,int c,String name,Runnable a){Icon ic=icon(kind,c);ic.setContentDescription(name);action(ic,a);return ic;}
    static final class Icon extends View{
        final String kind;final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        Icon(Context c,String s,int color){super(c);kind=s;ink.setStrokeWidth(1.8f);ink.setColor(color);
            ink.setStrokeCap(Paint.Cap.ROUND);ink.setStrokeJoin(Paint.Join.ROUND);}
        @Override protected void onDraw(Canvas g){
            super.onDraw(g);float u=Math.min(getWidth(),getHeight())/(kind.equals("logo")?24f:Math.min(getWidth(),getHeight())>30*getResources().getDisplayMetrics().density?39f:27f);
            g.translate(getWidth()*.5f,getHeight()*.5f);g.scale(u,u);g.translate(-12,-12);
            ink.setStyle(Paint.Style.STROKE);Path p=new Path();
            switch(kind){
                case "logo": ink.setStrokeWidth(2.6f);p.moveTo(4,11);p.cubicTo(8,11,8,5,12,5);p.cubicTo(16,5,16,11,20,11);
                    p.moveTo(4,17);p.cubicTo(8,17,8,11,12,11);p.cubicTo(16,11,16,17,20,17);break;
                case "find":g.drawCircle(10,10,7,ink);g.drawLine(15,15,21,21,ink);break;
                case "sites":for(int i=0;i<4;i++){float x=3+10*(i%2),y=3+10*(i/2);g.drawRoundRect(x,y,x+7,y+7,2,2,ink);}break;
                case "download":p.moveTo(12,3);p.lineTo(12,15);p.moveTo(7,10);p.lineTo(12,15);p.lineTo(17,10);
                    p.moveTo(3,15);p.lineTo(3,18);p.quadTo(3,21,6,21);p.lineTo(18,21);p.quadTo(21,21,21,18);p.lineTo(21,15);break;
                case "play":g.drawCircle(12,12,9,ink);
                case "go":ink.setStyle(Paint.Style.FILL);p.moveTo(10,7.9f);p.lineTo(16,12);p.lineTo(10,16.1f);p.close();break;
                case "plus":g.drawLine(12,5,12,19,ink);g.drawLine(5,12,19,12,ink);break;
                case "next":p.moveTo(9,6);p.lineTo(15,12);p.lineTo(9,18);break;
                case "back":p.moveTo(15,5);p.lineTo(8,12);p.lineTo(15,19);break;
                case "arrow":p.moveTo(5,12);p.lineTo(19,12);p.moveTo(13,6);p.lineTo(19,12);p.lineTo(13,18);break;
                case "link":p.moveTo(6,18);p.lineTo(18,6);p.moveTo(7,6);p.lineTo(18,6);p.lineTo(18,17);break;
                case "pause":ink.setStrokeWidth(3);g.drawLine(9,6,9,18,ink);g.drawLine(15,6,15,18,ink);break;
                case "more":ink.setStyle(Paint.Style.FILL);for(int i=5;i<21;i+=7)g.drawCircle(i,12,1.8f,ink);break;
                case "filter":for(int i=0;i<3;i++){int y=5+7*i,x=i==1?8:16;g.drawLine(3,y,x-2,y,ink);g.drawLine(x+2,y,21,y,ink);g.drawCircle(x,y,2,ink);}break;
                case "file":p.moveTo(5,3);p.lineTo(14,3);p.lineTo(19,8);p.lineTo(19,21);p.lineTo(5,21);p.close();p.moveTo(14,3);p.lineTo(14,8);p.lineTo(19,8);g.drawLine(9,12,15,12,ink);g.drawLine(9,16,13,16,ink);break;
                case "cloud":p.moveTo(7,18);p.cubicTo(0,18,1,8,7,9);p.cubicTo(9,2,19,4,19,11);p.cubicTo(24,11,23,18,18,18);p.close();break;
                case "check":p.moveTo(4,13);p.lineTo(10,18);p.lineTo(20,6);break;
                case "star":for(int k=0;k<=10;k++){double a=Math.PI*k/5-Math.PI/2;int radius=k%2==0?10:5;
                    float x=(float)(12+radius*Math.cos(a)),y=(float)(12+radius*Math.sin(a));if(k==0)p.moveTo(x,y);else p.lineTo(x,y);}p.close();break;
            }
            g.drawPath(p,ink);
        }
    }
    // Two families of contour lines give the header its own resolution-independent wave illustration.
    static class Sea extends LinearLayout{
        final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        Sea(Context c){super(c);setWillNotDraw(false);setOrientation(VERTICAL);
            GradientDrawable panel=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff10263c,0xff0a3544,0xff075950});
            panel.setCornerRadius(23*getResources().getDisplayMetrics().density);setBackground(panel);setClipToOutline(true);}
        @Override protected void onDraw(Canvas g){
            super.onDraw(g);float w=getWidth(),h=getHeight();
            int level=g.save();Path clip=new Path();float r=getResources().getDisplayMetrics().density*23;
            clip.addRoundRect(0,0,w,h,r,r,Path.Direction.CW);g.clipPath(clip);
            pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(w*.0022f);
            for(int j=0;j<2;j++)for(int i=0;i<=24;i++){
                float f=i/24f;int hue=j==0?0xff43ffd3:0xff65adf8;
                pen.setShader(new LinearGradient(w*.27f,0,w*.79f,0,hue&0xffffff,hue,Shader.TileMode.CLAMP));
                pen.setAlpha((int)((j==0?160:100)*(1-.86*f)));
                Path p=new Path();p.moveTo(w*(.22f+j*.09f),h*(.64f+f*.45f));
                p.cubicTo(w*.68f,h*(.78f-j*.25f),w*(.71f+f*.13f),h*(-.35f+j*.23f+f*.82f),w*1.06f,h*(.29f+j*.21f-f*.4f));
                g.drawPath(p,pen);
            }
            g.restoreToCount(level);
        }
    }
}

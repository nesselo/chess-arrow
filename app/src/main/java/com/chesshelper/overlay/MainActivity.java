package com.chesshelper.overlay;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final String TAG = "ChessArrowV2";
    private TextView status;
    static volatile boolean running;
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView scroll = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL); l.setPadding(dp(20),dp(24),dp(20),dp(20));
        l.setBackgroundColor(0xff101923); scroll.addView(l);
        TextView title = text("CHESS ARROW  /  V2", 26, 0xff70e5b3); l.addView(title);
        l.addView(text("Шахматный анализ • тренировка", 17, 0xffd5e0ed));
        status = text("", 15, 0xffc7d7e6); l.addView(status);
        l.addView(button("1. Разрешение на оверлей", v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:"+getPackageName())))));
        l.addView(button("2. Запустить оверлей", v -> {
            if (!Settings.canDrawOverlays(this)) { Toast.makeText(this,"Сначала выдай разрешение",Toast.LENGTH_SHORT).show(); return; }
            startForegroundService(new Intent(this,OverlayService.class));
            new Handler(Looper.getMainLooper()).postDelayed(this::refresh,500);
        }));
        l.addView(button("Остановить оверлей",v -> { stopService(new Intent(this,OverlayService.class)); new Handler(Looper.getMainLooper()).postDelayed(this::refresh,300); }));
        l.addView(text("Предпросмотр • демонстрация, не расчёт",14,0xffa6bbcf));
        ArrowView preview = new ArrowView(this,true);
        l.addView(preview,new LinearLayout.LayoutParams(-1,dp(300)));
        l.addView(text("Termux: python overlay_bridge.py test\nДля анализа: python overlay_bridge.py live (нужен chess_helper.py).\nИспользуй в тренировках и анализе, где подсказки разрешены.",14,0xffa6bbcf));
        setContentView(scroll);
    }
    @Override protected void onResume(){super.onResume();refresh();}
    private void refresh(){if(status!=null)status.setText("Разрешение: "+(Settings.canDrawOverlays(this)?"есть":"нет")+"  •  Сервис: "+(running?"работает":"выключен"));}
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(8),0,dp(8));return t;}
    private Button button(String s,View.OnClickListener c){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(c);return b;}

    static class Arrow {
        final float x1,y1,x2,y2,w,r; final int color; final String badge;
        Arrow(float x1,float y1,float x2,float y2,float w,float r,int c,String badge){this.x1=x1;this.y1=y1;this.x2=x2;this.y2=y2;this.w=w;this.r=r;this.color=c;this.badge=badge;}
        static float number(JSONObject o,String key,double def) throws JSONException {
            double n=o.optDouble(key,def); if(!Double.isFinite(n)||Math.abs(n)>100000)throw new JSONException("invalid "+key);return (float)n;
        }
        static Arrow read(JSONObject o) throws JSONException {
            for(String k:new String[]{"x1","y1","x2","y2"})if(!o.has(k))throw new JSONException("missing "+k);
            int c;try{c=Color.parseColor(o.optString("color","#43E5A0"));}catch(IllegalArgumentException ex){c=0xff43e5a0;}
            return new Arrow(number(o,"x1",0),number(o,"y1",0),number(o,"x2",0),number(o,"y2",0),Math.max(3,number(o,"w",18)),Math.max(0,number(o,"r",22)),c,o.optString("badge",""));
        }
    }
    static class Frame {
        final List<Arrow> arrows; final String label,detail; final long ttl; final float boardTop,boardBottom; final boolean demo;
        Frame(List<Arrow>a,String l,String d,long t,float top,float bottom,boolean demo){arrows=a;label=l;detail=d;ttl=t;boardTop=top;boardBottom=bottom;this.demo=demo;}
        static Frame read(JSONObject j)throws JSONException{
            JSONArray a=j.getJSONArray("arrows"); if(a.length()>12)throw new JSONException("too many arrows");
            List<Arrow> list=new ArrayList<>();for(int i=0;i<a.length();i++)list.add(Arrow.read(a.getJSONObject(i)));
            return new Frame(list,j.optString("label",""),j.optString("detail",""),Math.max(250,Math.min(600000,j.optLong("ttl",15000))), (float)j.optDouble("board_top",-1),(float)j.optDouble("board_bottom",-1),j.optBoolean("demo",false));
        }
    }
    static class ArrowView extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG); final boolean preview;
        Frame frame; boolean hidden; long until; final Runnable hide=()->clear();
        ArrowView(Context c,boolean preview){super(c);this.preview=preview;}
        float dp(float n){return n*getResources().getDisplayMetrics().density;}
        void show(Frame f){frame=f;hidden=false;until=SystemClock.uptimeMillis()+f.ttl;removeCallbacks(hide);postDelayed(hide,f.ttl);invalidate();}
        void clear(){removeCallbacks(hide);frame=null;hidden=false;invalidate();}
        void visible(boolean yes){hidden=!yes;invalidate();}
        @Override protected void onDetachedFromWindow(){removeCallbacks(hide);super.onDetachedFromWindow();}
        void paint(int color,Paint.Style style,float width){p.setColor(color);p.setStyle(style);p.setStrokeWidth(width);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.clearShadowLayer();}
        @Override protected void onDraw(Canvas c){super.onDraw(c);if(hidden)return;
            Frame f=frame;
            if(preview){float s=Math.min(getWidth()/8f,(getHeight()-dp(48))/8f),x=(getWidth()-8*s)/2,y=dp(4);for(int i=0;i<8;i++)for(int j=0;j<8;j++){paint((i+j)%2==0?0xffb7c8bf:0xff55756f,Paint.Style.FILL,0);c.drawRect(x+i*s,y+j*s,x+(i+1)*s,y+(j+1)*s,p);}
                f=new Frame(Arrays.asList(new Arrow(x+4.5f*s,y+6.5f*s,x+4.5f*s,y+4.5f*s,s*.16f,s*.28f,0xff43e5a0,"1"),new Arrow(x+6.5f*s,y+7.5f*s,x+5.5f*s,y+5.5f*s,s*.12f,s*.24f,0xff69b8ff,"2"),new Arrow(x+3.5f*s,y+1.5f*s,x+3.5f*s,y+3.5f*s,s*.12f,s*.24f,0xffff667d,"!")),"1 • e2 → e4","ДЕМО  •  Альтернатива  •  Риск",600000,y,y+s*8,true);
            }
            if(f==null)return;
            for(int i=f.arrows.size()-1;i>=0;i--) drawArrow(c,f.arrows.get(i),f.demo&&!preview);
            drawCard(c,f);
            if(!preview&&frame!=null&&until>SystemClock.uptimeMillis())postInvalidateDelayed(250);
        }
        void drawArrow(Canvas c,Arrow a,boolean normalized){
            float x1=a.x1,y1=a.y1,x2=a.x2,y2=a.y2,w=a.w,r=a.r;
            if(normalized){float s=Math.min(getWidth(),getHeight())*.78f;float x=(getWidth()-s)/2,y=(getHeight()-s)/2;x1=x+a.x1*s;y1=y+a.y1*s;x2=x+a.x2*s;y2=y+a.y2*s;w*=s;r*=s;}
            float len=(float)Math.hypot(x2-x1,y2-y1);if(len<2)return;
            w=Math.min(w,len*.22f);r=Math.min(r,len*.22f);float ux=(x2-x1)/len,uy=(y2-y1)/len;
            float head=Math.min(len*.48f,w*2.7f),half=w*1.35f;
            float sx=x1+ux*r,sy=y1+uy*r,bx=x2-ux*head,by=y2-uy*head;
            Path path=new Path();path.moveTo(sx-uy*w/2,sy+ux*w/2);path.lineTo(bx-uy*w/2,by+ux*w/2);path.lineTo(bx-uy*half,by+ux*half);path.lineTo(x2,y2);path.lineTo(bx+uy*half,by-ux*half);path.lineTo(bx+uy*w/2,by-ux*w/2);path.lineTo(sx+uy*w/2,sy-ux*w/2);path.close();
            float outline=Math.max(dp(1.3f),w*.19f);
            paint(0xe9101923,Paint.Style.STROKE,outline*2);c.drawPath(path,p);if(r>0)c.drawCircle(x1,y1,r,p);
            paint(a.color,Paint.Style.FILL,0);c.drawPath(path,p);
            paint(a.color,Paint.Style.STROKE,Math.max(dp(1.5f),w*.35f));if(r>0)c.drawCircle(x1,y1,r,p);
            if(!a.badge.isEmpty()&&r>dp(5)){paint(0xe9101923,Paint.Style.FILL,0);c.drawCircle(x1,y1,r*.72f,p);paint(Color.WHITE,Paint.Style.FILL,0);p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextAlign(Paint.Align.CENTER);p.setTextSize(Math.max(dp(10),r*1.05f));c.drawText(a.badge,x1,y1-(p.ascent()+p.descent())/2,p);}
        }
        String fit(String s,float max){if(p.measureText(s)<=max)return s;int n=p.breakText(s,true,Math.max(0,max-p.measureText("…")),null);return s.substring(0,n)+"…";}
        void drawCard(Canvas c,Frame f){if(f.label.isEmpty()&&f.detail.isEmpty())return;
            float margin=dp(10),left=margin,right=getWidth()-margin, h=dp(56),top=dp(12);
            if(preview)top=getHeight()-h;else if(f.boardTop>=h+dp(18))top=f.boardTop-h-dp(6);else if(f.boardBottom>=0&&f.boardBottom+h+dp(12)<getHeight())top=f.boardBottom+dp(6);
            float width=Math.max(10,right-left-dp(22));paint(0xf0101923,Paint.Style.FILL,0);c.drawRoundRect(left,top,right,top+h,dp(12),dp(12),p);
            paint(0xff43e5a0,Paint.Style.FILL,0);c.drawRoundRect(left+dp(3),top+dp(10),left+dp(6),top+h-dp(10),dp(2),dp(2),p);
            p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextAlign(Paint.Align.LEFT);p.setTextSize(dp(14));c.drawText(fit(f.label,width),left+dp(12),top+dp(21),p);
            String suffix=preview?"":String.format(Locale.US,"  •  %.1f с",Math.max(0,until-SystemClock.uptimeMillis())/1000.0);
            paint(0xffd1deeb,Paint.Style.FILL,0);p.setTypeface(Typeface.DEFAULT);p.setTextSize(dp(11));c.drawText(fit(f.detail,width-p.measureText(suffix))+suffix,left+dp(12),top+dp(42),p);
        }
    }
    public static class OverlayService extends Service {
        WindowManager wm; ArrowView view; volatile ServerSocket srv; volatile boolean stopping; ExecutorService workers;
        final Handler main=new Handler(Looper.getMainLooper());
        @Override public IBinder onBind(Intent i){return null;}
        @Override public int onStartCommand(Intent i,int flags,int id){
            if(view!=null)return START_NOT_STICKY;
            NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel("overlay","Chess Arrow V2",NotificationManager.IMPORTANCE_LOW));
            PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            startForeground(1,new Notification.Builder(this,"overlay").setContentTitle("Chess Arrow V2").setContentText("Оверлей активен • нажми для настроек").setSmallIcon(android.R.drawable.ic_menu_compass).setContentIntent(open).setOngoing(true).build());
            if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY;}
            wm=getSystemService(WindowManager.class);view=new ArrowView(this,false);
            WindowManager.LayoutParams p=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT);
            p.gravity=Gravity.TOP|Gravity.LEFT;
            if(Build.VERSION.SDK_INT>=28)p.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            // Android 12+ blocks touches through sufficiently opaque untrusted overlays.
            p.alpha=0.79f;
            try{wm.addView(view,p);}catch(RuntimeException e){Log.e(TAG,"overlay",e);view=null;stopSelf();return START_NOT_STICKY;}
            stopping=false;workers=Executors.newSingleThreadExecutor();running=true;workers.execute(this::serve);return START_NOT_STICKY;
        }
        void serve(){try(ServerSocket server=new ServerSocket()){srv=server;if(stopping)return;server.setReuseAddress(true);server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),8765),8);while(!stopping){try(Socket socket=server.accept()){handle(socket);}catch(IOException e){if(!stopping)Log.w(TAG,"client",e);}}}catch(IOException e){if(!stopping){Log.e(TAG,"server",e);main.post(this::stopSelf);}}}
        void handle(Socket s)throws IOException{
            s.setSoTimeout(1200);InputStream in=new BufferedInputStream(s.getInputStream());ByteArrayOutputStream h=new ByteArrayOutputStream();int c,tail=0;
            while((c=in.read())!=-1){h.write(c);tail=(tail<<8)|c;if(tail==0x0d0a0d0a)break;if(h.size()>8192){reply(s,400,"header too large");return;}}
            String[] lines=h.toString("UTF-8").split("\r\n");String[] req=lines[0].split(" ");if(req.length<2){reply(s,400,"invalid request");return;}
            String path=req[1];if("/health".equals(path)){reply(s,200,"v2");return;}
            if(!"POST".equals(req[0])){reply(s,400,"POST required");return;}
            int n=0;try{for(String line:lines)if(line.toLowerCase(Locale.ROOT).startsWith("content-length:"))n=Integer.parseInt(line.substring(15).trim());}catch(NumberFormatException e){reply(s,400,"length");return;}
            if(n<0||n>65536){reply(s,400,"length");return;}byte[] b=new byte[n];new DataInputStream(in).readFully(b);
            try{
                JSONObject j=n==0?new JSONObject():new JSONObject(new String(b,StandardCharsets.UTF_8));Runnable action;
                switch(path){case "/arrow": Frame f=Frame.read(j);action=()->{if(view!=null)view.show(f);};break;
                    case "/clear":action=()->{if(view!=null)view.clear();};break;
                    case "/visibility":boolean yes=j.optBoolean("visible",true);action=()->{if(view!=null)view.visible(yes);};break;
                    default:reply(s,404,"unknown path");return;}
                CountDownLatch done=new CountDownLatch(1);main.post(()->{try{action.run();}finally{done.countDown();}});
                if(!done.await(700,TimeUnit.MILLISECONDS)){reply(s,503,"UI busy");return;}reply(s,200,"ok");
            }catch(JSONException|IllegalArgumentException e){reply(s,400,"invalid JSON or arrow");}catch(InterruptedException e){Thread.currentThread().interrupt();reply(s,503,"interrupted");}
        }
        void reply(Socket s,int status,String msg)throws IOException{byte[] body=msg.getBytes(StandardCharsets.UTF_8);OutputStream out=s.getOutputStream();out.write(("HTTP/1.1 "+status+(status==200?" OK":" Error")+"\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "+body.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));out.write(body);out.flush();}
        @Override public void onDestroy(){stopping=true;running=false;try{if(srv!=null)srv.close();}catch(IOException ignored){}if(workers!=null)workers.shutdownNow();if(view!=null){view.clear();try{wm.removeView(view);}catch(RuntimeException ignored){}view=null;}super.onDestroy();}
    }
}

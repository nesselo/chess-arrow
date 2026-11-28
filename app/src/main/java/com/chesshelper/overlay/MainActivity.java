package com.chesshelper.overlay;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final SharedPreferences sp = getSharedPreferences("p", 0);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(48, 96, 48, 48);
        sv.addView(l);
        TextView t = new TextView(this);
        t.setTextSize(16);
        t.setText("Шахматная стрелка 2.0\n\n1) Разреши показ поверх других окон.\n2) Нажми «Запустить».\n3) В Termux: python overlay_bridge.py live\n\nНа доске появятся стрелки лучших ходов, оценка, шанс победы, риск и угрозы.\n");
        l.addView(t);
        l.addView(button("1. Разрешить поверх окон", v ->
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())))));
        l.addView(button("2. Запустить", v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала разреши показ поверх окон", Toast.LENGTH_LONG).show();
                return;
            }
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
            Intent i = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            Toast.makeText(this, "Оверлей запущен", Toast.LENGTH_SHORT).show();
        }));
        l.addView(button("Остановить", v -> {
            stopService(new Intent(this, OverlayService.class));
            Toast.makeText(this, "Остановлено", Toast.LENGTH_SHORT).show();
        }));
        TextView h = new TextView(this);
        h.setTextSize(16);
        h.setPadding(0, 48, 0, 8);
        h.setText("Настройки показа");
        l.addView(h);
        check(l, sp, "hud", "Панель: оценка, шанс победы, риск, глубина", true);
        check(l, sp, "alt", "Запасные ходы (синяя и оранжевая стрелки)", true);
        check(l, sp, "marks", "Подсветка клеток и угрозы (красные кольца)", true);
        check(l, sp, "touch", "Прятать стрелки при касании экрана", true);
        setContentView(sv);
    }

    private void check(LinearLayout l, final SharedPreferences sp, final String key, String text, boolean def) {
        CheckBox c = new CheckBox(this);
        c.setText(text);
        c.setChecked(sp.getBoolean(key, def));
        c.setOnCheckedChangeListener((v, on) -> sp.edit().putBoolean(key, on).apply());
        l.addView(c);
    }

    private Button button(String s, View.OnClickListener c) {
        Button x = new Button(this);
        x.setText(s);
        x.setOnClickListener(c);
        return x;
    }

    static class Arrow {
        float x1, y1, x2, y2, w, r;
        int color;
        boolean knight;
        String label = "";
    }

    static class Mark {
        float x, y, r;
        int color;
        boolean fill;
    }

    static class Hud {
        String title = "", sub = "", warn = "";
        float win = -1;
        List<String> chipT = new ArrayList<>();
        List<Integer> chipC = new ArrayList<>();
        List<String> lines = new ArrayList<>();
    }

    /** Прозрачный слой на весь экран: стрелки, подсветка клеток, панель. */
    static class ArrowView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        List<Arrow> arrows = new ArrayList<>();
        List<Mark> marks = new ArrayList<>();
        Hud hud;
        float bx, by, bs = 100;
        long hideAt, ttl = 8000;
        volatile boolean vis;

        ArrowView(Context c) {
            super(c);
        }

        void hide() {
            vis = false;
            arrows = new ArrayList<>();
            marks = new ArrayList<>();
            hud = null;
            invalidate();
        }

        void showStatus(String t, long ms) {
            Hud h = new Hud();
            h.warn = t;
            hud = h;
            arrows = new ArrayList<>();
            marks = new ArrayList<>();
            ttl = ms;
            hideAt = System.currentTimeMillis() + ms;
            vis = true;
            invalidate();
        }

        void show(JSONObject j) {
            try {
                List<Arrow> al = new ArrayList<>();
                JSONArray ja = j.optJSONArray("arrows");
                if (ja != null) for (int i = 0; i < ja.length(); i++) {
                    JSONObject o = ja.getJSONObject(i);
                    Arrow a = new Arrow();
                    a.x1 = (float) o.getDouble("x1");
                    a.y1 = (float) o.getDouble("y1");
                    a.x2 = (float) o.getDouble("x2");
                    a.y2 = (float) o.getDouble("y2");
                    a.w = (float) o.optDouble("w", 18);
                    a.r = (float) o.optDouble("r", 40);
                    a.color = Color.parseColor(o.optString("color", "#2ECC71"));
                    a.knight = o.optBoolean("knight", false);
                    a.label = o.optString("label", "");
                    al.add(a);
                }
                List<Mark> ml = new ArrayList<>();
                JSONArray ma = j.optJSONArray("marks");
                if (ma != null) for (int i = 0; i < ma.length(); i++) {
                    JSONObject o = ma.getJSONObject(i);
                    Mark m = new Mark();
                    m.x = (float) o.getDouble("x");
                    m.y = (float) o.getDouble("y");
                    m.r = (float) o.optDouble("r", 50);
                    m.color = Color.parseColor(o.optString("color", "#E53935"));
                    m.fill = o.optBoolean("fill", false);
                    ml.add(m);
                }
                Hud hd = null;
                JSONObject h = j.optJSONObject("hud");
                if (h != null) {
                    hd = new Hud();
                    hd.title = h.optString("title", "");
                    hd.sub = h.optString("sub", "");
                    hd.warn = h.optString("warn", "");
                    hd.win = (float) h.optDouble("win", -1);
                    JSONArray ca = h.optJSONArray("chips");
                    if (ca != null) for (int i = 0; i < ca.length(); i++) {
                        JSONObject c = ca.getJSONObject(i);
                        hd.chipT.add(c.optString("t", ""));
                        hd.chipC.add(Color.parseColor(c.optString("c", "#546E7A")));
                    }
                    JSONArray la = h.optJSONArray("lines");
                    if (la != null) for (int i = 0; i < la.length(); i++) hd.lines.add(la.getString(i));
                }
                JSONObject b = j.optJSONObject("board");
                if (b != null) {
                    bx = (float) b.optDouble("x", 0);
                    by = (float) b.optDouble("y", 0);
                    bs = (float) b.optDouble("s", 100);
                }
                arrows = al;
                marks = ml;
                hud = hd;
                ttl = j.optLong("ttl", 8000);
                hideAt = System.currentTimeMillis() + ttl;
                vis = true;
                invalidate();
            } catch (Exception e) { }
        }

        @Override
        protected void onDraw(Canvas cv) {
            if (!vis) return;
            long now = System.currentTimeMillis();
            if (now >= hideAt) {
                hide();
                return;
            }
            SharedPreferences sp = getContext().getSharedPreferences("p", 0);
            boolean showHud = sp.getBoolean("hud", true), showAlt = sp.getBoolean("alt", true), showMarks = sp.getBoolean("marks", true);
            if (showMarks) {
                for (Mark m : marks) {
                    if (m.fill) {
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(m.color);
                        cv.drawRect(m.x - m.r, m.y - m.r, m.x + m.r, m.y + m.r, p);
                    } else {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(Math.max(4, bs * 0.06f));
                        p.setColor(m.color);
                        cv.drawCircle(m.x, m.y, m.r, p);
                    }
                }
            }
            for (int i = arrows.size() - 1; i >= 0; i--) {
                if (i > 0 && !showAlt) continue;
                drawArrow(cv, arrows.get(i));
            }
            if (showHud && hud != null) drawHud(cv, now);
            postInvalidateDelayed(120);
        }

        void drawArrow(Canvas cv, Arrow a) {
            float w = a.w, hl = w * 2.4f, hw = w * 1.6f;
            float[] pts;
            if (a.knight) {
                boolean hf = Math.abs(a.x2 - a.x1) > Math.abs(a.y2 - a.y1);
                float cx = hf ? a.x2 : a.x1, cy = hf ? a.y1 : a.y2;
                pts = new float[]{a.x1, a.y1, cx, cy, a.x2, a.y2};
            } else {
                pts = new float[]{a.x1, a.y1, a.x2, a.y2};
            }
            int n = pts.length;
            double d0x = pts[2] - pts[0], d0y = pts[3] - pts[1];
            double l0 = Math.hypot(d0x, d0y);
            double dx = pts[n - 2] - pts[n - 4], dy = pts[n - 1] - pts[n - 3];
            double l1 = Math.hypot(dx, dy);
            if (l0 < 1 || l1 < 1) return;
            float sx = pts[0] + (float) (d0x / l0) * a.r * 0.5f, sy = pts[1] + (float) (d0y / l0) * a.r * 0.5f;
            float ux = (float) (dx / l1), uy = (float) (dy / l1);
            float tx = pts[n - 2], ty = pts[n - 1];
            float ex = tx - ux * hl * 0.85f, ey = ty - uy * hl * 0.85f;
            Path body = new Path();
            body.moveTo(sx, sy);
            if (n == 6) body.lineTo(pts[2], pts[3]);
            body.lineTo(ex, ey);
            Path head = new Path();
            head.moveTo(tx, ty);
            head.lineTo(ex - uy * hw, ey + ux * hw);
            head.lineTo(ex + uy * hw, ey - ux * hw);
            head.close();
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(0xCC000000);
            p.setStrokeWidth(w + 10);
            cv.drawPath(body, p);
            p.setStrokeWidth(10);
            cv.drawPath(head, p);
            int col = (a.color & 0x00FFFFFF) | 0xE0000000;
            p.setColor(col);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(w);
            cv.drawPath(body, p);
            p.setStyle(Paint.Style.FILL);
            cv.drawPath(head, p);
            if (a.label.length() > 0) {
                float ts = bs * 0.2f;
                p.setTextSize(ts);
                p.setTextAlign(Paint.Align.CENTER);
                float tw = p.measureText(a.label);
                float cx = a.x2 + bs * 0.30f, cy = a.y2 - bs * 0.30f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xE6202020);
                cv.drawRoundRect(new RectF(cx - tw / 2 - ts * 0.4f, cy - ts * 0.85f, cx + tw / 2 + ts * 0.4f, cy + ts * 0.35f), ts, ts, p);
                p.setColor(Color.WHITE);
                cv.drawText(a.label, cx, cy, p);
            }
        }

        float text(Canvas cv, String t, float x, float cy, float iw, float sz, int col, boolean draw) {
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(sz);
            while (p.measureText(t) > iw && sz > 14) {
                sz -= 1;
                p.setTextSize(sz);
            }
            p.setColor(col);
            cy += sz * 1.15f;
            if (draw) cv.drawText(t, x, cy, p);
            return cy + sz * 0.1f;
        }

        float layout(Canvas cv, float x, float y, float w, boolean draw) {
            float ts = Math.max(26, bs * 0.30f), pad = ts * 0.45f, iw = w - 2 * pad;
            float cy = y + pad;
            if (hud.title.length() > 0) {
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextSize(ts * 1.1f);
                p.setColor(Color.WHITE);
                cy += ts * 1.05f;
                if (draw) cv.drawText(hud.title, x + pad, cy, p);
                cy += ts * 0.12f;
            }
            if (hud.sub.length() > 0) cy = text(cv, hud.sub, x + pad, cy, iw, ts * 0.56f, 0xFFD0D0D0, draw);
            if (hud.win >= 0) {
                cy += ts * 0.15f;
                float bh = ts * 0.30f;
                if (draw) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFF111111);
                    cv.drawRoundRect(new RectF(x + pad, cy, x + pad + iw, cy + bh), bh / 2, bh / 2, p);
                    p.setColor(0xFF2ECC71);
                    cv.drawRoundRect(new RectF(x + pad, cy, x + pad + iw * Math.max(0.02f, hud.win / 100f), cy + bh), bh / 2, bh / 2, p);
                }
                cy += bh + ts * 0.15f;
            }
            if (hud.chipT.size() > 0) {
                p.setTypeface(Typeface.DEFAULT);
                p.setTextSize(ts * 0.46f);
                float cx = x + pad, ch = ts * 0.62f;
                for (int i = 0; i < hud.chipT.size(); i++) {
                    String t = hud.chipT.get(i);
                    float cw = p.measureText(t) + ts * 0.5f;
                    if (cx + cw > x + pad + iw) {
                        cx = x + pad;
                        cy += ch + ts * 0.12f;
                    }
                    if (draw) {
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(hud.chipC.get(i));
                        cv.drawRoundRect(new RectF(cx, cy, cx + cw, cy + ch), ch / 2, ch / 2, p);
                        p.setColor(Color.WHITE);
                        p.setTextAlign(Paint.Align.CENTER);
                        cv.drawText(t, cx + cw / 2, cy + ch * 0.7f, p);
                        p.setTextAlign(Paint.Align.LEFT);
                    }
                    cx += cw + ts * 0.15f;
                }
                cy += ch + ts * 0.12f;
            }
            for (String s : hud.lines) cy = text(cv, s, x + pad, cy, iw, ts * 0.5f, 0xFFB8C0C8, draw);
            if (hud.warn.length() > 0) cy = text(cv, hud.warn, x + pad, cy, iw, ts * 0.52f, 0xFFFF6B6B, draw);
            return cy + pad + 8;
        }

        void drawHud(Canvas cv, long now) {
            float w = Math.min(bs * 8, getWidth() - 24);
            float x = Math.max(12, Math.min(bx, getWidth() - w - 12));
            float h = layout(null, x, 0, w, false);
            float y;
            if (by - h - 12 >= 36) y = by - h - 12;
            else if (by + bs * 8 + 12 + h <= getHeight() - 12) y = by + bs * 8 + 12;
            else y = 36;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xE61B1B1F);
            cv.drawRoundRect(new RectF(x, y, x + w, y + h), 36, 36, p);
            layout(cv, x, y, w, true);
            float fr = Math.max(0f, Math.min(1f, (hideAt - now) / (float) ttl));
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF2ECC71);
            cv.drawRoundRect(new RectF(x + 16, y + h - 12, x + 16 + (w - 32) * fr, y + h - 6), 3, 3, p);
        }
    }

    /** Крошечное окно: ловит касания по экрану (не мешая им), чтобы спрятать стрелки. */
    static class Watch extends View {
        final ArrowView av;

        Watch(Context c, ArrowView a) {
            super(c);
            av = a;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_OUTSIDE
                && getContext().getSharedPreferences("p", 0).getBoolean("touch", true)) {
                av.hide();
            }
            return false;
        }
    }

    /** Служба: держит оверлей и принимает команды от Termux на 127.0.0.1:8765. */
    public static class OverlayService extends Service {
        WindowManager wm;
        ArrowView view;
        Watch watch;
        ServerSocket srv;

        @Override
        public IBinder onBind(Intent i) {
            return null;
        }

        @Override
        public int onStartCommand(Intent i, int flags, int id) {
            if (view == null) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(new NotificationChannel("o", "Оверлей", NotificationManager.IMPORTANCE_LOW));
                }
                Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "o") : new Notification.Builder(this);
                nb.setContentTitle("Шахматная стрелка работает").setSmallIcon(android.R.drawable.ic_menu_compass);
                startForeground(1, nb.build());

                wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
                int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
                view = new ArrowView(this);
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
                p.gravity = Gravity.TOP | Gravity.LEFT;
                if (Build.VERSION.SDK_INT >= 28) {
                    p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                }
                wm.addView(view, p);
                watch = new Watch(this, view);
                WindowManager.LayoutParams q = new WindowManager.LayoutParams(1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT);
                q.gravity = Gravity.TOP | Gravity.LEFT;
                wm.addView(watch, q);
                startServer();
            }
            return START_STICKY;
        }

        @Override
        public void onDestroy() {
            try { if (srv != null) srv.close(); } catch (Exception e) { }
            try { if (view != null) wm.removeView(view); } catch (Exception e) { }
            try { if (watch != null) wm.removeView(watch); } catch (Exception e) { }
            view = null;
            watch = null;
            super.onDestroy();
        }

        void startServer() {
            new Thread(() -> {
                try {
                    srv = new ServerSocket(8765, 5, InetAddress.getByName("127.0.0.1"));
                    while (true) handle(srv.accept());
                } catch (Exception e) { }
            }).start();
        }

        void handle(Socket s) {
            try {
                s.setSoTimeout(3000);
                InputStream in = s.getInputStream();
                StringBuilder sb = new StringBuilder();
                int c;
                while ((c = in.read()) >= 0) {
                    sb.append((char) c);
                    int n = sb.length();
                    if (n >= 4 && sb.charAt(n - 1) == '\n' && sb.charAt(n - 2) == '\r' && sb.charAt(n - 3) == '\n' && sb.charAt(n - 4) == '\r') break;
                }
                String head = sb.toString();
                String path = head.split(" ")[1];
                Matcher m = Pattern.compile("(?i)content-length:\\s*(\\d+)").matcher(head);
                int len = m.find() ? Integer.parseInt(m.group(1)) : 0;
                byte[] body = new byte[len];
                int r = 0;
                while (r < len) {
                    int n = in.read(body, r, len - r);
                    if (n < 0) break;
                    r += n;
                }
                String text = new String(body, "UTF-8");
                final ArrowView v = view;
                String resp = "ok";
                if (v != null) {
                    if (path.startsWith("/clear")) {
                        v.post(() -> v.hide());
                    } else if (path.startsWith("/state")) {
                        resp = "{\"v\":" + v.vis + "}";
                    } else if (path.startsWith("/status")) {
                        JSONObject j = new JSONObject(text);
                        final String st = j.optString("text", "");
                        final long ms = j.optLong("ttl", 2500);
                        v.post(() -> v.showStatus(st, ms));
                    } else if (path.startsWith("/arrow")) {
                        final JSONObject j = new JSONObject(text);
                        v.post(() -> v.show(j));
                    }
                }
                byte[] rb = resp.getBytes("UTF-8");
                OutputStream out = s.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + rb.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                out.write(rb);
                out.flush();
            } catch (Exception e) {
            } finally {
                try { s.close(); } catch (Exception e) { }
            }
        }
    }
}

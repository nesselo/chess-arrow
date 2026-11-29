package com.chesshelper.overlay;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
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
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0E1015);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 80, 48, 60);
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("CHESS ARROW // MOD MENU");
        title.setTextColor(0xFF00F5A0);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Визуальный оверлей v3.0 с плавающим меню поверх игры.\n\n1. Выдай разрешение поверх окон.\n2. Нажми «Запустить оверлей» — появится плавающая кнопка ♟.\n3. В Termux запусти: python overlay_bridge.py live");
        sub.setTextColor(0xFFB0B8C8);
        sub.setTextSize(14);
        sub.setPadding(0, 20, 0, 40);
        root.addView(sub);

        root.addView(styledBtn("1. РАЗРЕШИТЬ ПОВЕРХ ОКОН", 0xFF1F2430, 0xFFFFFFFF, v ->
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())))));

        root.addView(styledBtn("2. ЗАПУСТИТЬ ОВЕРЛЕЙ", 0xFF00C875, 0xFF09120D, v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала разреши показ поверх окон", Toast.LENGTH_LONG).show();
                return;
            }
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
            Intent i = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            Toast.makeText(this, "Мод-меню запущено!", Toast.LENGTH_SHORT).show();
        }));

        root.addView(styledBtn("ОСТАНОВИТЬ ОВЕРЛЕЙ", 0xFF2A181C, 0xFFFF6B6B, v -> {
            stopService(new Intent(this, OverlayService.class));
            Toast.makeText(this, "Оверлей остановлен", Toast.LENGTH_SHORT).show();
        }));

        setContentView(sv);
    }

    private Button styledBtn(String text, int bg, int fg, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(fg);
        btn.setTextSize(14);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setAllCaps(false);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(28);
        gd.setStroke(2, 0x33FFFFFF);
        btn.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, 24);
        btn.setLayoutParams(lp);
        btn.setPadding(32, 32, 32, 32);
        btn.setOnClickListener(l);
        return btn;
    }

    // --- МОДЕЛИ ДАННЫХ ---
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

    // --- СЛОЙ ОТРИСОВКИ ВИЗУАЛОВ ---
    static class ArrowView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        List<Arrow> arrows = new ArrayList<>();
        List<Mark> marks = new ArrayList<>();
        Hud hud;
        float bx, by, bs = 100;
        long hideAt, ttl = 8000;
        volatile boolean vis;

        ArrowView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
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
            } catch (Exception ignored) { }
        }

        int[] getThemeColors(int theme) {
            // 0 = Изумруд, 1 = Киберпанк, 2 = Золото
            if (theme == 1) return new int[]{0xFF00F5D4, 0xFFFF007F, 0xFF9B5DE5};
            if (theme == 2) return new int[]{0xFFFFD166, 0xFF06D6A0, 0xFF118AB2};
            return new int[]{0xFF2ECC71, 0xFF3498DB, 0xFFF5A623};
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
            boolean showHud = sp.getBoolean("hud", true);
            boolean showArrows = sp.getBoolean("arrows", true);
            boolean showAlt = sp.getBoolean("alt", true);
            boolean showMarks = sp.getBoolean("marks", true);
            boolean showGlow = sp.getBoolean("glow", true);
            boolean showEval = sp.getBoolean("evalbar", true);
            int alphaPct = sp.getInt("alpha", 90);
            float scaleW = sp.getInt("width", 100) / 100f;
            int theme = sp.getInt("theme", 0);
            int[] palette = getThemeColors(theme);

            float pulse = (float) (0.85 + 0.15 * Math.sin(now / 180.0));

            if (showMarks) {
                for (Mark m : marks) {
                    int baseAlpha = (int) (255 * (alphaPct / 100f));
                    if (m.fill) {
                        p.setShader(null);
                        p.setStyle(Paint.Style.FILL);
                        int c = (m.color & 0x00FFFFFF) | ((int) (baseAlpha * 0.45f) << 24);
                        p.setColor(c);
                        RectF rf = new RectF(m.x - m.r * 0.92f, m.y - m.r * 0.92f, m.x + m.r * 0.92f, m.y + m.r * 0.92f);
                        cv.drawRoundRect(rf, 18, 18, p);
                    } else {
                        p.setShader(null);
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(Math.max(5, bs * 0.065f) * pulse);
                        int c = (m.color & 0x00FFFFFF) | (baseAlpha << 24);
                        p.setColor(c);
                        if (showGlow) {
                            p.setMaskFilter(new BlurMaskFilter(12, BlurMaskFilter.Blur.SOLID));
                        }
                        cv.drawCircle(m.x, m.y, m.r * pulse, p);
                        p.setMaskFilter(null);
                    }
                }
            }

            if (showArrows) {
                for (int i = arrows.size() - 1; i >= 0; i--) {
                    if (i > 0 && !showAlt) continue;
                    int customColor = palette[Math.min(i, palette.length - 1)];
                    drawArrow(cv, arrows.get(i), customColor, alphaPct, scaleW, showGlow);
                }
            }

            if (showEval && hud != null && hud.win >= 0 && bs > 20) {
                drawEvalBar(cv, hud.win, alphaPct);
            }

            if (showHud && hud != null) {
                drawHud(cv, now, alphaPct, palette[0]);
            }
            postInvalidateDelayed(40);
        }

        void drawEvalBar(Canvas cv, float winPct, int alphaPct) {
            float barW = Math.max(12, bs * 0.14f);
            float barH = bs * 8f;
            float x = Math.max(6, bx - barW - 8);
            float y = by;
            int a = (int) (230 * (alphaPct / 100f));

            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor((a << 24) | 0x181A20);
            cv.drawRoundRect(new RectF(x, y, x + barW, y + barH), barW / 2, barW / 2, p);

            float fillH = barH * Math.max(0.04f, Math.min(0.96f, winPct / 100f));
            p.setColor((a << 24) | 0xF0F4F8);
            cv.drawRoundRect(new RectF(x + 2, y + barH - fillH, x + barW - 2, y + barH - 2), barW / 2, barW / 2, p);
        }

        void drawArrow(Canvas cv, Arrow a, int themeCol, int alphaPct, float scaleW, boolean glow) {
            float w = a.w * scaleW;
            float hl = w * 2.5f, hw = w * 1.65f;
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

            float sx = pts[0] + (float) (d0x / l0) * a.r * 0.45f;
            float sy = pts[1] + (float) (d0y / l0) * a.r * 0.45f;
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

            int alphaByte = (int) (245 * (alphaPct / 100f));
            int mainCol = (themeCol & 0x00FFFFFF) | (alphaByte << 24);
            int startCol = (themeCol & 0x00FFFFFF) | ((int) (alphaByte * 0.45f) << 24);

            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);

            // Неоновое свечение
            if (glow) {
                glowPaint.setStyle(Paint.Style.STROKE);
                glowPaint.setStrokeWidth(w + 14);
                glowPaint.setColor((themeCol & 0x00FFFFFF) | ((int) (alphaByte * 0.5f) << 24));
                glowPaint.setMaskFilter(new BlurMaskFilter(18, BlurMaskFilter.Blur.NORMAL));
                cv.drawPath(body, glowPaint);
                glowPaint.setStyle(Paint.Style.FILL);
                cv.drawPath(head, glowPaint);
            }

            // Тёмная контрастная подложка
            p.setShader(null);
            p.setMaskFilter(null);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(((int) (alphaByte * 0.75f) << 24) | 0x0A0C10);
            p.setStrokeWidth(w + 8);
            cv.drawPath(body, p);

            // Градиентное тело стрелки
            LinearGradient grad = new LinearGradient(sx, sy, tx, ty, startCol, mainCol, Shader.TileMode.CLAMP);
            p.setShader(grad);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(w);
            cv.drawPath(body, p);

            // Остриё
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(mainCol);
            cv.drawPath(head, p);

            // Бейдж процента победы у конца стрелки
            if (a.label.length() > 0) {
                float ts = bs * 0.21f;
                p.setTextSize(ts);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                float tw = p.measureText(a.label);
                float cx = a.x2 + bs * 0.30f, cy = a.y2 - bs * 0.30f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xEE14171F);
                RectF badge = new RectF(cx - tw / 2 - ts * 0.45f, cy - ts * 0.85f, cx + tw / 2 + ts * 0.45f, cy + ts * 0.35f);
                cv.drawRoundRect(badge, ts * 0.5f, ts * 0.5f, p);

                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f);
                p.setColor(mainCol);
                cv.drawRoundRect(badge, ts * 0.5f, ts * 0.5f, p);

                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.WHITE);
                cv.drawText(a.label, cx, cy, p);
            }
        }

        float text(Canvas cv, String t, float x, float cy, float iw, float sz, int col, boolean draw) {
            p.setShader(null);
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
            return cy + sz * 0.12f;
        }

        float layout(Canvas cv, float x, float y, float w, boolean draw, int accentCol) {
            float ts = Math.max(26, bs * 0.29f), pad = ts * 0.48f, iw = w - 2 * pad;
            float cy = y + pad;
            if (hud.title.length() > 0) {
                p.setShader(null);
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextSize(ts * 1.12f);
                p.setColor(Color.WHITE);
                cy += ts * 1.05f;
                if (draw) cv.drawText(hud.title, x + pad, cy, p);
                cy += ts * 0.14f;
            }
            if (hud.sub.length() > 0) cy = text(cv, hud.sub, x + pad, cy, iw, ts * 0.55f, 0xFFD8E0EA, draw);
            if (hud.win >= 0) {
                cy += ts * 0.18f;
                float bh = ts * 0.28f;
                if (draw) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFF0B0D12);
                    cv.drawRoundRect(new RectF(x + pad, cy, x + pad + iw, cy + bh), bh / 2, bh / 2, p);
                    p.setColor(accentCol);
                    cv.drawRoundRect(new RectF(x + pad, cy, x + pad + iw * Math.max(0.03f, hud.win / 100f), cy + bh), bh / 2, bh / 2, p);
                }
                cy += bh + ts * 0.18f;
            }
            if (hud.chipT.size() > 0) {
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextSize(ts * 0.44f);
                float cx = x + pad, ch = ts * 0.62f;
                for (int i = 0; i < hud.chipT.size(); i++) {
                    String t = hud.chipT.get(i);
                    float cw = p.measureText(t) + ts * 0.52f;
                    if (cx + cw > x + pad + iw) {
                        cx = x + pad;
                        cy += ch + ts * 0.14f;
                    }
                    if (draw) {
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(hud.chipC.get(i));
                        cv.drawRoundRect(new RectF(cx, cy, cx + cw, cy + ch), ch / 2, ch / 2, p);
                        p.setColor(Color.WHITE);
                        p.setTextAlign(Paint.Align.CENTER);
                        cv.drawText(t, cx + cw / 2, cy + ch * 0.70f, p);
                        p.setTextAlign(Paint.Align.LEFT);
                    }
                    cx += cw + ts * 0.16f;
                }
                cy += ch + ts * 0.14f;
            }
            for (String s : hud.lines) cy = text(cv, s, x + pad, cy, iw, ts * 0.49f, 0xFFAAB4C2, draw);
            if (hud.warn.length() > 0) cy = text(cv, hud.warn, x + pad, cy, iw, ts * 0.52f, 0xFFFF6B6B, draw);
            return cy + pad + 10;
        }

        void drawHud(Canvas cv, long now, int alphaPct, int accentCol) {
            float w = Math.min(bs * 8, getWidth() - 24);
            float x = Math.max(12, Math.min(bx, getWidth() - w - 12));
            float h = layout(null, x, 0, w, false, accentCol);
            float y;
            if (by - h - 14 >= 36) y = by - h - 14;
            else if (by + bs * 8 + 14 + h <= getHeight() - 12) y = by + bs * 8 + 14;
            else y = 36;

            int bgAlpha = (int) (235 * (alphaPct / 100f));
            RectF card = new RectF(x, y, x + w, y + h);

            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor((bgAlpha << 24) | 0x13161F);
            cv.drawRoundRect(card, 32, 32, p);

            // Неоновая рамка HUD
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f);
            p.setColor((accentCol & 0x00FFFFFF) | ((int) (bgAlpha * 0.65f) << 24));
            cv.drawRoundRect(card, 32, 32, p);

            layout(cv, x, y, w, true, accentCol);

            // Прогресс-бар оставшегося времени
            float fr = Math.max(0f, Math.min(1f, (hideAt - now) / (float) ttl));
            p.setStyle(Paint.Style.FILL);
            p.setColor(accentCol);
            cv.drawRoundRect(new RectF(x + 20, y + h - 11, x + 20 + (w - 40) * fr, y + h - 5), 3, 3, p);
        }
    }

    // --- ЛОВУШКА КАСАНИЙ ---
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

    // --- СЛУЖБА С ПЛАВАЮЩИМ МОД-МЕНЮ И СЕРВЕРОМ ---
    public static class OverlayService extends Service {
        WindowManager wm;
        ArrowView view;
        Watch watch;
        View floatBtn;
        View menuPanel;
        WindowManager.LayoutParams btnParams;
        WindowManager.LayoutParams menuParams;
        ServerSocket srv;
        boolean menuOpen = false;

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
                nb.setContentTitle("Chess Arrow Mod Menu активен").setSmallIcon(android.R.drawable.ic_menu_compass);
                startForeground(1, nb.build());

                wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
                int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;

                // 1. Полноэкранный слой стрелок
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

                // 2. Детектор касаний экрана
                watch = new Watch(this, view);
                WindowManager.LayoutParams q = new WindowManager.LayoutParams(1, 1, type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT);
                q.gravity = Gravity.TOP | Gravity.LEFT;
                wm.addView(watch, q);

                // 3. Плавающая иконка мод-меню
                setupFloatingMenu(type);

                startServer();
            }
            return START_STICKY;
        }

        private void setupFloatingMenu(int type) {
            final SharedPreferences sp = getSharedPreferences("p", 0);

            // Кнопка ♟
            TextView icon = new TextView(this);
            icon.setText("♟");
            icon.setTextSize(22);
            icon.setTextColor(0xFF00F5A0);
            icon.setGravity(Gravity.CENTER);
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setShape(GradientDrawable.OVAL);
            iconBg.setColor(0xEE13161F);
            iconBg.setStroke(4, 0xFF00F5A0);
            icon.setBackground(iconBg);
            floatBtn = icon;

            int size = (int) (getResources().getDisplayMetrics().density * 48);
            btnParams = new WindowManager.LayoutParams(
                    size, size, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            btnParams.gravity = Gravity.TOP | Gravity.LEFT;
            btnParams.x = 24;
            btnParams.y = 260;

            icon.setOnTouchListener(new View.OnTouchListener() {
                int initX, initY;
                float touchX, touchY;
                boolean moved;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    switch (event.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            initX = btnParams.x;
                            initY = btnParams.y;
                            touchX = event.getRawX();
                            touchY = event.getRawY();
                            moved = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            int dx = (int) (event.getRawX() - touchX);
                            int dy = (int) (event.getRawY() - touchY);
                            if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                            btnParams.x = initX + dx;
                            btnParams.y = initY + dy;
                            wm.updateViewLayout(floatBtn, btnParams);
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (!moved) toggleMenu(type, sp);
                            return true;
                    }
                    return false;
                }
            });
            wm.addView(floatBtn, btnParams);
        }

        private void toggleMenu(int type, SharedPreferences sp) {
            if (menuOpen) {
                if (menuPanel != null) {
                    wm.removeView(menuPanel);
                    menuPanel = null;
                }
                menuOpen = false;
                return;
            }

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(36, 32, 36, 32);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF212151E);
            bg.setCornerRadius(36);
            bg.setStroke(3, 0xFF00F5A0);
            card.setBackground(bg);

            // Заголовок + кнопка закрытия
            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(this);
            title.setText("CHESS MOD // VISUALS");
            title.setTextColor(0xFF00F5A0);
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            title.setLayoutParams(tLp);
            header.addView(title);

            TextView close = new TextView(this);
            close.setText("✕");
            close.setTextColor(0xFFFF6B6B);
            close.setTextSize(18);
            close.setPadding(20, 4, 8, 4);
            close.setOnClickListener(v -> toggleMenu(type, sp));
            header.addView(close);
            card.addView(header);

            ScrollView sv = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, 16, 0, 8);
            sv.addView(list);

            addSwitch(list, sp, "arrows", "Стрелки лучших ходов", true);
            addSwitch(list, sp, "alt", "Запасные варианты (2 и 3)", true);
            addSwitch(list, sp, "glow", "Неоновое свечение (Glow)", true);
            addSwitch(list, sp, "marks", "Пульсирующие кольца угроз", true);
            addSwitch(list, sp, "evalbar", "Полоска оценки сбоку доски", true);
            addSwitch(list, sp, "hud", "HUD-панель с тактикой", true);
            addSwitch(list, sp, "touch", "Скрывать при касании", true);

            // Слайдер прозрачности
            addSlider(list, sp, "alpha", "Прозрачность визуалов", 25, 100, 90);
            // Слайдер толщины стрелок
            addSlider(list, sp, "width", "Толщина стрелок (%)", 50, 160, 100);

            // Выбор цветовой темы
            TextView themeLbl = new TextView(this);
            themeLbl.setText("Цветовая тема:");
            themeLbl.setTextColor(0xFFD0D8E8);
            themeLbl.setTextSize(13);
            themeLbl.setPadding(0, 18, 0, 10);
            list.addView(themeLbl);

            LinearLayout themes = new LinearLayout(this);
            themes.setOrientation(LinearLayout.HORIZONTAL);
            String[] names = {"Изумруд", "Киберпанк", "Золото"};
            int[] cols = {0xFF2ECC71, 0xFF00F5D4, 0xFFFFD166};
            for (int idx = 0; idx < 3; idx++) {
                final int tIdx = idx;
                Button tb = new Button(this);
                tb.setText(names[idx]);
                tb.setTextSize(11);
                tb.setAllCaps(false);
                tb.setTextColor(0xFF0E1015);
                tb.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable tbg = new GradientDrawable();
                tbg.setColor(cols[idx]);
                tbg.setCornerRadius(20);
                tb.setBackground(tbg);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                blp.setMargins(6, 0, 6, 0);
                tb.setLayoutParams(blp);
                tb.setOnClickListener(v -> {
                    sp.edit().putInt("theme", tIdx).apply();
                    if (view != null) view.invalidate();
                });
                themes.addView(tb);
            }
            list.addView(themes);

            // Кнопка очистки экрана
            Button clearBtn = new Button(this);
            clearBtn.setText("Очистить экран");
            clearBtn.setTextSize(12);
            clearBtn.setAllCaps(false);
            clearBtn.setTextColor(0xFFFFFFFF);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setColor(0xFF252A38);
            cbg.setCornerRadius(20);
            clearBtn.setBackground(cbg);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 20, 0, 0);
            clearBtn.setLayoutParams(clp);
            clearBtn.setOnClickListener(v -> {
                if (view != null) view.hide();
            });
            list.addView(clearBtn);

            card.addView(sv);
            menuPanel = card;

            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.78);
            menuParams = new WindowManager.LayoutParams(
                    width, WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            menuParams.gravity = Gravity.CENTER;
            wm.addView(menuPanel, menuParams);
            menuOpen = true;
        }

        private void addSwitch(LinearLayout parent, SharedPreferences sp, String key, String label, boolean def) {
            Switch sw = new Switch(this);
            sw.setText(label);
            sw.setTextColor(0xFFE2E8F0);
            sw.setTextSize(13);
            sw.setPadding(0, 10, 0, 10);
            sw.setChecked(sp.getBoolean(key, def));
            sw.setOnCheckedChangeListener((b, on) -> {
                sp.edit().putBoolean(key, on).apply();
                if (view != null) view.invalidate();
            });
            parent.addView(sw);
        }

        private void addSlider(LinearLayout parent, SharedPreferences sp, String key, String title, int min, int max, int def) {
            int cur = sp.getInt(key, def);
            TextView tv = new TextView(this);
            tv.setText(title + ": " + cur + "%");
            tv.setTextColor(0xFFD0D8E8);
            tv.setTextSize(12);
            tv.setPadding(0, 14, 0, 4);
            parent.addView(tv);

            SeekBar sb = new SeekBar(this);
            sb.setMax(max - min);
            sb.setProgress(cur - min);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    int val = min + progress;
                    tv.setText(title + ": " + val + "%");
                    sp.edit().putInt(key, val).apply();
                    if (view != null) view.invalidate();
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });
            parent.addView(sb);
        }

        @Override
        public void onDestroy() {
            try { if (srv != null) srv.close(); } catch (Exception ignored) { }
            try { if (view != null) wm.removeView(view); } catch (Exception ignored) { }
            try { if (watch != null) wm.removeView(watch); } catch (Exception ignored) { }
            try { if (floatBtn != null) wm.removeView(floatBtn); } catch (Exception ignored) { }
            try { if (menuPanel != null) wm.removeView(menuPanel); } catch (Exception ignored) { }
            view = null;
            watch = null;
            floatBtn = null;
            menuPanel = null;
            super.onDestroy();
        }

        void startServer() {
            new Thread(() -> {
                try {
                    srv = new ServerSocket(8765, 5, InetAddress.getByName("127.0.0.1"));
                    while (true) handle(srv.accept());
                } catch (Exception ignored) { }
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
            } catch (Exception ignored) {
            } finally {
                try { s.close(); } catch (Exception ignored) { }
            }
        }
    }
}

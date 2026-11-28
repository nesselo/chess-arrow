#!/data/data/com.termux/files/usr/bin/bash
# Создаёт проект Android-приложения «Шахматная стрелка» в папке ~/chess-arrow
set -e
D="$HOME/chess-arrow"
mkdir -p "$D/app/src/main/java/com/chesshelper/overlay" "$D/.github/workflows"
cd "$D"

cat > settings.gradle << 'EOF'
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "ChessArrow"
include ':app'
EOF

cat > build.gradle << 'EOF'
plugins { id 'com.android.application' version '8.5.2' apply false }
EOF

cat > app/build.gradle << 'EOF'
plugins { id 'com.android.application' }
android {
    namespace 'com.chesshelper.overlay'
    compileSdk 34
    defaultConfig {
        applicationId 'com.chesshelper.overlay'
        minSdk 26
        targetSdk 33
        versionCode 1
        versionName '1.0'
    }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_1_8
        targetCompatibility JavaVersion.VERSION_1_8
    }
}
EOF

cat > app/src/main/AndroidManifest.xml << 'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <application android:label="Шахматная стрелка">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
        <service android:name=".MainActivity$OverlayService" android:exported="false"/>
    </application>
</manifest>
EOF

cat > app/src/main/java/com/chesshelper/overlay/MainActivity.java << 'EOF'
package com.chesshelper.overlay;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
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
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(48, 96, 48, 48);
        TextView t = new TextView(this);
        t.setTextSize(16);
        t.setText("Шахматная стрелка\n\n1) Разреши показ поверх других окон.\n2) Нажми «Запустить».\n3) В Termux запусти: python overlay_bridge.py live\n\nЛучший ход появится стрелкой прямо на доске.");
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
        setContentView(l);
    }

    private Button button(String s, View.OnClickListener c) {
        Button x = new Button(this);
        x.setText(s);
        x.setOnClickListener(c);
        return x;
    }

    /** Прозрачный слой на весь экран, на котором рисуются стрелки. */
    static class ArrowView extends View {
        final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        List<float[]> arrows = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        String label = "";
        final Runnable hide = () -> {
            arrows = new ArrayList<>();
            label = "";
            invalidate();
        };

        ArrowView(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            txt.setColor(Color.WHITE);
            txt.setTextSize(48);
            txt.setTextAlign(Paint.Align.CENTER);
            bg.setColor(0xCC000000);
        }

        void show(List<float[]> a, List<Integer> c, String l, long ttl) {
            arrows = a;
            colors = c;
            label = l;
            invalidate();
            removeCallbacks(hide);
            postDelayed(hide, ttl);
        }

        @Override
        protected void onDraw(Canvas cv) {
            for (int i = 0; i < arrows.size(); i++) {
                float[] a = arrows.get(i);   // x1, y1, x2, y2, толщина, радиус
                int col = colors.get(i);
                float w = a[4], r = a[5];
                line.setColor(col);
                line.setStrokeWidth(w);
                fill.setColor(col);
                double dx = a[2] - a[0], dy = a[3] - a[1];
                double len = Math.hypot(dx, dy);
                if (len < 1) continue;
                float ux = (float) (dx / len), uy = (float) (dy / len), hl = w * 2.4f;
                cv.drawCircle(a[0], a[1], r, line);
                cv.drawLine(a[0] + ux * r, a[1] + uy * r, a[2] - ux * hl * 0.7f, a[3] - uy * hl * 0.7f, line);
                Path p = new Path();
                p.moveTo(a[2], a[3]);
                p.lineTo(a[2] - ux * hl - uy * w * 1.4f, a[3] - uy * hl + ux * w * 1.4f);
                p.lineTo(a[2] - ux * hl + uy * w * 1.4f, a[3] - uy * hl - ux * w * 1.4f);
                p.close();
                cv.drawPath(p, fill);
            }
            if (!label.isEmpty()) {
                float tw = txt.measureText(label);
                RectF rc = new RectF(getWidth() / 2f - tw / 2 - 36, 180, getWidth() / 2f + tw / 2 + 36, 280);
                cv.drawRoundRect(rc, 40, 40, bg);
                cv.drawText(label, getWidth() / 2f, 250, txt);
            }
        }
    }

    /** Служба: держит оверлей и принимает команды от Termux на 127.0.0.1:8765. */
    public static class OverlayService extends Service {
        WindowManager wm;
        ArrowView view;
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
                view = new ArrowView(this);
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
                p.gravity = Gravity.TOP | Gravity.LEFT;
                if (Build.VERSION.SDK_INT >= 28) {
                    p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                }
                wm.addView(view, p);
                startServer();
            }
            return START_STICKY;
        }

        @Override
        public void onDestroy() {
            try { if (srv != null) srv.close(); } catch (Exception e) { }
            try { if (view != null) wm.removeView(view); } catch (Exception e) { }
            view = null;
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
                if (path.startsWith("/clear")) {
                    v.post(v.hide);
                } else if (path.startsWith("/arrow")) {
                    JSONObject j = new JSONObject(text);
                    JSONArray ja = j.getJSONArray("arrows");
                    final List<float[]> al = new ArrayList<>();
                    final List<Integer> cl = new ArrayList<>();
                    for (int i = 0; i < ja.length(); i++) {
                        JSONObject o = ja.getJSONObject(i);
                        al.add(new float[]{(float) o.getDouble("x1"), (float) o.getDouble("y1"), (float) o.getDouble("x2"),
                            (float) o.getDouble("y2"), (float) o.optDouble("w", 18), (float) o.optDouble("r", 40)});
                        cl.add(Color.parseColor(o.optString("color", "#2ECC71")));
                    }
                    final String label = j.optString("label", "");
                    final long ttl = j.optLong("ttl", 10000);
                    v.post(() -> v.show(al, cl, label, ttl));
                }
                OutputStream out = s.getOutputStream();
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes("UTF-8"));
                out.flush();
            } catch (Exception e) {
            } finally {
                try { s.close(); } catch (Exception e) { }
            }
        }
    }
}
EOF

cat > .github/workflows/build.yml << 'EOF'
name: build
on: [push, workflow_dispatch]
permissions:
  contents: write
jobs:
  apk:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'
      - run: gradle assembleDebug --no-daemon
      - uses: softprops/action-gh-release@v2
        with:
          tag_name: build-${{ github.run_number }}
          name: APK build ${{ github.run_number }}
          files: app/build/outputs/apk/debug/app-debug.apk
EOF

echo
echo "Готово: проект создан в $D"
echo "Дальше выложи его на GitHub (инструкция в чате) — APK соберётся автоматически."

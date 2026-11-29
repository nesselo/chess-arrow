package com.chesshelper.overlay;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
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

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1001;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0B0E14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(56, 72, 56, 60);
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("CHESS ARROW // XIAOMI PAD 6 EDITION v5.0");
        title.setTextColor(0xFF00F5A0);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Автономный визуальный мод с встроенным Stockfish (без Termux).\n\n"
                + "Важно для Xiaomi Pad 6 (HyperOS / MIUI):\n"
                + "1) Нажми кнопку №1 и разреши показ поверх других окон.\n"
                + "2) Нажми кнопку №2 и в разделе «Другие разрешения» включи «Отображать всплывающие окна в фоне».\n"
                + "3) Нажми «3. ЗАПУСТИТЬ МОД-МЕНЮ» — слева появится кнопка ♟.");
        sub.setTextColor(0xFFC4CDDC);
        sub.setTextSize(15);
        sub.setPadding(0, 20, 0, 36);
        root.addView(sub);

        root.addView(styledBtn("1. РАЗРЕШИТЬ ПОВЕРХ ОКОН", 0xFF1D2330, 0xFFFFFFFF, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            }
        }));

        root.addView(styledBtn("2. РАЗРЕШЕНИЯ XIAOMI / HYPEROS (ВСПЛЫВАЮЩИЕ ОКНА)", 0xFF232B3E, 0xFF00F5D4, v -> {
            openXiaomiPermissions();
        }));

        root.addView(styledBtn("3. ЗАПУСТИТЬ МОД-МЕНЮ + АВТО-АНАЛИЗ", 0xFF00C875, 0xFF07110C, v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала выполни шаг 1 (Поверх окон)!", Toast.LENGTH_LONG).show();
                return;
            }
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
            // Сначала запускаем саму службу с мод-меню, чтобы она гарантированно не упала
            Intent baseSvc = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(baseSvc); else startService(baseSvc);

            // Затем запрашиваем захват экрана
            try {
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
            } catch (Exception e) {
                Toast.makeText(this, "Меню запущено (захват недоступен: " + e.getMessage() + ")", Toast.LENGTH_LONG).show();
            }
        }));

        root.addView(styledBtn("ЗАПУСТИТЬ ТОЛЬКО ВИЗУАЛЬНОЕ МЕНЮ", 0xFF1B202C, 0xFFE2E8F0, v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала разреши показ поверх окон!", Toast.LENGTH_LONG).show();
                return;
            }
            Intent svc = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
            moveTaskToBack(true);
        }));

        root.addView(styledBtn("ОСТАНОВИТЬ ОВЕРЛЕЙ", 0xFF2D191E, 0xFFFF6B6B, v -> {
            stopService(new Intent(this, OverlayService.class));
            Toast.makeText(this, "Оверлей остановлен", Toast.LENGTH_SHORT).show();
        }));

        setContentView(sv);
    }

    private void openXiaomiPermissions() {
        try {
            Intent i = new Intent("miui.intent.action.APP_PERM_EDITOR");
            i.setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity");
            i.putExtra("extra_pkgname", getPackageName());
            startActivity(i);
            return;
        } catch (Exception ignored) { }
        try {
            Intent i = new Intent("miui.intent.action.APP_PERM_EDITOR");
            i.putExtra("extra_pkgname", getPackageName());
            startActivity(i);
            return;
        } catch (Exception ignored) { }
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                Intent svc = new Intent(this, OverlayService.class);
                svc.putExtra("code", resultCode);
                svc.putExtra("data", data);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
                Toast.makeText(this, "Захват экрана подключён! Нажми ♟", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Запись экрана не разрешена — работает ручной режим", Toast.LENGTH_SHORT).show();
            }
            moveTaskToBack(true);
        }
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
        lp.setMargins(0, 0, 0, 22);
        btn.setLayoutParams(lp);
        btn.setPadding(32, 30, 32, 30);
        btn.setOnClickListener(l);
        return btn;
    }

    // =========================================================================
    // ТРЕКЕР ПОЗИЦИИ НА ДОСКЕ С СТАБИЛИЗАЦИЕЙ КАДРОВ (ДЛЯ 144 ГЦ ЭКРАНОВ)
    // =========================================================================
    static class BoardTracker {
        char[][] grid = new char[8][8];
        boolean whiteTurn = true;
        boolean whiteBottom = true;
        int[][] prevSig = new int[8][8];
        int[][] lastRawSig = null;
        int stableFrames = 0;
        boolean hasPrev = false;

        BoardTracker() {
            resetStart();
        }

        void resetStart() {
            String[] rows = {
                    "rnbqkbnr",
                    "pppppppp",
                    "........",
                    "........",
                    "........",
                    "........",
                    "PPPPPPPP",
                    "RNBQKBNR"
            };
            for (int r = 0; r < 8; r++) {
                grid[r] = rows[r].toCharArray();
            }
            whiteTurn = true;
            hasPrev = false;
            lastRawSig = null;
            stableFrames = 0;
        }

        int[][] computeSignatures(Bitmap bmp, float bx, float by, float bs) {
            int[][] sig = new int[8][8];
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            for (int row = 0; row < 8; row++) {
                for (int col = 0; col < 8; col++) {
                    int rIdx = whiteBottom ? row : (7 - row);
                    int cIdx = whiteBottom ? col : (7 - col);
                    float cx = bx + (col + 0.5f) * bs;
                    float cy = by + (row + 0.5f) * bs;
                    int rad = Math.max(4, (int) (bs * 0.23f));
                    long sumLum = 0;
                    long sumSq = 0;
                    int count = 0;
                    int step = Math.max(1, rad / 4);
                    for (int dy = -rad; dy <= rad; dy += step) {
                        int py = (int) (cy + dy);
                        if (py < 0 || py >= h) continue;
                        for (int dx = -rad; dx <= rad; dx += step) {
                            int px = (int) (cx + dx);
                            if (px < 0 || px >= w) continue;
                            int c = bmp.getPixel(px, py);
                            int lum = ((c >> 16) & 0xFF) * 3 + ((c >> 8) & 0xFF) * 6 + (c & 0xFF);
                            sumLum += lum;
                            sumSq += (long) lum * lum;
                            count++;
                        }
                    }
                    if (count > 0) {
                        int mean = (int) (sumLum / count);
                        int var = (int) Math.sqrt(Math.max(0, (sumSq / count) - (long) mean * mean));
                        sig[rIdx][cIdx] = (mean << 12) | (var & 0xFFF);
                    }
                }
            }
            return sig;
        }

        private boolean isSameSig(int[][] a, int[][] b) {
            if (a == null || b == null) return false;
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 8; c++) {
                    int m1 = a[r][c] >> 12, v1 = a[r][c] & 0xFFF;
                    int m2 = b[r][c] >> 12, v2 = b[r][c] & 0xFFF;
                    if (Math.abs(m1 - m2) + Math.abs(v1 - v2) * 2 > 110) return false;
                }
            }
            return true;
        }

        boolean updateFromBitmap(Bitmap bmp, float bx, float by, float bs) {
            int[][] cur = computeSignatures(bmp, bx, by, bs);
            // Ждём 2 одинаковых кадра подряд, чтобы отсеять анимацию перемещения фигур
            if (!isSameSig(cur, lastRawSig)) {
                lastRawSig = cur;
                stableFrames = 0;
                return false;
            }
            stableFrames++;
            if (stableFrames < 1) return false;

            if (!hasPrev) {
                prevSig = cur;
                hasPrev = true;
                return true;
            }

            List<int[]> changed = new ArrayList<>();
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 8; c++) {
                    int m1 = prevSig[r][c] >> 12, v1 = prevSig[r][c] & 0xFFF;
                    int m2 = cur[r][c] >> 12, v2 = cur[r][c] & 0xFFF;
                    int diff = Math.abs(m1 - m2) + Math.abs(v1 - v2) * 2;
                    if (diff > 185) {
                        changed.add(new int[]{r, c, diff, v2});
                    }
                }
            }
            if (changed.size() < 2 || changed.size() > 6) {
                return false;
            }

            if (changed.size() == 4) {
                if (tryCastle(changed)) {
                    prevSig = cur;
                    whiteTurn = !whiteTurn;
                    return true;
                }
            }

            int[] from = null, to = null;
            int minVar = Integer.MAX_VALUE;
            int maxVar = -1;
            for (int[] cell : changed) {
                int r = cell[0], c = cell[1], var = cell[3];
                char p = grid[r][c];
                boolean isOurPiece = (p != '.') && (whiteTurn == Character.isUpperCase(p));
                if (isOurPiece && var < minVar) {
                    minVar = var;
                    from = cell;
                }
            }
            for (int[] cell : changed) {
                if (from != null && cell[0] == from[0] && cell[1] == from[1]) continue;
                int var = cell[3];
                if (var > maxVar) {
                    maxVar = var;
                    to = cell;
                }
            }

            if (from != null && to != null) {
                char piece = grid[from[0]][from[1]];
                if (piece == 'P' && to[0] == 0) piece = 'Q';
                if (piece == 'p' && to[0] == 7) piece = 'q';
                grid[to[0]][to[1]] = piece;
                grid[from[0]][from[1]] = '.';
                prevSig = cur;
                whiteTurn = !whiteTurn;
                return true;
            }
            return false;
        }

        private boolean tryCastle(List<int[]> changed) {
            int row = whiteTurn ? 7 : 0;
            int onRow = 0;
            for (int[] c : changed) if (c[0] == row) onRow++;
            if (onRow != 4) return false;
            if (grid[row][4] == (whiteTurn ? 'K' : 'k') && grid[row][7] == (whiteTurn ? 'R' : 'r')
                    && grid[row][5] == '.' && grid[row][6] == '.') {
                grid[row][6] = grid[row][4];
                grid[row][5] = grid[row][7];
                grid[row][4] = '.';
                grid[row][7] = '.';
                return true;
            }
            if (grid[row][4] == (whiteTurn ? 'K' : 'k') && grid[row][0] == (whiteTurn ? 'R' : 'r')
                    && grid[row][1] == '.' && grid[row][2] == '.' && grid[row][3] == '.') {
                grid[row][2] = grid[row][4];
                grid[row][3] = grid[row][0];
                grid[row][4] = '.';
                grid[row][0] = '.';
                return true;
            }
            return false;
        }

        String toFen() {
            StringBuilder sb = new StringBuilder();
            for (int r = 0; r < 8; r++) {
                int empty = 0;
                for (int c = 0; c < 8; c++) {
                    char ch = grid[r][c];
                    if (ch == '.') {
                        empty++;
                    } else {
                        if (empty > 0) {
                            sb.append(empty);
                            empty = 0;
                        }
                        sb.append(ch);
                    }
                }
                if (empty > 0) sb.append(empty);
                if (r < 7) sb.append('/');
            }
            sb.append(whiteTurn ? " w " : " b ");
            StringBuilder cast = new StringBuilder();
            if (grid[7][4] == 'K' && grid[7][7] == 'R') cast.append('K');
            if (grid[7][4] == 'K' && grid[7][0] == 'R') cast.append('Q');
            if (grid[0][4] == 'k' && grid[0][7] == 'r') cast.append('k');
            if (grid[0][4] == 'k' && grid[0][0] == 'r') cast.append('q');
            sb.append(cast.length() > 0 ? cast.toString() : "-");
            sb.append(" - 0 1");
            return sb.toString();
        }
    }

    // =========================================================================
    // ВСТРОЕННЫЙ ДВИЖОК STOCKFISH (UCI)
    // =========================================================================
    static class EmbeddedStockfish {
        private Process proc;
        private BufferedReader reader;
        private BufferedWriter writer;
        boolean ready = false;

        boolean start(Context ctx) {
            try {
                String libDir = ctx.getApplicationInfo().nativeLibraryDir;
                File bin = new File(libDir, "libstockfish.so");
                if (!bin.exists()) return false;
                ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath());
                pb.redirectErrorStream(true);
                proc = pb.start();
                reader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                writer = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream()));
                send("uci");
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.contains("uciok")) break;
                }
                send("setoption name Threads value 4");
                send("setoption name Hash value 64");
                send("setoption name MultiPV value 2");
                send("isready");
                while ((line = reader.readLine()) != null) {
                    if (line.contains("readyok")) {
                        ready = true;
                        break;
                    }
                }
                return ready;
            } catch (Exception e) {
                return false;
            }
        }

        private void send(String cmd) throws Exception {
            writer.write(cmd + "\n");
            writer.flush();
        }

        static class Result {
            String bestMove = "";
            String altMove = "";
            int cp = 0;
            int mate = 0;
            int depth = 0;
        }

        synchronized Result analyze(String fen, int moveTimeMs) {
            if (!ready) return null;
            Result res = new Result();
            try {
                send("position fen " + fen);
                send("go movetime " + moveTimeMs);
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("info ") && line.contains(" pv ")) {
                        String[] parts = line.split("\\s+");
                        int mpv = 1;
                        for (int i = 0; i < parts.length - 1; i++) {
                            if (parts[i].equals("multipv")) mpv = Integer.parseInt(parts[i + 1]);
                            if (parts[i].equals("depth") && mpv == 1) res.depth = Integer.parseInt(parts[i + 1]);
                            if (parts[i].equals("cp") && mpv == 1) {
                                res.cp = Integer.parseInt(parts[i + 1]);
                                res.mate = 0;
                            }
                            if (parts[i].equals("mate") && mpv == 1) {
                                res.mate = Integer.parseInt(parts[i + 1]);
                            }
                            if (parts[i].equals("pv")) {
                                if (mpv == 1) res.bestMove = parts[i + 1];
                                else if (mpv == 2) res.altMove = parts[i + 1];
                                break;
                            }
                        }
                    } else if (line.startsWith("bestmove ")) {
                        String[] p = line.split("\\s+");
                        if (p.length > 1 && res.bestMove.isEmpty()) res.bestMove = p[1];
                        break;
                    }
                }
            } catch (Exception ignored) { }
            return res;
        }

        void stop() {
            try {
                if (writer != null) send("quit");
                if (proc != null) proc.destroy();
            } catch (Exception ignored) { }
        }
    }

    // =========================================================================
    // ВИЗУАЛЬНЫЙ СЛОЙ ОТРИСОВКИ (СТРЕЛКИ, ПОДСВЕТКА, HUD, КАЛИБРОВКА)
    // =========================================================================
    static class Arrow {
        float x1, y1, x2, y2, w, r;
        boolean knight;
        String label = "";
    }

    static class ArrowView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        List<Arrow> arrows = new ArrayList<>();
        float fromX = -1, fromY = -1, toX = -1, toY = -1;
        String title = "", sub = "", infoLine = "";
        float winPct = 50f;
        float bx, by, bs;
        boolean calibrating = false;
        volatile boolean hasData = false;

        ArrowView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            initDefaultBoardGeometry(c);
        }

        static void initDefaultBoardGeometry(Context c) {
            SharedPreferences sp = c.getSharedPreferences("p", 0);
            if (!sp.contains("bx")) {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                float minSide = Math.min(dm.widthPixels, dm.heightPixels);
                float boardSize = minSide * 0.78f;
                float defBs = boardSize / 8f;
                float defBx = (dm.widthPixels - boardSize) / 2f;
                float defBy = (dm.heightPixels - boardSize) / 2f;
                sp.edit().putFloat("bx", defBx).putFloat("by", defBy).putFloat("bs", defBs).apply();
            }
        }

        int[] getThemeColors(int theme) {
            if (theme == 1) return new int[]{0xFF00F5D4, 0xFFFF007F, 0xFF9B5DE5};
            if (theme == 2) return new int[]{0xFFFFD166, 0xFF06D6A0, 0xFF118AB2};
            return new int[]{0xFF2ECC71, 0xFF3498DB, 0xFFF5A623};
        }

        @Override
        protected void onDraw(Canvas cv) {
            SharedPreferences sp = getContext().getSharedPreferences("p", 0);
            bx = sp.getFloat("bx", 200f);
            by = sp.getFloat("by", 200f);
            bs = sp.getFloat("bs", 120f);

            if (calibrating) {
                drawCalibrationGrid(cv);
                return;
            }

            if (!hasData) return;

            boolean showHud = sp.getBoolean("hud", true);
            boolean showArrows = sp.getBoolean("arrows", true);
            boolean showAlt = sp.getBoolean("alt", true);
            boolean showMarks = sp.getBoolean("marks", true);
            boolean showGlow = sp.getBoolean("glow", true);
            boolean showEval = sp.getBoolean("evalbar", true);
            int alphaPct = sp.getInt("alpha", 92);
            float scaleW = sp.getInt("width", 100) / 100f;
            int[] palette = getThemeColors(sp.getInt("theme", 0));

            if (showMarks && fromX > 0 && toX > 0) {
                int baseAlpha = (int) (255 * (alphaPct / 100f));
                p.setShader(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor((palette[0] & 0x00FFFFFF) | ((int) (baseAlpha * 0.35f) << 24));
                float r = bs * 0.46f;
                cv.drawRoundRect(new RectF(fromX - r, fromY - r, fromX + r, fromY + r), 18, 18, p);
                p.setColor((palette[0] & 0x00FFFFFF) | ((int) (baseAlpha * 0.55f) << 24));
                cv.drawRoundRect(new RectF(toX - r, toY - r, toX + r, toY + r), 18, 18, p);
            }

            if (showArrows) {
                for (int i = arrows.size() - 1; i >= 0; i--) {
                    if (i > 0 && !showAlt) continue;
                    drawArrow(cv, arrows.get(i), palette[Math.min(i, palette.length - 1)], alphaPct, scaleW, showGlow);
                }
            }

            if (showEval && bs > 20) {
                drawEvalBar(cv, winPct, alphaPct);
            }

            if (showHud && !title.isEmpty()) {
                drawHud(cv, alphaPct, palette[0]);
            }
        }

        void drawCalibrationGrid(Canvas cv) {
            float size = bs * 8f;
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x4400F5A0);
            cv.drawRect(bx, by, bx + size, by + size, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3.5f);
            p.setColor(0xFF00F5A0);
            for (int i = 0; i <= 8; i++) {
                float posX = bx + i * bs;
                float posY = by + i * bs;
                cv.drawLine(posX, by, posX, by + size, p);
                cv.drawLine(bx, posY, bx + size, posY, p);
            }
            // Крупные маркеры для удобного захвата пальцем/стилусом на планшете
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFF007F);
            cv.drawCircle(bx, by, 38f, p);
            p.setColor(0xFF00F5D4);
            cv.drawCircle(bx + size, by + size, 38f, p);
        }

        void drawEvalBar(Canvas cv, float win, int alphaPct) {
            float barW = Math.max(14, bs * 0.13f);
            float barH = bs * 8f;
            float x = Math.max(6, bx - barW - 8);
            float y = by;
            int a = (int) (235 * (alphaPct / 100f));

            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor((a << 24) | 0x161922);
            cv.drawRoundRect(new RectF(x, y, x + barW, y + barH), barW / 2, barW / 2, p);

            float fillH = barH * Math.max(0.05f, Math.min(0.95f, win / 100f));
            p.setColor((a << 24) | 0xF4F7FA);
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

            float sx = pts[0] + (float) (d0x / l0) * a.r * 0.42f;
            float sy = pts[1] + (float) (d0y / l0) * a.r * 0.42f;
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

            if (glow) {
                glowPaint.setStyle(Paint.Style.STROKE);
                glowPaint.setStrokeWidth(w + 14);
                glowPaint.setColor((themeCol & 0x00FFFFFF) | ((int) (alphaByte * 0.5f) << 24));
                glowPaint.setMaskFilter(new BlurMaskFilter(16, BlurMaskFilter.Blur.NORMAL));
                cv.drawPath(body, glowPaint);
                glowPaint.setStyle(Paint.Style.FILL);
                cv.drawPath(head, glowPaint);
            }

            p.setShader(null);
            p.setMaskFilter(null);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(((int) (alphaByte * 0.75f) << 24) | 0x0A0C10);
            p.setStrokeWidth(w + 8);
            cv.drawPath(body, p);

            p.setShader(new LinearGradient(sx, sy, tx, ty, startCol, mainCol, Shader.TileMode.CLAMP));
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(w);
            cv.drawPath(body, p);

            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(mainCol);
            cv.drawPath(head, p);

            if (!a.label.isEmpty()) {
                float ts = bs * 0.21f;
                p.setTextSize(ts);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                float tw = p.measureText(a.label);
                float cx = a.x2 + bs * 0.28f, cy = a.y2 - bs * 0.28f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xEE14171F);
                RectF badge = new RectF(cx - tw / 2 - ts * 0.42f, cy - ts * 0.85f, cx + tw / 2 + ts * 0.42f, cy + ts * 0.35f);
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

        void drawHud(Canvas cv, int alphaPct, int accentCol) {
            float w = Math.min(bs * 8f, getWidth() - 32);
            float x = Math.max(16, Math.min(bx, getWidth() - w - 16));
            float h = 165f;
            float y;
            if (by - h - 16 >= 40) y = by - h - 16;
            else if (by + bs * 8f + 16 + h <= getHeight() - 20) y = by + bs * 8f + 16;
            else y = 40;

            int bgAlpha = (int) (235 * (alphaPct / 100f));
            RectF card = new RectF(x, y, x + w, y + h);

            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor((bgAlpha << 24) | 0x13161F);
            cv.drawRoundRect(card, 30, 30, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f);
            p.setColor((accentCol & 0x00FFFFFF) | ((int) (bgAlpha * 0.7f) << 24));
            cv.drawRoundRect(card, 30, 30, p);

            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(36f);
            p.setColor(Color.WHITE);
            cv.drawText(title, x + 30, y + 50, p);

            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(26f);
            p.setColor(0xFF00F5A0);
            cv.drawText(sub, x + 30, y + 92, p);

            p.setColor(0xFFB0BAC8);
            cv.drawText(infoLine, x + 30, y + 134, p);
        }
    }

    // =========================================================================
    // СЛУЖБА: ПЛАВАЮЩЕЕ МОД-МЕНЮ + MEDIA PROJECTION + STOCKFISH
    // =========================================================================
    public static class OverlayService extends Service {
        WindowManager wm;
        ArrowView arrowView;
        View floatBtn;
        View menuPanel;
        View calibTouchLayer;
        WindowManager.LayoutParams btnParams;
        boolean menuOpen = false;

        MediaProjection projection;
        VirtualDisplay virtualDisplay;
        ImageReader imageReader;
        EmbeddedStockfish engine;
        BoardTracker tracker;
        Handler handler;
        volatile boolean running = false;

        @Override
        public IBinder onBind(Intent i) {
            return null;
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int id) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(new NotificationChannel("o", "Chess Mod Menu", NotificationManager.IMPORTANCE_LOW));
                }
                Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "o") : new Notification.Builder(this);
                nb.setContentTitle("Chess Arrow Mod Menu активен").setSmallIcon(android.R.drawable.ic_menu_compass);

                boolean hasMediaData = (intent != null && intent.hasExtra("data"));
                if (Build.VERSION.SDK_INT >= 34) {
                    int fgsType = hasMediaData
                            ? (ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                            : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                    startForeground(1, nb.build(), fgsType);
                } else if (Build.VERSION.SDK_INT >= 29 && hasMediaData) {
                    startForeground(1, nb.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                } else {
                    startForeground(1, nb.build());
                }

                if (arrowView == null) {
                    wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
                    int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;

                    arrowView = new ArrowView(this);
                    WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                            PixelFormat.TRANSLUCENT);
                    p.gravity = Gravity.TOP | Gravity.LEFT;
                    if (Build.VERSION.SDK_INT >= 28) {
                        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    }
                    wm.addView(arrowView, p);

                    setupFloatingMenu(type);

                    tracker = new BoardTracker();
                    tracker.whiteBottom = getSharedPreferences("p", 0).getBoolean("whiteBottom", true);
                    engine = new EmbeddedStockfish();
                    handler = new Handler(Looper.getMainLooper());
                    running = true;

                    Toast.makeText(this, "Мод-меню готово! Иконка ♟ слева", Toast.LENGTH_SHORT).show();

                    new Thread(() -> {
                        boolean ok = engine.start(this);
                        handler.post(() -> {
                            if (ok) {
                                runAnalysis();
                            } else {
                                Toast.makeText(this, "Stockfish не запустился — проверь APK", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }).start();
                }

                if (hasMediaData && projection == null) {
                    int code = intent.getIntExtra("code", Activity.RESULT_CANCELED);
                    Intent data = intent.getParcelableExtra("data");
                    MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                    projection = mpm.getMediaProjection(code, data);
                    if (projection != null) {
                        projection.registerCallback(new MediaProjection.Callback() {
                            @Override
                            public void onStop() {
                                projection = null;
                            }
                        }, handler);
                        startScreenCaptureLoop();
                    }
                }
            } catch (Exception e) {
                Toast.makeText(this, "Ошибка службы: " + e.getClass().getSimpleName() + ": " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return START_STICKY;
        }

        private void startScreenCaptureLoop() {
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            int width = dm.widthPixels;
            int height = dm.heightPixels;
            int dpi = dm.densityDpi;

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            virtualDisplay = projection.createVirtualDisplay(
                    "ChessCapture", width, height, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(), null, handler);

            new Thread(() -> {
                while (running && projection != null) {
                    try {
                        Thread.sleep(650);
                        if (arrowView != null && arrowView.calibrating) continue;
                        Image img = imageReader.acquireLatestImage();
                        if (img == null) continue;
                        Bitmap bmp = imageToBitmap(img);
                        img.close();
                        if (bmp != null) {
                            SharedPreferences sp = getSharedPreferences("p", 0);
                            float bx = sp.getFloat("bx", 200f);
                            float by = sp.getFloat("by", 200f);
                            float bs = sp.getFloat("bs", 120f);
                            boolean changed = tracker.updateFromBitmap(bmp, bx, by, bs);
                            bmp.recycle();
                            if (changed) {
                                runAnalysis();
                            }
                        }
                    } catch (Exception ignored) { }
                }
            }).start();
        }

        private Bitmap imageToBitmap(Image image) {
            Image.Plane[] planes = image.getPlanes();
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * image.getWidth();
            Bitmap bmp = Bitmap.createBitmap(
                    image.getWidth() + rowPadding / pixelStride,
                    image.getHeight(), Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buffer);
            return bmp;
        }

        private void runAnalysis() {
            if (engine == null || !engine.ready) return;
            int thinkMs = getSharedPreferences("p", 0).getInt("thinkMs", 750);
            new Thread(() -> {
                String fen = tracker.toFen();
                EmbeddedStockfish.Result res = engine.analyze(fen, thinkMs);
                if (res == null || res.bestMove.length() < 4) return;
                handler.post(() -> showMoveOnOverlay(res));
            }).start();
        }

        private float[] sqCenter(String sq, float bx, float by, float bs, boolean whiteBottom) {
            int f = sq.charAt(0) - 'a';
            int r = sq.charAt(1) - '1';
            int col = whiteBottom ? f : (7 - f);
            int row = whiteBottom ? (7 - r) : r;
            return new float[]{bx + (col + 0.5f) * bs, by + (row + 0.5f) * bs};
        }

        private void showMoveOnOverlay(EmbeddedStockfish.Result res) {
            if (arrowView == null) return;
            SharedPreferences sp = getSharedPreferences("p", 0);
            float bx = sp.getFloat("bx", 200f);
            float by = sp.getFloat("by", 200f);
            float bs = sp.getFloat("bs", 120f);
            boolean wb = tracker.whiteBottom;

            String m1 = res.bestMove;
            float[] p1 = sqCenter(m1.substring(0, 2), bx, by, bs, wb);
            float[] p2 = sqCenter(m1.substring(2, 4), bx, by, bs, wb);

            int fromR = 8 - (m1.charAt(1) - '0');
            int fromC = m1.charAt(0) - 'a';
            char piece = (fromR >= 0 && fromR < 8 && fromC >= 0 && fromC < 8) ? tracker.grid[fromR][fromC] : 'P';
            boolean isKnight = Character.toUpperCase(piece) == 'N';

            double win = 50.0 + 50.0 * (2.0 / (1.0 + Math.exp(-0.00368 * Math.max(-1500, Math.min(1500, res.cp)))) - 1.0);
            if (res.mate > 0) win = 99.0;
            else if (res.mate < 0) win = 1.0;

            List<Arrow> list = new ArrayList<>();
            Arrow mainArrow = new Arrow();
            mainArrow.x1 = p1[0];
            mainArrow.y1 = p1[1];
            mainArrow.x2 = p2[0];
            mainArrow.y2 = p2[1];
            mainArrow.w = bs * 0.17f;
            mainArrow.r = bs * 0.42f;
            mainArrow.knight = isKnight;
            mainArrow.label = Math.round(win) + "%";
            list.add(mainArrow);

            if (res.altMove.length() >= 4) {
                String m2 = res.altMove;
                float[] a1 = sqCenter(m2.substring(0, 2), bx, by, bs, wb);
                float[] a2 = sqCenter(m2.substring(2, 4), bx, by, bs, wb);
                Arrow altArrow = new Arrow();
                altArrow.x1 = a1[0];
                altArrow.y1 = a1[1];
                altArrow.x2 = a2[0];
                altArrow.y2 = a2[1];
                altArrow.w = bs * 0.11f;
                altArrow.r = bs * 0.42f;
                altArrow.label = "";
                list.add(altArrow);
            }

            arrowView.arrows = list;
            arrowView.fromX = p1[0];
            arrowView.fromY = p1[1];
            arrowView.toX = p2[0];
            arrowView.toY = p2[1];
            arrowView.winPct = (float) win;
            arrowView.title = "Лучший ход: " + m1.substring(0, 2) + " → " + m1.substring(2, 4);
            String evalStr = res.mate != 0 ? ("Мат в " + Math.abs(res.mate)) : String.format(Locale.US, "%+.2f", res.cp / 100.0);
            arrowView.sub = "Оценка: " + evalStr + " · Шанс победы: " + Math.round(win) + "%";
            arrowView.infoLine = "Глубина " + res.depth + (res.altMove.isEmpty() ? "" : (" · Запасной: " + res.altMove));
            arrowView.hasData = true;
            arrowView.invalidate();
        }

        private void showTestVisuals() {
            EmbeddedStockfish.Result fake = new EmbeddedStockfish.Result();
            fake.bestMove = "e2e4";
            fake.altMove = "d2d4";
            fake.cp = 35;
            fake.depth = 18;
            showMoveOnOverlay(fake);
        }

        private void setupFloatingMenu(int type) {
            final SharedPreferences sp = getSharedPreferences("p", 0);

            TextView icon = new TextView(this);
            icon.setText("♟");
            icon.setTextSize(26);
            icon.setTextColor(0xFF00F5A0);
            icon.setGravity(Gravity.CENTER);
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setShape(GradientDrawable.OVAL);
            iconBg.setColor(0xF2121620);
            iconBg.setStroke(4, 0xFF00F5A0);
            icon.setBackground(iconBg);
            floatBtn = icon;

            int size = (int) (getResources().getDisplayMetrics().density * 56);
            btnParams = new WindowManager.LayoutParams(
                    size, size, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            btnParams.gravity = Gravity.TOP | Gravity.LEFT;
            btnParams.x = 32;
            btnParams.y = 220;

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
                            if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved = true;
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
            card.setPadding(40, 32, 40, 32);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF612151E);
            bg.setCornerRadius(36);
            bg.setStroke(3, 0xFF00F5A0);
            card.setBackground(bg);

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(this);
            title.setText("CHESS MOD // PAD 6 VISUALS");
            title.setTextColor(0xFF00F5A0);
            title.setTextSize(16);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            header.addView(title);

            TextView close = new TextView(this);
            close.setText("✕");
            close.setTextColor(0xFFFF6B6B);
            close.setTextSize(20);
            close.setPadding(24, 4, 8, 4);
            close.setOnClickListener(v -> toggleMenu(type, sp));
            header.addView(close);
            card.addView(header);

            ScrollView sv = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, 14, 0, 8);
            sv.addView(list);

            list.addView(menuActionBtn("🎯 Калибровать сетку 8×8", 0xFF00C875, 0xFF09120D, v -> {
                toggleMenu(type, sp);
                startCalibrationOverlay(type, sp);
            }));

            list.addView(menuActionBtn("🔍 Пересчитать позицию сейчас", 0xFF23304A, 0xFF00F5D4, v -> {
                runAnalysis();
                Toast.makeText(this, "Анализ запущен...", Toast.LENGTH_SHORT).show();
            }));

            list.addView(menuActionBtn("⚡ Тест визуалов (e2 → e4)", 0xFF283044, 0xFFFFFFFF, v -> {
                showTestVisuals();
            }));

            list.addView(menuActionBtn("🔄 Новая партия (сброс доски)", 0xFF252B3B, 0xFFFFFFFF, v -> {
                tracker.resetStart();
                runAnalysis();
                Toast.makeText(this, "Начальная позиция установлена", Toast.LENGTH_SHORT).show();
            }));

            Switch sideSw = new Switch(this);
            sideSw.setText("Я играю белыми (снизу)");
            sideSw.setTextColor(0xFFE2E8F0);
            sideSw.setTextSize(14);
            sideSw.setPadding(0, 12, 0, 12);
            sideSw.setChecked(sp.getBoolean("whiteBottom", true));
            sideSw.setOnCheckedChangeListener((b, on) -> {
                sp.edit().putBoolean("whiteBottom", on).apply();
                tracker.whiteBottom = on;
                tracker.hasPrev = false;
                runAnalysis();
            });
            list.addView(sideSw);

            addSwitch(list, sp, "arrows", "Стрелки лучших ходов", true);
            addSwitch(list, sp, "alt", "Запасной ход (2-я стрелка)", true);
            addSwitch(list, sp, "glow", "Неоновое свечение (Glow)", true);
            addSwitch(list, sp, "marks", "Подсветка клеток хода", true);
            addSwitch(list, sp, "evalbar", "Полоска оценки сбоку", true);
            addSwitch(list, sp, "hud", "HUD-панель оценки", true);

            addSlider(list, sp, "alpha", "Прозрачность", 30, 100, 92);
            addSlider(list, sp, "width", "Толщина стрелок", 50, 160, 100);

            LinearLayout themes = new LinearLayout(this);
            themes.setOrientation(LinearLayout.HORIZONTAL);
            themes.setPadding(0, 18, 0, 8);
            String[] names = {"Изумруд", "Киберпанк", "Золото"};
            int[] cols = {0xFF2ECC71, 0xFF00F5D4, 0xFFFFD166};
            for (int idx = 0; idx < 3; idx++) {
                final int tIdx = idx;
                Button tb = new Button(this);
                tb.setText(names[idx]);
                tb.setTextSize(12);
                tb.setAllCaps(false);
                tb.setTextColor(0xFF0E1015);
                tb.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable tbg = new GradientDrawable();
                tbg.setColor(cols[idx]);
                tbg.setCornerRadius(18);
                tb.setBackground(tbg);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                blp.setMargins(6, 0, 6, 0);
                tb.setLayoutParams(blp);
                tb.setOnClickListener(v -> {
                    sp.edit().putInt("theme", tIdx).apply();
                    if (arrowView != null) arrowView.invalidate();
                });
                themes.addView(tb);
            }
            list.addView(themes);

            card.addView(sv);
            menuPanel = card;

            DisplayMetrics dm = getResources().getDisplayMetrics();
            int width = Math.min((int) (dm.widthPixels * 0.72), 680);
            WindowManager.LayoutParams mp = new WindowManager.LayoutParams(
                    width, WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            mp.gravity = Gravity.CENTER;
            wm.addView(menuPanel, mp);
            menuOpen = true;
        }

        private Button menuActionBtn(String text, int bg, int fg, View.OnClickListener l) {
            Button b = new Button(this);
            b.setText(text);
            b.setTextSize(13);
            b.setAllCaps(false);
            b.setTextColor(fg);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(bg);
            gd.setCornerRadius(20);
            b.setBackground(gd);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 8, 0, 8);
            b.setLayoutParams(lp);
            b.setOnClickListener(l);
            return b;
        }

        private void startCalibrationOverlay(int type, SharedPreferences sp) {
            arrowView.calibrating = true;
            arrowView.invalidate();

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            box.setPadding(40, 32, 40, 72);

            TextView hint = new TextView(this);
            hint.setText("Тяни РОЗОВЫЙ круг (верх-лево) и БИРЮЗОВЫЙ круг (низ-право), чтобы накрыть сеткой доску 8×8");
            hint.setTextColor(Color.WHITE);
            hint.setBackgroundColor(0xDD12151E);
            hint.setPadding(28, 18, 28, 18);
            hint.setTextSize(14);
            box.addView(hint);

            Button done = menuActionBtn("✔ ГОТОВО", 0xFF00F5A0, 0xFF09120D, v -> {
                arrowView.calibrating = false;
                arrowView.invalidate();
                if (calibTouchLayer != null) {
                    wm.removeView(calibTouchLayer);
                    calibTouchLayer = null;
                }
                tracker.hasPrev = false;
                runAnalysis();
            });
            box.addView(done);

            box.setOnTouchListener(new View.OnTouchListener() {
                int mode = 0;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    float x = e.getRawX();
                    float y = e.getRawY();
                    float bx = sp.getFloat("bx", 200f);
                    float by = sp.getFloat("by", 200f);
                    float bs = sp.getFloat("bs", 120f);
                    float ex = bx + bs * 8f;
                    float ey = by + bs * 8f;

                    if (e.getAction() == MotionEvent.ACTION_DOWN) {
                        double d1 = Math.hypot(x - bx, y - by);
                        double d2 = Math.hypot(x - ex, y - ey);
                        if (d1 < 150) mode = 1;
                        else if (d2 < 150) mode = 2;
                        else mode = 0;
                        return mode != 0;
                    } else if (e.getAction() == MotionEvent.ACTION_MOVE && mode != 0) {
                        if (mode == 1) {
                            float newSize = Math.max(260f, ex - x);
                            float newBs = newSize / 8f;
                            sp.edit().putFloat("bx", x).putFloat("by", y).putFloat("bs", newBs).apply();
                        } else if (mode == 2) {
                            float newSize = Math.max(260f, x - bx);
                            float newBs = newSize / 8f;
                            sp.edit().putFloat("bs", newBs).apply();
                        }
                        arrowView.invalidate();
                        return true;
                    }
                    return false;
                }
            });

            calibTouchLayer = box;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wm.addView(calibTouchLayer, lp);
        }

        private void addSwitch(LinearLayout parent, SharedPreferences sp, String key, String label, boolean def) {
            Switch sw = new Switch(this);
            sw.setText(label);
            sw.setTextColor(0xFFE2E8F0);
            sw.setTextSize(14);
            sw.setPadding(0, 8, 0, 8);
            sw.setChecked(sp.getBoolean(key, def));
            sw.setOnCheckedChangeListener((b, on) -> {
                sp.edit().putBoolean(key, on).apply();
                if (arrowView != null) arrowView.invalidate();
            });
            parent.addView(sw);
        }

        private void addSlider(LinearLayout parent, SharedPreferences sp, String key, String title, int min, int max, int def) {
            int cur = sp.getInt(key, def);
            TextView tv = new TextView(this);
            tv.setText(title + ": " + cur + "%");
            tv.setTextColor(0xFFD0D8E8);
            tv.setTextSize(13);
            tv.setPadding(0, 12, 0, 4);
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
                    if (arrowView != null) arrowView.invalidate();
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });
            parent.addView(sb);
        }

        @Override
        public void onDestroy() {
            running = false;
            try { if (engine != null) engine.stop(); } catch (Exception ignored) { }
            try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) { }
            try { if (imageReader != null) imageReader.close(); } catch (Exception ignored) { }
            try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
            try { if (arrowView != null) wm.removeView(arrowView); } catch (Exception ignored) { }
            try { if (floatBtn != null) wm.removeView(floatBtn); } catch (Exception ignored) { }
            try { if (menuPanel != null) wm.removeView(menuPanel); } catch (Exception ignored) { }
            try { if (calibTouchLayer != null) wm.removeView(calibTouchLayer); } catch (Exception ignored) { }
            super.onDestroy();
        }
    }
}

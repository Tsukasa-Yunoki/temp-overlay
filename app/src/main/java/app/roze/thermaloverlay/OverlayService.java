package app.roze.thermaloverlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Locale;

public class OverlayService extends Service {
    public static final String ACTION_STOP = "app.roze.thermaloverlay.STOP";
    private WindowManager wm;
    private TextView view;
    private WindowManager.LayoutParams params;
    private Handler handler;
    private Sampler sampler;
    private GradientDrawable bgDrawable;
    private double powerEma = -1;
    private java.io.BufferedWriter logWriter;
    private int logCount;

    /** 記録ON/OFF設定に合わせて記録ファイルを開閉する (セッション=開始ごとのCSV)。 */
    private void syncRecording() {
        boolean want = false;
        try { want = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("record", true); } catch (Exception ignored) {}
        try {
            if (want && logWriter == null) {
                String name = "thermal_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date()) + ".csv";
                java.io.File f = new java.io.File(RecordLog.dir(this), name);
                logWriter = new java.io.BufferedWriter(new java.io.FileWriter(f));
                logWriter.write(RecordLog.HEADER + "\n");
                logWriter.flush();
                logCount = 0;
            } else if (!want && logWriter != null) {
                logWriter.close();
                logWriter = null;
            }
        } catch (Exception ignored) {}
    }

    private static String f1(Number v) { return v == null ? "" : String.format(Locale.US, "%.1f", v.doubleValue()); }

    private void writeRecord(Sampler.Sample s) {
        if (logWriter == null) return;
        try {
            // 項目ごとの記録 ON/OFF (設定の「記録」チェック)。OFF の列は空で書く
            SharedPreferences spr = getSharedPreferences("settings", MODE_PRIVATE);
            boolean rBatt = spr.getBoolean("rec_batt", true), rSoc = spr.getBoolean("rec_soc", true),
                    rGpu = spr.getBoolean("rec_gpu", true), rSkin = spr.getBoolean("rec_skin", true),
                    rPower = spr.getBoolean("rec_power", true), rLevel = spr.getBoolean("rec_level", true),
                    rFreq = spr.getBoolean("rec_freq", true), rHz = spr.getBoolean("rec_hz", true),
                    rMem = spr.getBoolean("rec_mem", true), rThermal = spr.getBoolean("rec_thermal", true);
            StringBuilder b = new StringBuilder();
            b.append(System.currentTimeMillis());
            b.append(',').append(rBatt ? f1(s.battTempC) : "");
            b.append(',').append(rSoc ? f1(s.socTempC) : "");
            b.append(',').append(rGpu ? f1(s.gpuTempC) : "");
            b.append(',').append(rSkin ? f1(s.skinTempC) : "");
            b.append(',').append(rPower && s.powerW != null ? String.format(Locale.US, "%.2f", s.powerW) : "");
            b.append(',').append(rPower ? (s.charging ? "1" : "0") : "");
            b.append(',').append(rLevel && s.battLevel != null ? s.battLevel.toString() : "");
            b.append(',').append(rFreq && s.perfFreqGhz != null ? String.format(Locale.US, "%.2f", s.perfFreqGhz) : "");
            b.append(',').append(rHz && s.refreshHz != null ? String.format(Locale.US, "%.0f", (double) s.refreshHz) : "");
            b.append(',').append(rMem && s.memPct != null ? String.format(Locale.US, "%.1f", s.memPct) : "");
            b.append(',').append(rMem && s.memUsedMb != null ? String.format(Locale.US, "%.0f", s.memUsedMb) : "");
            b.append(',').append(rThermal && s.thermalStatus != null ? s.thermalStatus.toString() : "");
            b.append('\n');
            logWriter.write(b.toString());
            if (++logCount % 10 == 0) logWriter.flush();
        } catch (Exception ignored) {}
    }

    // 色しきい値 (℃)。アプリ側スライダーで変更でき、update() のたびに設定を読み直す
    private int thSocY = 70, thSocR = 80, thGpuY = 70, thGpuR = 80, thBattY = 38, thBattR = 43, thSkinY = 38, thSkinR = 43;
    private int ovFrame = 0xFF4CC2FF, ovBg = 0x2C2C2C, frameAlpha = 255, textAlpha = 255;
    private int baseText = Color.WHITE; // 背景が明るい色の時は濃い文字に切り替える
    /** kind: 0=電池 1=SoC 2=GPU 3=外装 */
    /** 横幅の概算 (半角=1、全角=2) 。横向きモードの行分けバランス用。 */
    private static int segWidth(String t) {
        int w = 0;
        for (int i = 0; i < t.length(); i++) w += t.charAt(i) < 128 ? 1 : 2;
        return w;
    }

    private int colorFor(int kind, double c) {
        int y, r;
        if (kind == 1) { y = thSocY; r = thSocR; }
        else if (kind == 2) { y = thGpuY; r = thGpuR; }
        else if (kind == 3) { y = thSkinY; r = thSkinR; }
        else { y = thBattY; r = thBattR; }
        return c >= r ? 0xFFFF5252 : c >= y ? 0xFFFFC107 : baseText;
    }

    private static final String[] THERMAL_NAMES = {"正常", "軽度", "中度", "重度", "危機", "緊急", "停止"};
    /** サーマル状態の色: 中度 (2) で黄色、重度 (3) 以上で赤色。 */
    private int thermalColor(Integer st) {
        if (st == null) return baseText;
        if (st >= 3) return 0xFFFF5252;
        if (st == 2) return 0xFFFFC107;
        return baseText;
    }

    /** 背景の不透明度 (0..255)。アプリ側スライダーが SharedPreferences に保存する。 */
    private int bgAlpha() {
        try {
            SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
            return Math.max(0, Math.min(255, sp.getInt("bg_alpha", 204)));
        } catch (Exception e) { return 204; }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { update(); } catch (Exception ignored) {}
            if (handler != null) handler.postDelayed(this, intervalMs());
        }
    };

    /** 更新間隔 (ms)。アプリ側の設定を毎回読むので変更が即効く。 */
    private long intervalMs() {
        try { return getSharedPreferences("settings", MODE_PRIVATE).getLong("interval_ms", 1000L); }
        catch (Exception e) { return 1000L; }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, buildNotification());
        if (view == null) createOverlay();
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
            sampler = new Sampler();
            handler.post(tick);
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        String ch = "overlay";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(ch, "温度モニター", NotificationManager.IMPORTANCE_LOW));
        }
        Intent stop = new Intent(this, OverlayService.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 0, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent po = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        return b.setContentTitle("温度モニター表示中")
                .setContentText("タップでアプリを開く / 通知から停止できます")
                .setSmallIcon(android.R.drawable.presence_online)
                .setContentIntent(po)
                .addAction(new Notification.Action.Builder(null, "停止", ps).build())
                .build();
    }

    private void createOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        view = new TextView(this);
        view.setTextColor(Color.WHITE);
        view.setTextSize(13);
        view.setPadding(28, 14, 28, 14);
        bgDrawable = new GradientDrawable();
        bgDrawable.setColor((bgAlpha() << 24) | 0x002C2C2C);
        // ピル型ではなく小さめ角丸の四角 (ユーザーの好み)
        bgDrawable.setCornerRadius(8 * getResources().getDisplayMetrics().density);
        bgDrawable.setStroke(2, 0xFF4CC2FF);
        view.setBackground(bgDrawable);
        view.setText("…℃");

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        try {
            SharedPreferences spp = getSharedPreferences("settings", MODE_PRIVATE);
            params.x = spp.getInt("pos_x", 24);
            params.y = spp.getInt("pos_y", 120);
        } catch (Exception e) { params.x = 24; params.y = 120; }

        view.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY; float touchX, touchY; long downAt; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = params.x; startY = params.y;
                        touchX = e.getRawX(); touchY = e.getRawY();
                        downAt = System.currentTimeMillis(); moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - touchX);
                        int dy = (int) (e.getRawY() - touchY);
                        if (Math.abs(dx) + Math.abs(dy) > 12) moved = true;
                        params.x = startX + dx;
                        params.y = startY + dy;
                        try { wm.updateViewLayout(view, params); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        long held = System.currentTimeMillis() - downAt;
                        if (!moved && held >= 600) {
                            // 長押し: アプリを開く
                            Intent i = new Intent(OverlayService.this, MainActivity.class);
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        } else if (!moved) {
                            // タップ: 並びモードを循環 (横→縦→縦・細→横)
                            try {
                                SharedPreferences sp3 = getSharedPreferences("settings", MODE_PRIVATE);
                                int m = sp3.getInt("display_mode", sp3.getBoolean("vertical", false) ? 1 : 0);
                                int next = (m + 1) % 3;
                                sp3.edit().putInt("display_mode", next).apply();
                                String[] names = {"横向き", "縦向き", "縦向き・細"};
                                android.widget.Toast.makeText(OverlayService.this, names[next], android.widget.Toast.LENGTH_SHORT).show();
                                update();
                            } catch (Exception ignored) {}
                        } else {
                            // ドラッグ終了: 「端に吸い付ける」が ON なら左右どちらかの端へ、OFF ならその位置に置く。位置は記憶して次回も復元する
                            try {
                                SharedPreferences spe = getSharedPreferences("settings", MODE_PRIVATE);
                                if (spe.getBoolean("snap", false)) {
                                    int w = getResources().getDisplayMetrics().widthPixels;
                                    params.x = params.x + view.getWidth() / 2 < w / 2 ? 12 : w - view.getWidth() - 12;
                                    wm.updateViewLayout(view, params);
                                }
                                spe.edit().putInt("pos_x", params.x).putInt("pos_y", params.y).apply();
                            } catch (Exception ignored) {}
                        }
                        return true;
                }
                return false;
            }
        });
        wm.addView(view, params);
    }

    private void update() {
        if (view == null) return;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return; // 画面OFF時は更新しない
        Sampler.Sample s = sampler.sample(this);
        syncRecording();
        writeRecord(s);
        if (s.powerW != null) powerEma = powerEma < 0 ? s.powerW : powerEma * 0.6 + s.powerW * 0.4;
        int mode = 0; // 0=横(2行) 1=縦(1項目1行) 2=縦・細(ラベルの下に値)
        boolean showBatt = true, showSoc = true, showGpu = true, showSkin = true, showPower = true, showFreq = true, showHz = true;
        boolean showMem = false, showThermal = true, devAll = false, showLevel = false, showCpu = false;
        int memMode = 0;
        try {
            SharedPreferences sp2 = getSharedPreferences("settings", MODE_PRIVATE);
            mode = sp2.getInt("display_mode", sp2.getBoolean("vertical", false) ? 1 : 0);
            // SoC/GPU 分離前の th_chip_* があれば初期値として引き継ぐ
            thSocY = sp2.getInt("th_soc_y", sp2.getInt("th_chip_y", 70));
            thSocR = sp2.getInt("th_soc_r", sp2.getInt("th_chip_r", 80));
            thGpuY = sp2.getInt("th_gpu_y", sp2.getInt("th_chip_y", 70));
            thGpuR = sp2.getInt("th_gpu_r", sp2.getInt("th_chip_r", 80));
            thBattY = sp2.getInt("th_batt_y", 38);
            thBattR = sp2.getInt("th_batt_r", 43);
            thSkinY = sp2.getInt("th_skin_y", 38);
            thSkinR = sp2.getInt("th_skin_r", 43);
            showBatt = sp2.getBoolean("show_batt", true);
            showSoc = sp2.getBoolean("show_soc", true);
            showGpu = sp2.getBoolean("show_gpu", true);
            showSkin = sp2.getBoolean("show_skin", true);
            showPower = sp2.getBoolean("show_power", true);
            showFreq = sp2.getBoolean("show_freq", true);
            showHz = sp2.getBoolean("show_hz", true);
            showMem = sp2.getBoolean("show_mem", false);
            showThermal = sp2.getBoolean("show_thermal", true);
            showLevel = sp2.getBoolean("show_level", false);
            showCpu = sp2.getBoolean("show_cpu", false);
            devAll = sp2.getBoolean("dev_all_items", false);
            memMode = sp2.getInt("mem_mode", 0);
            frameAlpha = Math.max(0, Math.min(255, sp2.getInt("ov_frame_alpha", 255)));
            textAlpha = Math.max(0, Math.min(255, sp2.getInt("text_alpha", 255)));
            ovFrame = sp2.getInt("ov_frame", 0xFF4CC2FF);
            ovBg = sp2.getInt("ov_bg", 0xFF2C2C2C) & 0xFFFFFF;
            int rr = (ovBg >> 16) & 0xFF, gg = (ovBg >> 8) & 0xFF, bb = ovBg & 0xFF;
            baseText = (0.299 * rr + 0.587 * gg + 0.114 * bb) > 165 ? 0xFF212121 : Color.WHITE;
        } catch (Exception ignored) {}
        boolean fine = mode == 2;
        // 項目ごとのセグメント。色は項目別しきい値でその項目だけ変える。表示ON/OFFは設定のチェックに従う
        java.util.List<String> segText = new java.util.ArrayList<>();
        java.util.List<Integer> segColor = new java.util.ArrayList<>();
        if (showBatt) {
            if (fine) segText.add(s.battTempC != null ? String.format(Locale.US, "電池\n%.1f℃", s.battTempC) : "電池\n--℃");
            else segText.add(s.battTempC != null ? String.format(Locale.US, "電池%.1f℃", s.battTempC) : "--℃");
            segColor.add(s.battTempC == null ? baseText : colorFor(0, s.battTempC));
        }
        // 開発者モード (devAll) の時は値が取れない項目も "--" で出す。通常時は取れる項目だけ
        if (showSoc && (s.socTempC != null || devAll)) {
            segText.add(s.socTempC == null ? (fine ? "SoC\n--℃" : "SoC--℃")
                    : fine ? String.format(Locale.US, "SoC\n%.1f℃", s.socTempC) : String.format(Locale.US, "SoC%.1f℃", s.socTempC));
            segColor.add(s.socTempC == null ? baseText : colorFor(1, s.socTempC));
        }
        if (showGpu && (s.gpuTempC != null || devAll)) {
            segText.add(s.gpuTempC == null ? (fine ? "GPU\n--℃" : "GPU--℃")
                    : fine ? String.format(Locale.US, "GPU\n%.1f℃", s.gpuTempC) : String.format(Locale.US, "GPU%.1f℃", s.gpuTempC));
            segColor.add(s.gpuTempC == null ? baseText : colorFor(2, s.gpuTempC));
        }
        if (showSkin && (s.skinTempC != null || devAll)) {
            segText.add(s.skinTempC == null ? (fine ? "外装\n--℃" : "外装--℃")
                    : fine ? String.format(Locale.US, "外装\n%.1f℃", s.skinTempC) : String.format(Locale.US, "外装%.1f℃", s.skinTempC));
            segColor.add(s.skinTempC == null ? baseText : colorFor(3, s.skinTempC));
        }
        if (showThermal && (s.thermalStatus != null || devAll)) {
            if (s.thermalStatus == null) {
                segText.add(fine ? "熱\n--" : "熱 --");
                segColor.add(baseText);
            } else {
                String tn = THERMAL_NAMES[Math.max(0, Math.min(6, s.thermalStatus))];
                segText.add(fine ? "熱\n" + tn : "熱 " + tn);
                segColor.add(thermalColor(s.thermalStatus));
            }
        }
        int tempCount = segText.size();
        if (showPower && (s.powerW != null || devAll)) {
            if (s.powerW == null) {
                segText.add(fine ? "消費\n--W" : "消費--W");
            } else {
                String pv = String.format(Locale.US, powerEma < 10 ? "%.2fW" : "%.1fW", powerEma);
                segText.add(fine ? ((s.charging ? "充電\n" : "消費\n") + pv) : ((s.charging ? "充電" : "消費") + pv));
            }
            segColor.add(baseText);
        }
        if (showFreq && (s.perfFreqGhz != null || devAll)) {
            segText.add(s.perfFreqGhz == null ? (fine ? "CPU\n--G" : "CPU--G")
                    : fine ? String.format(Locale.US, "CPU\n%.2fG", s.perfFreqGhz) : String.format(Locale.US, "CPU%.2fG", s.perfFreqGhz));
            segColor.add(baseText);
        }
        if (showMem && (s.memPct != null || devAll)) {
            if (s.memPct == null) {
                segText.add(fine ? "メモリ\n--" : "メモリ--");
            } else if (memMode == 1 && s.memUsedMb != null) {
                String mv = String.format(Locale.US, "%.1fG", s.memUsedMb / 1024.0);
                segText.add(fine ? "メモリ\n" + mv : "メモリ" + mv);
            } else {
                segText.add(fine ? String.format(Locale.US, "メモリ\n%.0f%%", s.memPct) : String.format(Locale.US, "メモリ%.0f%%", s.memPct));
            }
            segColor.add(baseText);
        }
        if (showCpu && (s.cpuPercent != null || devAll)) {
            segText.add(s.cpuPercent == null ? (fine ? "使用率\n--%" : "使用率--%")
                    : fine ? String.format(Locale.US, "使用率\n%.0f%%", s.cpuPercent) : String.format(Locale.US, "使用率%.0f%%", s.cpuPercent));
            segColor.add(baseText);
        }
        if (showLevel && (s.battLevel != null || devAll)) {
            segText.add(s.battLevel == null ? (fine ? "残量\n--%" : "残量--%")
                    : fine ? String.format(Locale.US, "残量\n%d%%", s.battLevel) : String.format(Locale.US, "残量%d%%", s.battLevel));
            segColor.add(baseText);
        }
        // リフレッシュレートは一番下 (最後)。細モードでも "120Hz" の1行で出す
        if (showHz && (s.refreshHz != null || devAll)) {
            segText.add(s.refreshHz == null ? "--Hz" : String.format(Locale.US, "%.0fHz", s.refreshHz));
            segColor.add(baseText);
        }
        if (segText.isEmpty()) {
            segText.add("--");
            segColor.add(baseText);
        }
        // 横向きは「温度は1行目・残りは2行目」の固定分割をやめ、2行の横幅が
        // そろう位置で分ける (項目を減らした時に片行だけ間延びするのを防ぐ)。
        // 項目が2つ以下なら1行のまま。
        int splitAt = -1;
        if (mode == 0 && segText.size() >= 3) {
            int[] ws = new int[segText.size()];
            int total = 0;
            for (int i = 0; i < ws.length; i++) { ws[i] = segWidth(segText.get(i)); total += ws[i]; }
            int best = Integer.MAX_VALUE, acc = 0;
            for (int k = 1; k < segText.size(); k++) {
                acc += ws[k - 1];
                int diff = Math.abs(total - 2 * acc);
                if (diff < best) { best = diff; splitAt = k; }
            }
        }
        android.text.SpannableStringBuilder out = new android.text.SpannableStringBuilder();
        for (int i = 0; i < segText.size(); i++) {
            if (i > 0) {
                if (mode == 0) out.append(i == splitAt ? "\n" : " ");
                else out.append("\n");
            }
            int start = out.length();
            out.append(segText.get(i));
            // 文字の濃さ (text_alpha) は警告色も含め全項目の文字に一律でかける
            int sc = (textAlpha << 24) | (segColor.get(i) & 0xFFFFFF);
            out.setSpan(new android.text.style.ForegroundColorSpan(sc), start, out.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // 背景色・枠色 (設定変更を再起動なしで反映)。枠は常に指定色で固定し、サーマルの色変化は「熱」の文字側だけにする
        try {
            view.setTextColor((textAlpha << 24) | (baseText & 0xFFFFFF));
            if (bgDrawable != null) bgDrawable.setColor((bgAlpha() << 24) | ovBg);
            GradientDrawable bg = (GradientDrawable) view.getBackground();
            bg.setStroke(2, (frameAlpha << 24) | (ovFrame & 0xFFFFFF));
        } catch (Exception ignored) {}
        view.setText(out);
    }

    @Override public void onDestroy() {
        try { if (logWriter != null) { logWriter.flush(); logWriter.close(); } } catch (Exception ignored) {}
        logWriter = null;
        if (handler != null) handler.removeCallbacks(tick);
        handler = null;
        if (view != null && wm != null) {
            try { wm.removeView(view); } catch (Exception ignored) {}
        }
        view = null;
        super.onDestroy();
    }
}

package app.roze.thermaloverlay;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 温度モニター本体。下部タブバーの4タブ構成:
 * メイン (今の値+開始/停止) / 設定 (表示設定+一番下に許可) / グラフ (記録) / 診断。
 */
public class MainActivity extends Activity {
    private Sampler sampler;
    private Handler handler;
    private TextView liveView;

    private final List<View> tabViews = new ArrayList<>();
    private final List<Button> tabButtons = new ArrayList<>();
    private int currentTab = 0;

    // 記録タブ用
    private TextView logInfo;
    private TextView statsView;
    private TextView sessionLabel;
    private GraphView graphView;
    private int graphSessionOffset = 0;
    private java.io.File lastGraphFile;
    private LinearLayout settingsPanel;
    private LinearLayout recordsPanel;

    private java.util.List<GraphView.Series> selectedSeries() {
        return GraphSeries.selected(this);
    }

    private java.util.Map<Integer, float[]> manualRanges() {
        return GraphSeries.manualRanges(this);
    }
    private long deleteArmedAt = 0;

    // 診断タブ用
    private TextView diagView;
    private String lastDiag = "";

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                Sampler.Sample s = sampler.sample(MainActivity.this);
                StringBuilder t = new StringBuilder();
                t.append("バッテリー温度: ").append(s.battTempC == null ? "--" : String.format(Locale.US, "%.1f℃", s.battTempC)).append("\n");
                t.append("SoC温度: ").append(s.socTempC == null ? "取得不可" : String.format(Locale.US, "%.1f℃", s.socTempC)).append("\n");
                t.append("GPU温度: ").append(s.gpuTempC == null ? "取得不可" : String.format(Locale.US, "%.1f℃", s.gpuTempC)).append("\n");
                t.append("外装温度: ").append(s.skinTempC == null ? "取得不可" : String.format(Locale.US, "%.1f℃", s.skinTempC)).append("\n");
                String pLabel = s.charging ? "充電電力(電池へ)" : "消費電力(推定)";
                t.append(pLabel).append(": ").append(s.powerW == null ? "取得不可" : String.format(Locale.US, "%.2f W", s.powerW)).append("\n");
                t.append("給電状態: ").append(s.charging ? "充電中" : (s.battPlugged != null && s.battPlugged > 0 ? "接続中(充電停止/バイパスの可能性)" : "放電中")).append("\n");
                t.append("CPU周波数: ").append(s.perfFreqGhz == null ? "取得不可" : String.format(Locale.US, "性能 %.2f/%.2fGHz", s.perfFreqGhz, s.perfMaxGhz))
                 .append(s.effFreqGhz == null ? "" : String.format(Locale.US, " / 効率 %.2fGHz", s.effFreqGhz)).append("\n");
                t.append("リフレッシュレート: ").append(s.refreshHz == null ? "--" : String.format(Locale.US, "%.0f Hz", s.refreshHz)).append("\n");
                t.append("サーマル状態: ").append(s.thermalStatus == null ? "--" : s.thermalStatus.toString()).append("\n");
                t.append("バッテリー: ").append(s.battLevel == null ? "--" : s.battLevel + "%")
                 .append("  ").append(s.battVoltageMv == null ? "" : s.battVoltageMv + "mV").append("\n");
                t.append("メモリ: ").append(s.memText == null ? "--" : s.memText);
                if (s.memPct != null) t.append(String.format(Locale.US, " (%.0f%%)", s.memPct));
                liveView.setText(t.toString());
            } catch (Exception ignored) {}
            if (handler != null) {
                long iv = 1000L;
                try { iv = getSharedPreferences("settings", MODE_PRIVATE).getLong("interval_ms", 1000L); } catch (Exception ignored) {}
                handler.postDelayed(this, iv);
            }
        }
    };

    // ---------- 共通部品 ----------

    private TextView sectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF4CC2FF);
        tv.setTextSize(16);
        tv.setPadding(0, 32, 0, 4);
        return tv;
    }

    private TextView tabTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(20);
        return tv;
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFF2F2F2);
        tv.setTextSize(14);
        tv.setPadding(0, 16, 0, 0);
        return tv;
    }

    private Button makeButton(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(accent ? 0xFF06283D : 0xFF4CC2FF);
        b.setTextSize(14);
        b.setAllCaps(false);
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(accent ? 0xFF4CC2FF : 0xFF2C2C2C);
        d.setCornerRadius(10);
        if (!accent) d.setStroke(2, 0xFF4CC2FF);
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 8, 0, 8);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout newTabRoot(FrameLayout frame) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF202020);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 40, 40, 40);
        sv.addView(root);
        frame.addView(sv);
        tabViews.add(sv);
        return root;
    }

    private void setTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < tabViews.size(); i++) {
            tabViews.get(i).setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < tabButtons.size(); i++) {
            Button b = tabButtons.get(i);
            boolean sel = i == idx;
            b.setTextColor(sel ? 0xFF4CC2FF : 0xFF9AA4B2);
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(sel ? 0xFF333333 : 0xFF2C2C2C);
            b.setBackground(d);
        }
        if (idx == 2) refreshLogInfo();
    }

    // ---------- 画面構築 ----------

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sampler = new Sampler();
        final SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        main.setBackgroundColor(0xFF202020);
        main.setFitsSystemWindows(true);

        FrameLayout frame = new FrameLayout(this);
        frame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        main.addView(frame);

        buildHomeTab(newTabRoot(frame));
        settingsPanel = newTabRoot(frame);
        buildSettingsTab(settingsPanel, sp);
        recordsPanel = newTabRoot(frame);
        buildRecordsTab(recordsPanel, sp);
        buildCheckTab(newTabRoot(frame));

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(0xFF2C2C2C);
        String[] tabNames = {"メイン", "設定", "グラフ", "診断"};
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(tabNames[i]);
            b.setTextSize(14);
            b.setAllCaps(false);
            b.setLayoutParams(new LinearLayout.LayoutParams(0, 140, 1f));
            b.setOnClickListener(v -> setTab(idx));
            tabButtons.add(b);
            tabBar.addView(b);
        }
        main.addView(tabBar);

        setContentView(main);
        setTab(0);
        refreshLogInfo();
    }

    private void buildHomeTab(LinearLayout root) {
        TextView title = new TextView(this);
        title.setText("温度モニター");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        root.addView(title);

        TextView note = new TextView(this);
        note.setText("Shizuku・Rootなしで動くフローティング温度モニターです。取得できる項目だけを表示します。\n"
                + "オーバーレイはドラッグで移動でき、タップで並びが切り替わり、長押しでこの画面に戻ります。");
        note.setTextColor(0xFFBDBDBD);
        note.setTextSize(13);
        note.setPadding(0, 12, 0, 4);
        root.addView(note);

        liveView = new TextView(this);
        liveView.setTextColor(0xFFF2F2F2);
        liveView.setTextSize(15);
        liveView.setPadding(24, 24, 24, 24);
        android.graphics.drawable.GradientDrawable card = new android.graphics.drawable.GradientDrawable();
        card.setColor(0xFF2C2C2C);
        card.setCornerRadius(16);
        liveView.setBackground(card);
        root.addView(liveView);

        root.addView(sectionHeader("オーバーレイ"));

        Button start = makeButton("オーバーレイ開始", true);
        start.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "先にオーバーレイ許可が必要です (設定タブの一番下)", Toast.LENGTH_SHORT).show();
                return;
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
            Intent i = new Intent(this, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            Toast.makeText(this, "オーバーレイを開始しました", Toast.LENGTH_SHORT).show();
        });
        root.addView(start);

        Button stop = makeButton("オーバーレイ停止", false);
        stop.setOnClickListener(v -> stopService(new Intent(this, OverlayService.class)));
        root.addView(stop);

        TextView footer = new TextView(this);
        footer.setText("温度モニター v1.21.0\nインターネット権限なし / 広告なし / データ収集なし");
        footer.setTextColor(0xFF9AA4B2);
        footer.setTextSize(11);
        footer.setPadding(0, 32, 0, 0);
        root.addView(footer);
    }

    private void addThresholdSlider(LinearLayout root, SharedPreferences sp, String text, String key, int def) {
        TextView tv = new TextView(this);
        tv.setTextColor(0xFFBDBDBD);
        tv.setTextSize(13);
        tv.setPadding(0, 12, 0, 0);
        int cur = sp.getInt(key, def);
        tv.setText(text + ": " + cur + "℃");
        root.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setMax(100);
        sb.setProgress(cur);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                tv.setText(text + ": " + p + "℃");
                sp.edit().putInt(key, p).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(sb);
    }

    private String fmtScaleVal(int unit, float v) {
        switch (unit) {
            case 0: return String.format(java.util.Locale.US, "%.0f℃", v);
            case 1: return String.format(java.util.Locale.US, "%.0fW", v);
            case 2: return String.format(java.util.Locale.US, "%.1fGHz", v);
            case 3: return String.format(java.util.Locale.US, "%.0f%%", v);
            default: return String.format(java.util.Locale.US, "%.0f", v);
        }
    }

    /** 項目ごとの手動スケール編集 (開発者)。温度は 0-105℃、他も 0 から十分上まで選べる。 */
    private void buildScaleEditor(LinearLayout root, SharedPreferences sp) {
        for (int i = 0; i < GraphSeries.COLS.length; i++) {
            final int col = GraphSeries.COLS[i];
            final int unit = GraphSeries.UNITS[i];
            final String nm = GraphSeries.NAMES[i];
            final float step, sMax, defLo, defHi;
            switch (unit) {
                case 0: step = 1f; sMax = 200f; defLo = 20f; defHi = 100f; break;
                case 1: step = 1f; sMax = 100f; defLo = 0f; defHi = 15f; break;
                case 2: step = 0.1f; sMax = 6f; defLo = 0f; defHi = 4.5f; break;
                case 3: step = 1f; sMax = 100f; defLo = 0f; defHi = 100f; break;
                default: step = 1f; sMax = 6f; defLo = 0f; defHi = 6f;
            }
            final int steps = Math.round(sMax / step);
            CheckBox mcb = new CheckBox(this);
            mcb.setText(nm + " のスケールを手動にする");
            mcb.setTextColor(GraphSeries.COLORS[i]);
            mcb.setTextSize(13);
            mcb.setChecked(sp.getBoolean("gs_manual_" + col, false));
            mcb.setOnCheckedChangeListener((b, checked) -> sp.edit().putBoolean("gs_manual_" + col, checked).apply());
            root.addView(mcb);
            float curLo = sp.getFloat("gs_min_" + col, defLo);
            float curHi = sp.getFloat("gs_max_" + col, defHi);
            TextView loLab = label(nm + " 下限: " + fmtScaleVal(unit, curLo));
            root.addView(loLab);
            SeekBar loBar = new SeekBar(this);
            loBar.setMax(steps);
            loBar.setProgress(Math.max(0, Math.min(steps, Math.round(curLo / step))));
            loBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    float v = p * step;
                    loLab.setText(nm + " 下限: " + fmtScaleVal(unit, v));
                    sp.edit().putFloat("gs_min_" + col, v).apply();
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            root.addView(loBar);
            TextView hiLab = label(nm + " 上限: " + fmtScaleVal(unit, curHi));
            root.addView(hiLab);
            SeekBar hiBar = new SeekBar(this);
            hiBar.setMax(steps);
            hiBar.setProgress(Math.max(0, Math.min(steps, Math.round(curHi / step))));
            hiBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    float v = p * step;
                    hiLab.setText(nm + " 上限: " + fmtScaleVal(unit, v));
                    sp.edit().putFloat("gs_max_" + col, v).apply();
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            root.addView(hiBar);
        }
    }

    private void addColorRadio(LinearLayout root, SharedPreferences sp, String labelText, String key, int[] colors, String[] names, int def) {
        root.addView(label(labelText));
        int cur = sp.getInt(key, def);
        float density = getResources().getDisplayMetrics().density;

        // 「その他」用カスタム色パネル: プレビュー + R/G/B スライダー (0-255)。選んだ時だけ出す
        LinearLayout customBox = new LinearLayout(this);
        customBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout prevRow = new LinearLayout(this);
        prevRow.setOrientation(LinearLayout.HORIZONTAL);
        View swatch = new View(this);
        int sw = (int) (28 * density);
        swatch.setLayoutParams(new LinearLayout.LayoutParams(sw, sw));
        prevRow.addView(swatch);
        TextView codeText = new TextView(this);
        codeText.setTextColor(0xFFF2F2F2);
        codeText.setTextSize(13);
        codeText.setPadding(16, 0, 0, 0);
        prevRow.addView(codeText);
        customBox.addView(prevRow);

        String[] chNames = {"R", "G", "B"};
        int[] chColors = {0xFFFF5252, 0xFF69F0AE, 0xFF4DA3FF};
        SeekBar[] bars = new SeekBar[3];
        TextView[] vals = new TextView[3];
        RadioButton[] otherRb = new RadioButton[1];
        Runnable refreshCustom = () -> {
            int c = 0xFF000000 | (bars[0].getProgress() << 16) | (bars[1].getProgress() << 8) | bars[2].getProgress();
            android.graphics.drawable.GradientDrawable sd = new android.graphics.drawable.GradientDrawable();
            sd.setColor(c);
            sd.setCornerRadius(6 * density);
            sd.setStroke(1, 0xFF888888);
            swatch.setBackground(sd);
            codeText.setText(String.format(Locale.US, "#%06X (R%d G%d B%d)", c & 0xFFFFFF,
                    bars[0].getProgress(), bars[1].getProgress(), bars[2].getProgress()));
            // 「その他」の〇自体を今のカスタム色で染める
            if (otherRb[0] != null) otherRb[0].setButtonTintList(android.content.res.ColorStateList.valueOf(c));
        };
        for (int ch = 0; ch < 3; ch++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView lab = new TextView(this);
            lab.setText(chNames[ch]);
            lab.setTextColor(chColors[ch]);
            lab.setTextSize(13);
            lab.setLayoutParams(new LinearLayout.LayoutParams((int) (28 * density), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(lab);
            SeekBar bar = new SeekBar(this);
            bar.setMax(255);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(chColors[ch]));
            bar.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bars[ch] = bar;
            row.addView(bar);
            TextView val = new TextView(this);
            val.setTextColor(0xFFF2F2F2);
            val.setTextSize(13);
            val.setLayoutParams(new LinearLayout.LayoutParams((int) (40 * density), ViewGroup.LayoutParams.WRAP_CONTENT));
            vals[ch] = val;
            row.addView(val);
            customBox.addView(row);
        }
        // スライダー初期値 = 現在の色。「その他」を選んだ時に今の色から調整を始められる
        bars[0].setProgress((cur >> 16) & 0xFF);
        bars[1].setProgress((cur >> 8) & 0xFF);
        bars[2].setProgress(cur & 0xFF);
        for (int ch = 0; ch < 3; ch++) {
            final int idx = ch;
            bars[ch].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                    vals[idx].setText(String.valueOf(p));
                    int c = 0xFF000000 | (bars[0].getProgress() << 16) | (bars[1].getProgress() << 8) | bars[2].getProgress();
                    // 適用ボタンなし: 動かした瞬間に保存され、フローティングにも即反映される
                    sp.edit().putInt(key, c).putInt(key + "_custom", c).apply();
                    refreshCustom.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {}
            });
            vals[ch].setText(String.valueOf(bars[ch].getProgress()));
        }

        RadioGroup g = new RadioGroup(this);
        g.setOrientation(LinearLayout.HORIZONTAL);
        int sel = colors.length; // 現在値がプリセットに無ければ「その他」
        for (int i = 0; i < colors.length; i++) if (colors[i] == cur) { sel = i; break; }
        int[] ids = new int[names.length + 1];
        for (int i = 0; i <= names.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(i < names.length ? names[i] : "その他");
            rb.setTextColor(0xFFF2F2F2);
            rb.setTextSize(13);
            ids[i] = View.generateViewId();
            rb.setId(ids[i]);
            if (i == names.length) otherRb[0] = rb;
            g.addView(rb);
        }
        customBox.setVisibility(sel == colors.length ? View.VISIBLE : View.GONE);
        g.check(ids[sel]);
        root.addView(g);
        root.addView(customBox);
        refreshCustom.run();

        g.setOnCheckedChangeListener((grp, checkedId) -> {
            int idx = -1;
            for (int i = 0; i < ids.length; i++) if (ids[i] == checkedId) { idx = i; break; }
            if (idx >= 0 && idx < colors.length) {
                int pc = colors[idx];
                sp.edit().putInt(key, pc).apply();
                customBox.setVisibility(View.GONE);
                // スライダーを今の色に同期しておく (次に「その他」を開いた時にこの色から始まる)
                bars[0].setProgress((pc >> 16) & 0xFF);
                bars[1].setProgress((pc >> 8) & 0xFF);
                bars[2].setProgress(pc & 0xFF);
            } else {
                customBox.setVisibility(View.VISIBLE);
                int c = 0xFF000000 | (bars[0].getProgress() << 16) | (bars[1].getProgress() << 8) | bars[2].getProgress();
                sp.edit().putInt(key, c).putInt(key + "_custom", c).apply();
            }
        });
    }

    private void buildSettingsTab(LinearLayout root, SharedPreferences sp) {
        root.addView(tabTitle("設定"));

        root.addView(sectionHeader("項目"));
        String[][] showItems = {
                {"show_batt", "電池温度"}, {"show_soc", "SoC温度"}, {"show_gpu", "GPU温度"},
                {"show_skin", "外装温度"}, {"show_thermal", "サーマル状態"}, {"show_power", "電力"},
                {"show_freq", "CPU周波数"}, {"show_cpu", "CPU使用率"}, {"show_mem", "メモリ使用量"},
                {"show_level", "電池残量"},
                {"show_hz", "リフレッシュレート"}};
        // この端末で値が取れる項目だけチェックを出す (開発者モードでは全部出す)
        Sampler.Caps caps = Sampler.capabilities(this);
        boolean devAllItems = sp.getBoolean("dev_all_items", false);
        boolean[] sup = {caps.batt, caps.soc, caps.gpu, caps.skin, caps.thermal, caps.power, caps.freq, caps.cpu, caps.mem, caps.level, caps.hz};
        int colW = (int) (64 * getResources().getDisplayMetrics().density);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView headName = new TextView(this);
        headName.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headRow.addView(headName);
        for (String hn : new String[]{"表示", "記録"}) {
            TextView htv = new TextView(this);
            htv.setText(hn);
            htv.setTextColor(0xFF9AA4B2);
            htv.setTextSize(12);
            htv.setLayoutParams(new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));
            headRow.addView(htv);
        }
        root.addView(headRow);
        for (int ii = 0; ii < showItems.length; ii++) {
            if (!devAllItems && !sup[ii]) continue;
            String[] it = showItems[ii];
            String suffix = it[0].substring(5); // show_xxx → xxx (記録キーは rec_xxx)
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView nm = new TextView(this);
            nm.setText(it[1]);
            nm.setTextColor(0xFFF2F2F2);
            nm.setTextSize(14);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(nm);
            CheckBox disp = new CheckBox(this);
            boolean defDisp = !("show_mem".equals(it[0]) || "show_cpu".equals(it[0]) || "show_level".equals(it[0]));
            disp.setChecked(sp.getBoolean(it[0], defDisp));
            disp.setLayoutParams(new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));
            final String dKey = it[0];
            disp.setOnCheckedChangeListener((b, checked) -> sp.edit().putBoolean(dKey, checked).apply());
            row.addView(disp);
            CheckBox rec = new CheckBox(this);
            // 記録の既定は対応状況に合わせる (非対応の項目は既定 OFF、対応は ON)
            rec.setChecked(sp.getBoolean("rec_" + suffix, sup[ii]));
            rec.setLayoutParams(new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));
            final String rKey = "rec_" + suffix;
            rec.setOnCheckedChangeListener((b, checked) -> sp.edit().putBoolean(rKey, checked).apply());
            row.addView(rec);
            root.addView(row);
        }

        root.addView(label("メモリの表示"));
        RadioGroup memGroup = new RadioGroup(this);
        memGroup.setOrientation(LinearLayout.HORIZONTAL);
        String[] memNames = {"使用率 (%)", "実用量 (GB)"};
        int curMemMode = sp.getInt("mem_mode", 0);
        // 注意: ラジオボタンの ID は必ず一意にすること。小さい連番を全グループで使い回すと、
        // 画面回転などで Activity が再生成された時に Android の状態復元が ID 単位で混ざり、
        // 他グループの選択が書き込まれて設定が巻き戻る (v1.18 までの不具合)。
        int[] memIds = new int[memNames.length];
        for (int i = 0; i < memNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(memNames[i]);
            rb.setTextColor(0xFFF2F2F2);
            rb.setTextSize(13);
            memIds[i] = View.generateViewId();
            rb.setId(memIds[i]);
            memGroup.addView(rb);
            if (i == curMemMode) memGroup.check(memIds[i]);
        }
        memGroup.setOnCheckedChangeListener((g, checkedId) -> {
            for (int i = 0; i < memIds.length; i++) {
                if (memIds[i] == checkedId) { sp.edit().putInt("mem_mode", i).apply(); break; }
            }
        });
        root.addView(memGroup);

        root.addView(label("並び"));
        RadioGroup modeGroup = new RadioGroup(this);
        String[] modeNames = {"横向き (2行)", "縦向き (1項目1行)", "縦向き・細 (ラベルの下に値)"};
        int curMode = sp.getInt("display_mode", sp.getBoolean("vertical", false) ? 1 : 0);
        int[] modeIds = new int[modeNames.length];
        for (int i = 0; i < modeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(modeNames[i]);
            rb.setTextColor(0xFFF2F2F2);
            rb.setTextSize(14);
            modeIds[i] = View.generateViewId();
            rb.setId(modeIds[i]);
            modeGroup.addView(rb);
            if (i == curMode) modeGroup.check(modeIds[i]);
        }
        modeGroup.setOnCheckedChangeListener((g, checkedId) -> {
            for (int i = 0; i < modeIds.length; i++) {
                if (modeIds[i] == checkedId) { sp.edit().putInt("display_mode", i).apply(); break; }
            }
        });
        root.addView(modeGroup);

        CheckBox snapBox = new CheckBox(this);
        snapBox.setText("ドラッグで端に吸い付ける");
        snapBox.setTextColor(0xFFF2F2F2);
        snapBox.setTextSize(14);
        snapBox.setChecked(sp.getBoolean("snap", false));
        snapBox.setOnCheckedChangeListener((b, checked) -> sp.edit().putBoolean("snap", checked).apply());
        root.addView(snapBox);

        root.addView(label("更新間隔 (長いほど低負荷)"));
        RadioGroup intGroup = new RadioGroup(this);
        intGroup.setOrientation(LinearLayout.HORIZONTAL);
        long[] intVals = {500L, 1000L, 2000L, 5000L, 10000L};
        String[] intNames = {"0.5秒", "1秒", "2秒", "5秒", "10秒"};
        long curInt = sp.getLong("interval_ms", 1000L);
        int[] intIds = new int[intNames.length];
        for (int i = 0; i < intNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(intNames[i]);
            rb.setTextColor(0xFFF2F2F2);
            rb.setTextSize(13);
            intIds[i] = View.generateViewId();
            rb.setId(intIds[i]);
            intGroup.addView(rb);
            if (intVals[i] == curInt) intGroup.check(intIds[i]);
        }
        intGroup.setOnCheckedChangeListener((g, checkedId) -> {
            for (int i = 0; i < intIds.length; i++) {
                if (intIds[i] == checkedId) { sp.edit().putLong("interval_ms", intVals[i]).apply(); break; }
            }
        });
        root.addView(intGroup);

        root.addView(sectionHeader("色が変わる温度"));
        // SoC/GPU 分離前の th_chip_* があればスライダー初期値として引き継ぐ
        addThresholdSlider(root, sp, "SoC 黄色", "th_soc_y", sp.getInt("th_chip_y", 70));
        addThresholdSlider(root, sp, "SoC 赤色", "th_soc_r", sp.getInt("th_chip_r", 80));
        addThresholdSlider(root, sp, "GPU 黄色", "th_gpu_y", sp.getInt("th_chip_y", 70));
        addThresholdSlider(root, sp, "GPU 赤色", "th_gpu_r", sp.getInt("th_chip_r", 80));
        addThresholdSlider(root, sp, "電池 黄色", "th_batt_y", 38);
        addThresholdSlider(root, sp, "電池 赤色", "th_batt_r", 43);
        addThresholdSlider(root, sp, "外装 黄色", "th_skin_y", 38);
        addThresholdSlider(root, sp, "外装 赤色", "th_skin_r", 43);

        root.addView(sectionHeader("フローティングの色"));
        int curPct = Math.round(sp.getInt("bg_alpha", 204) * 100f / 255f);
        TextView alphaLabel = label("背景の濃さ: " + curPct + "%");
        root.addView(alphaLabel);
        SeekBar alphaBar = new SeekBar(this);
        alphaBar.setMax(100);
        alphaBar.setProgress(curPct);
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                alphaLabel.setText("背景の濃さ: " + p + "%");
                sp.edit().putInt("bg_alpha", Math.round(p * 255f / 100f)).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        root.addView(alphaBar);
        int curFramePct = Math.round(sp.getInt("ov_frame_alpha", 255) * 100f / 255f);
        TextView frameAlphaLabel = label("枠の透明度: " + curFramePct + "%");
        root.addView(frameAlphaLabel);
        SeekBar frameAlphaBar = new SeekBar(this);
        frameAlphaBar.setMax(100);
        frameAlphaBar.setProgress(curFramePct);
        frameAlphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                frameAlphaLabel.setText("枠の透明度: " + p + "%");
                sp.edit().putInt("ov_frame_alpha", Math.round(p * 255f / 100f)).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        root.addView(frameAlphaBar);
        int curTextPct = Math.round(sp.getInt("text_alpha", 255) * 100f / 255f);
        TextView textAlphaLabel = label("文字の濃さ: " + curTextPct + "%");
        root.addView(textAlphaLabel);
        SeekBar textAlphaBar = new SeekBar(this);
        textAlphaBar.setMax(100);
        textAlphaBar.setProgress(curTextPct);
        textAlphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                textAlphaLabel.setText("文字の濃さ: " + p + "%");
                sp.edit().putInt("text_alpha", Math.round(p * 255f / 100f)).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        root.addView(textAlphaBar);
        addColorRadio(root, sp, "枠の色", "ov_frame",
                new int[]{0xFF4CC2FF, 0xFF69F0AE, 0xFFFFB74D, 0xFFF48FB1, 0xFFB39DDB, 0xFFFFFFFF},
                new String[]{"青", "緑", "橙", "桃", "紫", "白"}, 0xFF4CC2FF);
        addColorRadio(root, sp, "背景の色", "ov_bg",
                new int[]{0xFF2C2C2C, 0xFF000000, 0xFF0D2137, 0xFF0E2A1E, 0xFF1E1033, 0xFFFFFFFF},
                new String[]{"グレー", "黒", "紺", "深緑", "深紫", "白"}, 0xFF2C2C2C);

        if (devAllItems) {
            root.addView(sectionHeader("グラフのスケール (開発者)"));
            TextView scaleNote = new TextView(this);
            scaleNote.setText("既定は自動 (表示データの範囲に余白を付けて合わせる)。気に入らない項目だけ手動で下限・上限を指定できます。");
            scaleNote.setTextColor(0xFF9AA4B2);
            scaleNote.setTextSize(11);
            root.addView(scaleNote);
            buildScaleEditor(root, sp);
        }

        // オーバーレイ許可は設定タブの一番下 (ユーザー指定)
        root.addView(sectionHeader("許可"));
        Button perm = makeButton("オーバーレイ許可を開く", false);
        perm.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) { Toast.makeText(this, "許可画面を開けませんでした", Toast.LENGTH_SHORT).show(); }
        });
        root.addView(perm);

        CheckBox devBox = new CheckBox(this);
        devBox.setText("開発者モード (値が取れない項目も全て表示する)");
        devBox.setTextColor(0xFFF2F2F2);
        devBox.setTextSize(14);
        devBox.setChecked(sp.getBoolean("dev_all_items", false));
        devBox.setOnCheckedChangeListener((b, checked) -> {
            sp.edit().putBoolean("dev_all_items", checked).apply();
            // 項目の出し分けをやり直すため、設定とグラフのパネルを作り直す
            if (settingsPanel != null) { settingsPanel.removeAllViews(); buildSettingsTab(settingsPanel, sp); }
            if (recordsPanel != null) { recordsPanel.removeAllViews(); buildRecordsTab(recordsPanel, sp); refreshLogInfo(); }
            Toast.makeText(this, checked ? "開発者モード ON: 全項目を表示します" : "開発者モード OFF: 対応項目だけ表示します", Toast.LENGTH_SHORT).show();
        });
        root.addView(devBox);
        TextView devNote = new TextView(this);
        devNote.setText("ONにすると、この端末で値が取れない項目のチェックも出し、フローティングでは -- で表示します。動作確認・開発用です。");
        devNote.setTextColor(0xFF9AA4B2);
        devNote.setTextSize(11);
        root.addView(devNote);
    }

    // ---------- グラフ (記録) タブ ----------

    private void buildRecordsTab(LinearLayout root, SharedPreferences sp) {
        root.addView(tabTitle("記録とグラフ"));

        CheckBox recordBox = new CheckBox(this);
        recordBox.setText("オーバーレイ表示中は記録する");
        recordBox.setTextColor(0xFFF2F2F2);
        recordBox.setTextSize(14);
        recordBox.setChecked(sp.getBoolean("record", true));
        recordBox.setOnCheckedChangeListener((b, checked) -> sp.edit().putBoolean("record", checked).apply());
        root.addView(recordBox);

        logInfo = new TextView(this);
        logInfo.setTextColor(0xFFBDBDBD);
        logInfo.setTextSize(12);
        logInfo.setPadding(0, 8, 0, 8);
        root.addView(logInfo);

        Button importBtn = makeButton("記録を取り込む (CSV/JSON)", true);
        importBtn.setOnClickListener(v -> launchImport());
        root.addView(importBtn);

        root.addView(label("グラフに表示する項目"));
        LinearLayout seriesRow1 = new LinearLayout(this);
        seriesRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout seriesRow2 = new LinearLayout(this);
        seriesRow2.setOrientation(LinearLayout.HORIZONTAL);
        Sampler.Caps graphCaps = Sampler.capabilities(this);
        boolean graphDevAll = sp.getBoolean("dev_all_items", false);
        for (int i = 0; i < GraphSeries.COLS.length; i++) {
            final int col = GraphSeries.COLS[i];
            if (!graphDevAll && !GraphSeries.colSupported(col, graphCaps)) continue;
            CheckBox cb = new CheckBox(this);
            cb.setText(GraphSeries.NAMES[i]);
            cb.setTextColor(GraphSeries.COLORS[i]);
            cb.setTextSize(13);
            cb.setChecked(sp.getBoolean("gs_" + col, GraphSeries.defChecked(col)));
            cb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            cb.setOnCheckedChangeListener((b, checked) -> {
                sp.edit().putBoolean("gs_" + col, checked).apply();
                if (graphView != null && graphView.getVisibility() == View.VISIBLE) loadGraph();
            });
            if (i < 5) seriesRow1.addView(cb); else seriesRow2.addView(cb);
        }
        root.addView(seriesRow1);
        root.addView(seriesRow2);

        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prevSession = makeButton("◀ 前の記録", false);
        Button nextSession = makeButton("次の記録 ▶", false);
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        prevSession.setLayoutParams(navLp);
        nextSession.setLayoutParams(navLp);
        prevSession.setOnClickListener(v -> {
            int total = RecordLog.listFiles(this).size();
            if (graphSessionOffset < total - 1) {
                graphSessionOffset++;
                showGraph();
            } else {
                Toast.makeText(this, "これより前の記録はありません", Toast.LENGTH_SHORT).show();
            }
        });
        nextSession.setOnClickListener(v -> {
            if (graphSessionOffset > 0) {
                graphSessionOffset--;
                showGraph();
            } else {
                Toast.makeText(this, "最新の記録です", Toast.LENGTH_SHORT).show();
            }
        });
        navRow.addView(prevSession);
        navRow.addView(nextSession);
        root.addView(navRow);

        sessionLabel = new TextView(this);
        sessionLabel.setTextColor(0xFFBDBDBD);
        sessionLabel.setTextSize(12);
        sessionLabel.setPadding(0, 4, 0, 4);
        root.addView(sessionLabel);

        graphView = new GraphView(this);
        graphView.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 460));
        graphView.setVisibility(View.GONE);
        graphView.setOnClickListener(v -> {
            if (lastGraphFile != null) {
                Intent gi = new Intent(this, GraphFullActivity.class);
                gi.putExtra("path", lastGraphFile.getAbsolutePath());
                gi.putExtra("label", sessionLabel != null ? sessionLabel.getText().toString() : "");
                startActivity(gi);
            }
        });
        root.addView(graphView);
        TextView graphHint = new TextView(this);
        graphHint.setText("グラフをタップすると全画面で開きます");
        graphHint.setTextColor(0xFF9AA4B2);
        graphHint.setTextSize(11);
        root.addView(graphHint);

        statsView = new TextView(this);
        statsView.setTextColor(0xFFBDBDBD);
        statsView.setTextSize(12);
        statsView.setPadding(0, 8, 0, 8);
        statsView.setVisibility(View.GONE);
        root.addView(statsView);

        Button graphToggle = makeButton("グラフを表示", false);
        graphToggle.setOnClickListener(v -> {
            boolean show = graphView.getVisibility() != View.VISIBLE;
            graphView.setVisibility(show ? View.VISIBLE : View.GONE);
            statsView.setVisibility(show ? View.VISIBLE : View.GONE);
            graphToggle.setText(show ? "グラフを隠す" : "グラフを表示");
            if (show) loadGraph();
        });
        root.addView(graphToggle);

        Button exportCsv = makeButton("記録をCSVで書き出し (全セッション)", false);
        exportCsv.setOnClickListener(v -> launchExport(false));
        root.addView(exportCsv);

        Button exportJson = makeButton("記録をJSONで書き出し (全セッション)", false);
        exportJson.setOnClickListener(v -> launchExport(true));
        root.addView(exportJson);

        Button deleteLogs = makeButton("記録をすべて削除", false);
        deleteLogs.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - deleteArmedAt < 3000) {
                RecordLog.deleteAll(this);
                deleteArmedAt = 0;
                deleteLogs.setText("記録をすべて削除");
                Toast.makeText(this, "記録を削除しました", Toast.LENGTH_SHORT).show();
                refreshLogInfo();
                if (graphView.getVisibility() == View.VISIBLE) loadGraph();
            } else {
                deleteArmedAt = now;
                deleteLogs.setText("もう一度押すと本当に削除します");
            }
        });
        root.addView(deleteLogs);
    }

    private void refreshLogInfo() {
        if (logInfo == null) return;
        try {
            java.util.List<java.io.File> fs = RecordLog.listFiles(this);
            long bytes = RecordLog.totalBytes(this);
            String latest = fs.isEmpty() ? "なし" : fs.get(fs.size() - 1).getName();
            int latestCount = fs.isEmpty() ? 0 : RecordLog.readFile(fs.get(fs.size() - 1)).size();
            logInfo.setText(String.format(Locale.US, "セッション %d件 / 合計 %.1f KB\n最新: %s (%d件)", fs.size(), bytes / 1024.0, latest, latestCount));
        } catch (Exception ignored) {}
    }

    private void showGraph() {
        if (graphView.getVisibility() != View.VISIBLE) {
            graphView.setVisibility(View.VISIBLE);
            statsView.setVisibility(View.VISIBLE);
        }
        loadGraph();
    }

    /** 単発の飛び値を表示用に均す。記録ファイル自体は書き換えない。 */
    private static java.util.List<double[]> cleanSpikes(java.util.List<double[]> rows) {
        return RecordLog.cleanSpikes(rows);
    }

    private void loadGraph() {
        java.util.List<java.io.File> fs = RecordLog.listFiles(this);
        if (fs.isEmpty()) {
            lastGraphFile = null;
            graphView.setData(null, selectedSeries(), manualRanges());
            statsView.setText("記録がまだありません");
            if (sessionLabel != null) sessionLabel.setText("");
            return;
        }
        if (graphSessionOffset > fs.size() - 1) graphSessionOffset = fs.size() - 1;
        if (graphSessionOffset < 0) graphSessionOffset = 0;
        java.io.File target = fs.get(fs.size() - 1 - graphSessionOffset);
        lastGraphFile = target;
        if (sessionLabel != null) {
            sessionLabel.setText(String.format(Locale.US, "表示中: %s (%d件中 %d番目、新しい順)", target.getName(), fs.size(), graphSessionOffset + 1));
        }
        java.util.List<double[]> rows = cleanSpikes(RecordLog.readFile(target));
        graphView.setData(rows, selectedSeries(), manualRanges());
        double maxBatt = Double.NaN, maxSoc = Double.NaN, sumP = 0; int nP = 0;
        for (double[] r : rows) {
            if (!Double.isNaN(r[1])) maxBatt = Double.isNaN(maxBatt) ? r[1] : Math.max(maxBatt, r[1]);
            if (!Double.isNaN(r[2])) maxSoc = Double.isNaN(maxSoc) ? r[2] : Math.max(maxSoc, r[2]);
            if (!Double.isNaN(r[5])) { sumP += r[5]; nP++; }
        }
        double durMin = rows.size() >= 2 ? (rows.get(rows.size() - 1)[0] - rows.get(0)[0]) / 60000.0 : 0;
        statsView.setText(String.format(Locale.US, "%s / %d件 / %.0f分\n最大 電池 %s℃ SoC %s℃ / 平均電力 %sW",
                target.getName(), rows.size(), durMin,
                Double.isNaN(maxBatt) ? "--" : String.format(Locale.US, "%.1f", maxBatt),
                Double.isNaN(maxSoc) ? "--" : String.format(Locale.US, "%.1f", maxSoc),
                nP == 0 ? "--" : String.format(Locale.US, "%.2f", sumP / nP)));
    }

    private void launchExport(boolean json) {
        if (RecordLog.listFiles(this).isEmpty()) {
            Toast.makeText(this, "記録がまだありません", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(json ? "application/json" : "text/csv");
        String name = "thermal_log_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date()) + (json ? ".json" : ".csv");
        i.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, json ? 42 : 41);
    }

    private void launchImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/csv", "text/comma-separated-values", "application/json", "text/plain"});
        startActivityForResult(i, 43);
    }

    private static java.util.List<double[]> parseJsonText(String text) throws Exception {
        org.json.JSONArray arr = new org.json.JSONArray(text);
        String[] keys = {"t", "batt", "soc", "gpu", "skin", "power", "charging", "level", "perf", "hz", "mem", "mem_mb", "thermal"};
        java.util.List<double[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.getJSONObject(i);
            double[] r = new double[RecordLog.COLS];
            java.util.Arrays.fill(r, Double.NaN);
            for (int k = 0; k < keys.length; k++) r[k] = o.optDouble(keys[k], Double.NaN);
            if (!Double.isNaN(r[0])) out.add(r);
        }
        out.sort((a, b) -> Double.compare(a[0], b[0]));
        return out;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == 41 || requestCode == 42) {
            final boolean json = requestCode == 42;
            new Thread(() -> {
                try {
                    java.util.List<double[]> rows = RecordLog.readAll(MainActivity.this);
                    String out = json ? RecordLog.toJson(rows) : RecordLog.toCsv(rows);
                    java.io.OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os == null) throw new Exception("openOutputStream null");
                    os.write(out.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    os.close();
                    runOnUiThread(() -> Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show());
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(this, "書き出しに失敗しました", Toast.LENGTH_SHORT).show());
                }
            }).start();
        } else if (requestCode == 43) {
            new Thread(() -> {
                try {
                    java.io.InputStream is = getContentResolver().openInputStream(uri);
                    if (is == null) throw new Exception("openInputStream null");
                    java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = is.read(chunk)) > 0) buf.write(chunk, 0, n);
                    is.close();
                    String text = new String(buf.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    java.util.List<double[]> rows = text.trim().startsWith("[") ? parseJsonText(text) : RecordLog.parseCsvText(text);
                    if (rows.isEmpty()) throw new Exception("no rows");
                    java.io.File saved = RecordLog.writeSession(MainActivity.this, rows);
                    runOnUiThread(() -> {
                        Toast.makeText(this, String.format(Locale.US, "取り込みました (%d件)", rows.size()), Toast.LENGTH_SHORT).show();
                        refreshLogInfo();
                        java.util.List<java.io.File> fs = RecordLog.listFiles(this);
                        int idx = fs.indexOf(saved);
                        if (idx >= 0) graphSessionOffset = fs.size() - 1 - idx;
                        showGraph();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(this, "取り込めませんでした (形式が違うようです)", Toast.LENGTH_SHORT).show());
                }
            }).start();
        }
    }

    // ---------- 診断タブ ----------

    private interface Progress { void show(String text); }

    private void buildCheckTab(LinearLayout root) {
        root.addView(tabTitle("診断とチェック"));

        TextView note = new TextView(this);
        note.setText("バイパス給電チェックは、ケーブルを挿したまま負荷をかけた状態で実行してください。");
        note.setTextColor(0xFFBDBDBD);
        note.setTextSize(13);
        note.setPadding(0, 12, 0, 4);
        root.addView(note);

        Button bypass = makeButton("バイパス給電チェック (60秒)", true);
        root.addView(bypass);

        TextView bypassView = new TextView(this);
        bypassView.setTextColor(0xFFF2F2F2);
        bypassView.setTextSize(13);
        bypassView.setPadding(0, 8, 0, 8);
        root.addView(bypassView);

        bypass.setOnClickListener(v -> {
            bypass.setEnabled(false);
            bypassView.setText("チェック中… ケーブルを挿したまま、ゲーム等を動かし続けてください");
            new Thread(() -> {
                String result;
                try { result = runBypassCheck(txt -> runOnUiThread(() -> bypassView.setText(txt))); }
                catch (Exception e) { result = "チェックエラー: " + e; }
                final String out = result;
                runOnUiThread(() -> { bypassView.setText(out); bypass.setEnabled(true); });
            }).start();
        });

        root.addView(sectionHeader("診断"));

        Button diag = makeButton("診断を実行 (数秒かかります)", false);
        root.addView(diag);

        Button copy = makeButton("診断結果をコピー", false);
        copy.setOnClickListener(v -> {
            if (lastDiag.isEmpty()) { Toast.makeText(this, "先に診断を実行してください", Toast.LENGTH_SHORT).show(); return; }
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("thermal-diag", lastDiag));
            Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show();
        });
        root.addView(copy);

        Button share = makeButton("診断結果を共有", false);
        share.setOnClickListener(v -> {
            if (lastDiag.isEmpty()) { Toast.makeText(this, "先に診断を実行してください", Toast.LENGTH_SHORT).show(); return; }
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, lastDiag);
            startActivity(Intent.createChooser(i, "診断結果を共有"));
        });
        root.addView(share);

        diagView = new TextView(this);
        diagView.setTextColor(0xFFBDBDBD);
        diagView.setTextSize(11);
        diagView.setPadding(0, 16, 0, 0);
        root.addView(diagView);

        diag.setOnClickListener(v -> {
            diagView.setText("診断中…");
            new Thread(() -> {
                String tmp;
                try { tmp = Sampler.runDiagnostics(MainActivity.this); }
                catch (Exception e) { tmp = "診断エラー: " + e; }
                final String out = tmp;
                lastDiag = out;
                runOnUiThread(() -> diagView.setText(out));
            }).start();
        });
    }

    private String runBypassCheck(Progress progress) throws Exception {
        Sampler smp = new Sampler();
        Sampler.Sample first = smp.sample(this);
        if (first.battPlugged == null || first.battPlugged == 0) {
            return "判定できません: ケーブルが接続されていません。挿してから実行してください。";
        }
        long cc0 = Sampler.chargeCounter(this);
        Integer lv0 = first.battLevel;
        double sumAbsI = 0; int n = 0;
        boolean unplugged = false;
        final int secs = 60;
        for (int i = 0; i < secs / 2; i++) {
            Thread.sleep(2000);
            Sampler.Sample s = smp.sample(this);
            if (s.battPlugged == null || s.battPlugged == 0) unplugged = true;
            if (s.currentMa != null) { sumAbsI += Math.abs(s.currentMa); n++; }
            final int remain = secs - (i + 1) * 2;
            progress.show("チェック中… 残り " + remain + "秒 (ケーブルを挿したまま負荷をかけ続けてください)");
        }
        Sampler.Sample last = smp.sample(this);
        long cc1 = Sampler.chargeCounter(this);
        double avgAbsI = n > 0 ? sumAbsI / n : -1;
        StringBuilder r = new StringBuilder();
        r.append("== バイパス給電チェック結果 ==\n");
        r.append("平均電池電流: ").append(avgAbsI < 0 ? "--" : String.format(Locale.US, "%.0f mA", avgAbsI)).append("\n");
        if (cc0 != Long.MIN_VALUE && cc1 != Long.MIN_VALUE) {
            r.append("残量カウンタ変化: ").append(String.format(Locale.US, "%+.0f mAh", (cc1 - cc0) / 1000.0)).append("\n");
        } else r.append("残量カウンタ変化: 取得不可\n");
        r.append("残量: ").append(lv0).append("% → ").append(last.battLevel).append("%\n");
        r.append("判定: ");
        if (unplugged) {
            r.append("途中でケーブルが外れたため判定できません");
        } else if (cc0 != Long.MIN_VALUE && cc1 != Long.MIN_VALUE && cc1 - cc0 >= 20000) {
            r.append("電池へ充電されています (バイパス給電ではありません)。充電が進む通常モードです");
        } else if (cc0 != Long.MIN_VALUE && cc1 != Long.MIN_VALUE && cc1 - cc0 <= -20000) {
            r.append("接続中なのに電池が減っています (バイパスではありません。アダプタ出力不足か、電池からも供給中です)");
        } else if (avgAbsI >= 0 && avgAbsI <= 150) {
            r.append("バイパス給電できている可能性が高いです。接続したまま負荷をかけても電池が増減せず、電池電流もほぼ0でした");
        } else {
            r.append("はっきりしません。電池電流が中途半端です (充電制限や満充電付近でも似た動きになります)。ゲームを動かした状態でもう一度どうぞ");
        }
        return r.toString();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshLogInfo();
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override protected void onPause() {
        if (handler != null) handler.removeCallbacks(tick);
        super.onPause();
    }
}

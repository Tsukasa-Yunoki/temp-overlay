package app.roze.thermaloverlay;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/** グラフの全画面表示 (横向き)。戻るボタン、前/次の記録への移動、表示項目の ON/OFF チェック付き。 */
public class GraphFullActivity extends Activity {
    private GraphView graphView;
    private TextView titleView;
    private Button prevBtn, nextBtn;
    private List<File> files;
    private int index = -1;

    private Button flatButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(0xFF06283D);
        b.setTextSize(13);
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(0xFF4CC2FF);
        d.setCornerRadius(4 * getResources().getDisplayMetrics().density);
        b.setBackground(d);
        return b;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        String path = getIntent().getStringExtra("path");

        files = RecordLog.listFiles(this);
        if (path != null) {
            for (int i = 0; i < files.size(); i++) {
                if (files.get(i).getAbsolutePath().equals(path)) { index = i; break; }
            }
        }
        if (index < 0 && !files.isEmpty()) index = files.size() - 1;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF202020);
        root.setPadding(24, 16, 24, 16);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(24 + insets.getSystemWindowInsetLeft(), 16 + insets.getSystemWindowInsetTop(),
                    24 + insets.getSystemWindowInsetRight(), 16 + insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        Button back = flatButton("戻る");
        back.setOnClickListener(v -> finish());
        top.addView(back);
        prevBtn = flatButton("前の記録");
        prevBtn.setOnClickListener(v -> { if (index > 0) { index--; load(); } });
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.leftMargin = 16;
        prevBtn.setLayoutParams(navLp);
        top.addView(prevBtn);
        nextBtn = flatButton("次の記録");
        nextBtn.setOnClickListener(v -> { if (index >= 0 && index < files.size() - 1) { index++; load(); } });
        nextBtn.setLayoutParams(navLp);
        top.addView(nextBtn);
        titleView = new TextView(this);
        titleView.setTextColor(0xFFF2F2F2);
        titleView.setTextSize(14);
        titleView.setPadding(24, 0, 0, 0);
        top.addView(titleView);
        root.addView(top);

        Sampler.Caps caps = Sampler.capabilities(this);
        boolean devAll = sp.getBoolean("dev_all_items", false);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < GraphSeries.COLS.length; i++) {
            final int col = GraphSeries.COLS[i];
            if (!devAll && !GraphSeries.colSupported(col, caps)) continue;
            CheckBox cb = new CheckBox(this);
            cb.setText(GraphSeries.NAMES[i]);
            cb.setTextColor(GraphSeries.COLORS[i]);
            cb.setTextSize(13);
            cb.setChecked(sp.getBoolean("gs_" + col, GraphSeries.defChecked(col)));
            cb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            cb.setOnCheckedChangeListener((b, checked) -> {
                sp.edit().putBoolean("gs_" + col, checked).apply();
                load();
            });
            if (i < 5) row1.addView(cb); else row2.addView(cb);
        }
        root.addView(row1);
        root.addView(row2);

        graphView = new GraphView(this);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        gp.topMargin = 12;
        graphView.setLayoutParams(gp);
        root.addView(graphView);
        setContentView(root);
        load();
    }

    private void load() {
        if (graphView == null) return;
        java.util.Map<Integer, float[]> manual = GraphSeries.manualRanges(this);
        if (files == null || files.isEmpty() || index < 0) {
            titleView.setText("記録がありません");
            graphView.setData(null, GraphSeries.selected(this), manual);
            prevBtn.setEnabled(false);
            nextBtn.setEnabled(false);
            return;
        }
        File f = files.get(index);
        titleView.setText(f.getName() + " (" + (index + 1) + "/" + files.size() + ")");
        prevBtn.setEnabled(index > 0);
        prevBtn.setAlpha(index > 0 ? 1f : 0.4f);
        nextBtn.setEnabled(index < files.size() - 1);
        nextBtn.setAlpha(index < files.size() - 1 ? 1f : 0.4f);
        graphView.setData(RecordLog.cleanSpikes(RecordLog.readFile(f)), GraphSeries.selected(this), manual);
    }
}

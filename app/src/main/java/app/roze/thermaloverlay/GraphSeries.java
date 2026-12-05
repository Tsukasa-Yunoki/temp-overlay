package app.roze.thermaloverlay;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** グラフ系列の定義 (記録CSVの列と対応)。タブ側と全画面側で共有する。 */
public class GraphSeries {
    public static final int[] COLS = {1, 2, 3, 4, 5, 8, 7, 10, 12};
    public static final String[] NAMES = {"電池", "SoC", "GPU", "外装", "電力", "周波数", "残量", "メモリ", "熱状態"};
    public static final int[] COLORS = {0xFF4DA3FF, 0xFFFF5252, 0xFFFFC107, 0xFFBA68C8, 0xFF69F0AE, 0xFF4DD0E1, 0xFFFF8A65, 0xFF7986CB, 0xFFEF5350};
    public static final int[] UNITS = {0, 0, 0, 0, 1, 2, 3, 3, 4};
    public static final String[] SUFFIX = {"℃", "℃", "℃", "℃", "W", "GHz", "%", "%", ""};

    public static boolean defChecked(int col) {
        return col == 1 || col == 2 || col == 3;
    }

    /** 項目ごとの手動スケール (開発者設定)。列番号 → {下限, 上限}。 */
    public static java.util.Map<Integer, float[]> manualRanges(android.content.Context ctx) {
        android.content.SharedPreferences sp = ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE);
        java.util.Map<Integer, float[]> m = new java.util.HashMap<>();
        for (int col : COLS) {
            if (sp.getBoolean("gs_manual_" + col, false)) {
                float lo = sp.getFloat("gs_min_" + col, Float.NaN);
                float hi = sp.getFloat("gs_max_" + col, Float.NaN);
                if (!Float.isNaN(lo) && !Float.isNaN(hi) && hi > lo) m.put(col, new float[]{lo, hi});
            }
        }
        return m;
    }

    /** その列の項目をこの端末で記録できるか。 */
    public static boolean colSupported(int col, Sampler.Caps c) {
        switch (col) {
            case 1: return c.batt;
            case 2: return c.soc;
            case 3: return c.gpu;
            case 4: return c.skin;
            case 5: return c.power;
            case 8: return c.freq;
            case 7: return c.level;
            case 10: return c.mem;
            case 12: return c.thermal;
            default: return true;
        }
    }

    public static List<GraphView.Series> selected(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE);
        List<GraphView.Series> out = new ArrayList<>();
        for (int i = 0; i < COLS.length; i++) {
            if (sp.getBoolean("gs_" + COLS[i], defChecked(COLS[i]))) {
                out.add(new GraphView.Series(COLS[i], COLORS[i], NAMES[i], UNITS[i], SUFFIX[i]));
            }
        }
        return out;
    }
}

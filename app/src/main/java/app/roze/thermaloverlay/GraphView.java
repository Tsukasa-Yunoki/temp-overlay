package app.roze.thermaloverlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 記録のライングラフ。
 * スケールは既定で自動: 単位ごとに表示中データの最小〜最大へ余白を付けて合わせる。
 * 項目ごとに手動の範囲 (下限・上限) が指定された系列は、その範囲で描く。
 * 使われている範囲は左端 (最初) と右端 (残り) に系列色で数値を書く。
 */
public class GraphView extends View {
    public static class Series {
        public final int col;
        public final int color;
        public final String name;
        public final int unit; // 0=℃ 1=W 2=GHz 3=% 4=段階
        public final String suffix;

        public Series(int col, int color, String name, int unit, String suffix) {
            this.col = col;
            this.color = color;
            this.name = name;
            this.unit = unit;
            this.suffix = suffix;
        }
    }

    private List<double[]> rows;
    private List<Series> series = new ArrayList<>();
    private Map<Integer, float[]> manual = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public GraphView(Context ctx) {
        super(ctx);
        setBackgroundColor(0xFF2C2C2C);
    }

    /** manualRanges: 列番号 → {下限, 上限}。無い系列は単位ごとの自動スケール。 */
    public void setData(List<double[]> rows, List<Series> series, Map<Integer, float[]> manualRanges) {
        this.rows = rows;
        this.series = series == null ? new ArrayList<>() : series;
        this.manual = manualRanges == null ? new HashMap<>() : manualRanges;
        invalidate();
    }

    private String fmtRangeVal(int unit, double v) {
        switch (unit) {
            case 0: return String.format(Locale.US, "%.0f℃", v);
            case 1: return String.format(Locale.US, "%.0fW", v);
            case 2: return String.format(Locale.US, "%.1fG", v);
            case 3: return String.format(Locale.US, "%.0f%%", v);
            default: return String.format(Locale.US, "%.0f", v);
        }
    }

    /** 単位ごとの自動範囲: データの最小〜最大に 15% の余白を付けて丸める。 */
    private double[] autoRange(int unit, double dMin, double dMax) {
        double span = dMax - dMin;
        double defSpan;
        switch (unit) {
            case 0: defSpan = 10; break;
            case 1: defSpan = 2; break;
            case 2: defSpan = 1; break;
            case 3: defSpan = 10; break;
            default: defSpan = 1;
        }
        if (!(span > 0)) span = defSpan;
        double pad = span * 0.15;
        double lo = dMin - pad, hi = dMax + pad;
        switch (unit) {
            case 0: lo = Math.floor(lo); hi = Math.ceil(hi); break;
            case 1: lo = Math.floor(lo * 2) / 2.0; hi = Math.ceil(hi * 2) / 2.0; break;
            case 2: lo = Math.floor(lo * 10) / 10.0; hi = Math.ceil(hi * 10) / 10.0; break;
            case 3: lo = Math.floor(lo / 5) * 5; hi = Math.ceil(hi / 5) * 5; break;
            default: lo = Math.floor(lo); hi = Math.ceil(hi);
        }
        if (unit == 3) { lo = Math.max(0, lo); hi = Math.min(100, hi); }
        if (unit == 4) { lo = Math.max(0, lo); hi = Math.min(6, hi); }
        if (unit == 1 || unit == 2) lo = Math.max(0, lo);
        if (hi <= lo) hi = lo + defSpan;
        return new double[]{lo, hi};
    }

    @Override protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        int w = getWidth(), h = getHeight();
        paint.setTextSize(26);
        if (rows == null || rows.size() < 2) {
            paint.setColor(0xFF9AA4B2);
            cv.drawText("記録がまだありません", 24, 52, paint);
            return;
        }
        if (series.isEmpty()) {
            paint.setColor(0xFF9AA4B2);
            cv.drawText("表示する項目が選ばれていません", 24, 52, paint);
            return;
        }
        double t0 = rows.get(0)[0], t1 = rows.get(rows.size() - 1)[0];
        if (t1 <= t0) t1 = t0 + 1;
        int n = series.size();
        double[] maxs = new double[n];
        double[] mins = new double[n];
        boolean any = false;
        boolean allTemp = true;
        for (int i = 0; i < n; i++) {
            double mx = -Double.MAX_VALUE, mn = Double.MAX_VALUE;
            for (double[] r : rows) {
                double v = r[series.get(i).col];
                if (!Double.isNaN(v)) { mx = Math.max(mx, v); mn = Math.min(mn, v); }
            }
            maxs[i] = mx;
            mins[i] = mn;
            if (mx != -Double.MAX_VALUE) any = true;
            if (series.get(i).unit != 0) allTemp = false;
        }
        if (!any) {
            paint.setColor(0xFF9AA4B2);
            cv.drawText("対象データがありません", 24, 52, paint);
            return;
        }
        // 単位ごとの自動範囲 (手動指定の無い系列のデータから)
        Map<Integer, double[]> unitAuto = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (maxs[i] == -Double.MAX_VALUE) continue;
            if (manual.containsKey(series.get(i).col)) continue;
            int u = series.get(i).unit;
            double[] cur = unitAuto.get(u);
            if (cur == null) unitAuto.put(u, new double[]{mins[i], maxs[i]});
            else { cur[0] = Math.min(cur[0], mins[i]); cur[1] = Math.max(cur[1], maxs[i]); }
        }
        for (Map.Entry<Integer, double[]> e : unitAuto.entrySet()) {
            e.setValue(autoRange(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        // 系列ごとの解決済み範囲
        double[][] resolved = new double[n][];
        for (int i = 0; i < n; i++) {
            float[] m = manual.get(series.get(i).col);
            if (m != null && m[1] > m[0]) resolved[i] = new double[]{m[0], m[1]};
            else {
                double[] a = unitAuto.get(series.get(i).unit);
                resolved[i] = a != null ? a : new double[]{0, 1};
            }
        }
        // 使われている範囲の一覧 (ラベル用、系列順・重複なし)
        List<double[]> labelRanges = new ArrayList<>();
        List<Integer> labelUnits = new ArrayList<>();
        List<Integer> labelColors = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (maxs[i] == -Double.MAX_VALUE) continue;
            boolean dup = false;
            for (int j = 0; j < labelRanges.size(); j++) {
                double[] r = labelRanges.get(j);
                if (labelUnits.get(j) == series.get(i).unit && r[0] == resolved[i][0] && r[1] == resolved[i][1]) { dup = true; break; }
            }
            if (!dup) {
                labelRanges.add(resolved[i]);
                labelUnits.add(series.get(i).unit);
                labelColors.add(series.get(i).color);
            }
        }
        int left = 84, right = w - (labelRanges.size() > 1 ? 84 : 16), top = 56, bottom = h - 36;
        paint.setColor(0xFF484848);
        paint.setStrokeWidth(1);
        for (int i = 0; i <= 4; i++) {
            float y = top + (bottom - top) * i / 4f;
            cv.drawLine(left, y, right, y, paint);
        }
        paint.setTextSize(24);
        for (int li = 0; li < labelRanges.size(); li++) {
            int u = labelUnits.get(li);
            double[] rg = labelRanges.get(li);
            paint.setColor(labelColors.get(li));
            String hiS = fmtRangeVal(u, rg[1]);
            String loS = fmtRangeVal(u, rg[0]);
            if (li == 0) {
                cv.drawText(hiS, 8, top + 26, paint);
                cv.drawText(loS, 8, bottom, paint);
            } else {
                int j = li - 1;
                cv.drawText(hiS, right + 76 - paint.measureText(hiS), top + 26 + j * 30, paint);
                cv.drawText(loS, right + 76 - paint.measureText(loS), bottom - j * 30, paint);
            }
        }
        paint.setColor(0xFF9AA4B2);
        if (allTemp) {
            double gMax = -Double.MAX_VALUE;
            for (double m : maxs) gMax = Math.max(gMax, m);
            cv.drawText(String.format(Locale.US, "最大 %.1f℃", gMax), left + 4, top - 12, paint);
        }
        paint.setStrokeWidth(3);
        for (int i = 0; i < n; i++) {
            if (maxs[i] == -Double.MAX_VALUE) continue;
            double lo = resolved[i][0], hi = resolved[i][1];
            paint.setColor(series.get(i).color);
            boolean started = false;
            float px = 0, py = 0;
            for (double[] r : rows) {
                double v = r[series.get(i).col];
                if (Double.isNaN(v)) { started = false; continue; }
                double cl = Math.max(lo, Math.min(hi, v));
                float x = left + (float) ((r[0] - t0) / (t1 - t0)) * (right - left);
                float y = bottom - (float) ((cl - lo) / (hi - lo)) * (bottom - top);
                if (started) cv.drawLine(px, py, x, y, paint);
                px = x; py = y; started = true;
            }
        }
        paint.setTextSize(24);
        float lx = left + 4;
        for (int i = 0; i < n; i++) {
            if (maxs[i] == -Double.MAX_VALUE) continue;
            paint.setColor(series.get(i).color);
            String label = series.get(i).name + String.format(Locale.US, " %.1f%s", maxs[i], series.get(i).suffix);
            if (lx + paint.measureText(label) > right - 70) break;
            cv.drawText(label, lx, h - 10, paint);
            lx += paint.measureText(label) + 24;
        }
        paint.setColor(0xFF9AA4B2);
        String dur = String.format(Locale.US, "%.0f分", (t1 - t0) / 60000.0);
        cv.drawText(dur, right - paint.measureText(dur), h - 10, paint);
    }
}

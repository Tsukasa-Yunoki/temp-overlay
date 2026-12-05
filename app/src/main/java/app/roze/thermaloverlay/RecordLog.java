package app.roze.thermaloverlay;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** 記録ファイル (CSV) の置き場と読み書き。1ファイル = オーバーレイ開始ごとの1セッション。 */
public class RecordLog {
    // 列: time_ms, batt, soc, gpu, skin, powerW, charging, level, perfGhz, hz, memPct, memMb, thermal
    public static final String HEADER = "time_ms,batt_c,soc_c,gpu_c,skin_c,power_w,charging,level,perf_ghz,hz,mem_pct,mem_mb,thermal";
    public static final int COLS = 13;

    public static File dir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File d = new File(base, "logs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static List<File> listFiles(Context ctx) {
        File[] fs = dir(ctx).listFiles((d, name) -> name.startsWith("thermal_") && name.endsWith(".csv"));
        List<File> out = new ArrayList<>();
        if (fs != null) out.addAll(Arrays.asList(fs));
        out.sort(Comparator.comparing(File::getName));
        return out;
    }

    public static long totalBytes(Context ctx) {
        long sum = 0;
        for (File f : listFiles(ctx)) sum += f.length();
        return sum;
    }

    public static boolean deleteAll(Context ctx) {
        boolean ok = true;
        for (File f : listFiles(ctx)) if (!f.delete()) ok = false;
        return ok;
    }

    /** 1行を double[COLS] に。取れなかった値・旧形式に無い列は NaN。 */
    public static List<double[]> readFile(File f) {
        List<double[]> out = new ArrayList<>();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("time_ms")) continue;
                String[] p = line.split(",", -1);
                double[] r = new double[COLS];
                Arrays.fill(r, Double.NaN);
                for (int i = 0; i < Math.min(p.length, COLS); i++) {
                    try { if (!p[i].isEmpty()) r[i] = Double.parseDouble(p[i]); } catch (Exception ignored) {}
                }
                out.add(r);
            }
        } catch (Exception ignored) {
        } finally {
            try { if (br != null) br.close(); } catch (Exception ignored) {}
        }
        return out;
    }

    /** CSVテキスト (書き出しファイル) を rows に戻す。取り込み用。 */
    public static List<double[]> parseCsvText(String text) {
        List<double[]> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("time_ms")) continue;
            String[] p = line.split(",", -1);
            double[] r = new double[COLS];
            Arrays.fill(r, Double.NaN);
            for (int i = 0; i < Math.min(p.length, COLS); i++) {
                try { if (!p[i].isEmpty()) r[i] = Double.parseDouble(p[i]); } catch (Exception ignored) {}
            }
            if (!Double.isNaN(r[0])) out.add(r);
        }
        out.sort((a, b) -> Double.compare(a[0], b[0]));
        return out;
    }

    /**
     * グラフ表示用に温度列 (1..4) の単発スパイクだけを均す。
     * 前後両方から 15 超ずれて、前後同士は 5 未満しか違わない点は読み取りグリッチとして前後の平均にする。
     * 元データ (ファイル) は一切変えない。
     */
    public static List<double[]> cleanSpikes(List<double[]> rows) {
        if (rows.size() < 3) return rows;
        List<double[]> out = new ArrayList<>();
        for (double[] r : rows) out.add(r.clone());
        for (int c = 1; c <= 4; c++) {
            for (int i = 1; i < out.size() - 1; i++) {
                double prev = out.get(i - 1)[c], cur = out.get(i)[c], next = out.get(i + 1)[c];
                if (Double.isNaN(prev) || Double.isNaN(cur) || Double.isNaN(next)) continue;
                if (Math.abs(cur - prev) > 15 && Math.abs(cur - next) > 15 && Math.abs(next - prev) < 5) {
                    out.get(i)[c] = (prev + next) / 2.0;
                }
            }
            // 先頭と末尾は隣が片側しかないので、直後の2点 (直前の2点) がそろっている時だけ均す
            int n = out.size();
            double v0 = out.get(0)[c], v1 = out.get(1)[c], v2 = out.get(2)[c];
            if (!Double.isNaN(v0) && !Double.isNaN(v1) && !Double.isNaN(v2)
                    && Math.abs(v0 - v1) > 15 && Math.abs(v0 - v2) > 15 && Math.abs(v2 - v1) < 5) {
                out.get(0)[c] = v1;
            }
            double e0 = out.get(n - 1)[c], e1 = out.get(n - 2)[c], e2 = out.get(n - 3)[c];
            if (!Double.isNaN(e0) && !Double.isNaN(e1) && !Double.isNaN(e2)
                    && Math.abs(e0 - e1) > 15 && Math.abs(e0 - e2) > 15 && Math.abs(e2 - e1) < 5) {
                out.get(n - 1)[c] = e1;
            }
        }
        return out;
    }

    /** 取り込んだ rows を1セッションのCSVとして保存する (先頭時刻でファイル名を付ける)。 */
    public static java.io.File writeSession(Context ctx, List<double[]> rows) throws Exception {
        long t = rows.isEmpty() ? System.currentTimeMillis() : (long) rows.get(0)[0];
        String base = "thermal_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date(t));
        java.io.File f = new java.io.File(dir(ctx), base + "_imp.csv");
        int n = 1;
        while (f.exists()) {
            f = new java.io.File(dir(ctx), base + "_imp" + (n++) + ".csv");
        }
        java.io.FileWriter w = new java.io.FileWriter(f);
        w.write(toCsv(rows));
        w.close();
        return f;
    }

    public static List<double[]> readAll(Context ctx) {
        List<double[]> out = new ArrayList<>();
        for (File f : listFiles(ctx)) out.addAll(readFile(f));
        return out;
    }

    private static boolean isIntCol(int k) { return k == 0 || k == 6 || k == 7 || k == 11 || k == 12; }

    public static String toJson(List<double[]> rows) {
        String[] keys = {"t", "batt", "soc", "gpu", "skin", "power", "charging", "level", "perf", "hz", "mem", "mem_mb", "thermal"};
        StringBuilder b = new StringBuilder();
        b.append("[\n");
        for (int i = 0; i < rows.size(); i++) {
            double[] r = rows.get(i);
            b.append("{");
            boolean first = true;
            for (int k = 0; k < keys.length && k < r.length; k++) {
                if (Double.isNaN(r[k])) continue;
                if (!first) b.append(",");
                first = false;
                b.append("\"").append(keys[k]).append("\":");
                if (isIntCol(k)) b.append(String.format(Locale.US, "%d", (long) r[k]));
                else b.append(String.format(Locale.US, "%.2f", r[k]));
            }
            b.append("}");
            if (i < rows.size() - 1) b.append(",");
            b.append("\n");
        }
        b.append("]\n");
        return b.toString();
    }

    public static String toCsv(List<double[]> rows) {
        StringBuilder b = new StringBuilder();
        b.append(HEADER).append("\n");
        for (double[] r : rows) {
            for (int k = 0; k < COLS && k < r.length; k++) {
                if (k > 0) b.append(",");
                if (!Double.isNaN(r[k])) {
                    if (isIntCol(k)) b.append(String.format(Locale.US, "%d", (long) r[k]));
                    else b.append(String.format(Locale.US, "%.2f", r[k]));
                }
            }
            b.append("\n");
        }
        return b.toString();
    }
}

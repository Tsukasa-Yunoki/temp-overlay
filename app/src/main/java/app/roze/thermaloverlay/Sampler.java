package app.roze.thermaloverlay;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.view.Display;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shizuku・Rootなしで取れる範囲だけを読む。取れないものは null / 空で返し、嘘の値は作らない。 */
public class Sampler {
    public static class Sample {
        public Float battTempC;       // バッテリー温度 (℃, 小数1桁の元値)
        public Integer battLevel;     // %
        public Integer battVoltageMv;
        public Integer battStatus;    // BatteryManager.BATTERY_STATUS_*
        public Integer battPlugged;   // 0=未接続 1=AC 2=USB 4=無線
        public boolean charging;      // status==CHARGING/FULL
        public Double gpuTempC;       // gpuss 系 thermal_zone の最大値
        public Double skinTempC;      // shell_front (外装表面温度)
        public Double perfFreqGhz;    // 性能クラスタ現在周波数
        public Double perfMaxGhz;     // 性能クラスタ最大周波数
        public Double effFreqGhz;     // 効率クラスタ現在周波数
        public Long currentRaw;       // BatteryManager CURRENT_NOW 生値 (単位は機種依存)
        public Double currentMa;      // 単位自動判定後の mA (符号は生値のまま)
        public Double powerW;         // |V*I| (W)
        public boolean currentUsable;
        public Integer thermalStatus; // PowerManager thermal status 0..6
        public Float thermalHeadroom; // 0.. (1.0でスロットリング目安)
        public Float refreshHz;
        public Double socTempC;       // thermal_zone から妥当な値が読めた場合だけ
        public String socZoneName;
        public Double cpuPercent;     // /proc/stat 差分が取れた場合だけ
        public String memText;        // "3.2 / 12 GB" 等
        public Double memPct;         // メモリ使用率 %
        public Double memUsedMb;      // 使用量 MB
        public Double memTotalMb;     // 総量 MB
    }

    private long[] prevCpu; // {total, idle}
    private java.util.List<String[]> zoneCache; // {tempパス, kind(soc/gpu/skin), type名} 初回走査で構築

    /** この端末で実際に値が取れる項目の一覧。表示項目チェックの出し分けに使う。 */
    public static class Caps {
        public boolean batt, soc, gpu, skin, thermal, power, freq, mem, hz, level, cpu;
    }

    private static Caps cachedCaps;

    /**
     * 対応判定は「実際に値が取れるか」で行う。2回サンプルするのは CPU使用率が
     * 差分でしか出ないためで、ファイルが読めても値がゼロ固定の端末は非対応になる。
     * 結果はプロセス内でキャッシュする (端末の対応状況は起動中変わらない)。
     */
    public static Caps capabilities(Context ctx) {
        if (cachedCaps != null) return cachedCaps;
        Sampler smp = new Sampler();
        Sample s1 = smp.sample(ctx);
        try { Thread.sleep(350); } catch (InterruptedException ignored) {}
        Sample s2 = smp.sample(ctx);
        Caps c = new Caps();
        c.batt = s1.battTempC != null || s2.battTempC != null;
        c.soc = s1.socTempC != null || s2.socTempC != null;
        c.gpu = s1.gpuTempC != null || s2.gpuTempC != null;
        c.skin = s1.skinTempC != null || s2.skinTempC != null;
        c.thermal = s1.thermalStatus != null || s2.thermalStatus != null;
        c.power = s1.powerW != null || s2.powerW != null;
        c.freq = s1.perfFreqGhz != null || s2.perfFreqGhz != null;
        c.mem = s1.memPct != null || s2.memPct != null;
        c.hz = s1.refreshHz != null || s2.refreshHz != null;
        c.level = s1.battLevel != null || s2.battLevel != null;
        c.cpu = s2.cpuPercent != null;
        cachedCaps = c;
        return c;
    }

    public static String readFirstLine(String path) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(path));
            String s = br.readLine();
            return s == null ? "" : s.trim();
        } catch (Exception e) {
            return null;
        } finally {
            try { if (br != null) br.close(); } catch (Exception ignored) {}
        }
    }

    public Sample sample(Context ctx) {
        Sample s = new Sample();
        try {
            Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int t = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (t != Integer.MIN_VALUE) s.battTempC = t / 10f;
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lv >= 0 && sc > 0) s.battLevel = Math.round(lv * 100f / sc);
                int v = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                if (v > 0) s.battVoltageMv = v;
                s.battStatus = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                s.battPlugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                s.charging = s.battStatus == BatteryManager.BATTERY_STATUS_CHARGING
                        || s.battStatus == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Exception ignored) {}

        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                long cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (cur != Long.MIN_VALUE && cur != 0) {
                    s.currentRaw = cur;
                    // 単位自動判定: |値| が大きいものは µA、小さいものは mA として扱う
                    double ma = Math.abs(cur) >= 20000 ? cur / 1000.0 : (double) cur;
                    // mA換算後でも異常に大きい場合は µA とみなす
                    if (Math.abs(ma) > 20000) ma = cur / 1000.0;
                    s.currentMa = ma;
                    s.currentUsable = Math.abs(ma) >= 1 && Math.abs(ma) <= 15000;
                    if (s.currentUsable && s.battVoltageMv != null) {
                        s.powerW = Math.abs(s.battVoltageMv / 1000.0 * ma / 1000.0);
                    }
                } else {
                    s.currentRaw = cur;
                    s.currentUsable = false;
                }
            }
        } catch (Exception ignored) {}

        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                if (Build.VERSION.SDK_INT >= 29) {
                    s.thermalStatus = pm.getCurrentThermalStatus();
                    float hr = pm.getThermalHeadroom(60);
                    if (!Float.isNaN(hr) && hr >= 0 && hr < 10) s.thermalHeadroom = hr;
                }
            }
        } catch (Exception ignored) {}

        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null) s.refreshHz = d.getRefreshRate();
            }
        } catch (Exception ignored) {}

        // thermal_zone: 初回だけ type を走査して対象ゾーンをキャッシュし、次回からは temp だけ読む (負荷軽減)
        // 単位は大半が m℃ だが socd のように ℃ のものもあるため大きさで換算する。
        // -273000 (センサー無し) や負値などの異常値は妥当範囲チェックで除外する。
        try {
            if (zoneCache == null) {
                java.util.List<String[]> found = new ArrayList<>();
                for (int i = 0; i < 100; i++) {
                    String base = "/sys/class/thermal/thermal_zone" + i;
                    String type = readFirstLine(base + "/type");
                    if (type == null) { if (i > 20) break; else continue; }
                    String low = type.toLowerCase(Locale.US);
                    String kind = null;
                    if (low.startsWith("cpu") || low.contains("cpuss") || low.equals("socd")) kind = "soc";
                    else if (low.contains("gpuss") || low.contains("gpu")) kind = "gpu";
                    else if (low.contains("shell_front") || low.contains("skin")) kind = "skin";
                    if (kind != null) found.add(new String[]{base + "/temp", kind, type});
                }
                if (!found.isEmpty()) zoneCache = found;
            }
            if (zoneCache != null) {
                double soc = -1, gpu = -1; String socName = null;
                for (String[] z : zoneCache) {
                    String tv = readFirstLine(z[0]);
                    if (tv == null) continue;
                    try {
                        double raw = Double.parseDouble(tv);
                        double c = Math.abs(raw) >= 1000 ? raw / 1000.0 : raw;
                        if (c < 10 || c > 120) continue;
                        if ("soc".equals(z[1]) && c > soc) { soc = c; socName = z[2]; }
                        else if ("gpu".equals(z[1]) && c > gpu) gpu = c;
                        else if ("skin".equals(z[1])) s.skinTempC = c;
                    } catch (Exception ignored) {}
                }
                if (soc > 0) { s.socTempC = soc; s.socZoneName = socName; }
                if (gpu > 0) s.gpuTempC = gpu;
            }
        } catch (Exception ignored) {}

        // CPU周波数: クラスタ (最大周波数) ごとに現在値の最大を読む
        // /proc/stat が遮断された端末でも周波数は読めるため、使用率の代替指標にする
        try {
            java.util.Map<Long, Long> clusterCur = new java.util.HashMap<>(); // maxFreq -> curFreq(最大)
            for (int i = 0; i < 16; i++) {
                String base = "/sys/devices/system/cpu/cpu" + i + "/cpufreq";
                String curS = readFirstLine(base + "/scaling_cur_freq");
                String maxS = readFirstLine(base + "/cpuinfo_max_freq");
                if (curS == null || maxS == null) {
                    if (i > 0 && readFirstLine("/sys/devices/system/cpu/cpu" + i + "/online") == null) break;
                    continue;
                }
                try {
                    long cur = Long.parseLong(curS), max = Long.parseLong(maxS);
                    Long prev = clusterCur.get(max);
                    if (prev == null || cur > prev) clusterCur.put(max, cur);
                } catch (Exception ignored) {}
            }
            long topMax = -1, secondMax = -1;
            for (Long max : clusterCur.keySet()) {
                if (max > topMax) { secondMax = topMax; topMax = max; }
                else if (max > secondMax) secondMax = max;
            }
            if (topMax > 0) {
                s.perfMaxGhz = topMax / 1e6;
                s.perfFreqGhz = clusterCur.get(topMax) / 1e6;
            }
            if (secondMax > 0) s.effFreqGhz = clusterCur.get(secondMax) / 1e6;
        } catch (Exception ignored) {}

        // CPU使用率: /proc/stat 差分
        try {
            long[] now = readCpuStat();
            if (now != null && prevCpu != null) {
                long dt = now[0] - prevCpu[0];
                long di = now[1] - prevCpu[1];
                if (dt > 0) s.cpuPercent = 100.0 * (dt - di) / dt;
            }
            if (now != null) prevCpu = now;
        } catch (Exception ignored) {}

        try {
            String avail = readFirstLine("/proc/meminfo");
            // MemTotal/MemAvailable は診断側で出す。ここでは ActivityManager を使う
            android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                double totalGb = mi.totalMem / 1073741824.0;
                double usedGb = (mi.totalMem - mi.availMem) / 1073741824.0;
                s.memText = String.format(Locale.US, "%.1f/%.0fGB", usedGb, totalGb);
                if (mi.totalMem > 0) {
                    double used = (double) (mi.totalMem - mi.availMem);
                    s.memUsedMb = used / 1048576.0;
                    s.memTotalMb = mi.totalMem / 1048576.0;
                    s.memPct = used * 100.0 / (double) mi.totalMem;
                }
            }
        } catch (Exception ignored) {}
        return s;
    }

    public static long[] readCpuStat() {
        String line = readFirstLine("/proc/stat");
        if (line == null || !line.startsWith("cpu ")) return null;
        String[] p = line.trim().split("\\s+");
        try {
            long total = 0;
            for (int i = 1; i < p.length; i++) total += Long.parseLong(p[i]);
            long idle = Long.parseLong(p[4]) + (p.length > 5 ? Long.parseLong(p[5]) : 0);
            return new long[]{total, idle};
        } catch (Exception e) {
            return null;
        }
    }

    /** バイパス給電チェック用: 残量カウンタ (µAh)。取れなければ Long.MIN_VALUE。 */
    public static long chargeCounter(Context ctx) {
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) return bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        } catch (Exception ignored) {}
        return Long.MIN_VALUE;
    }

    // ---------- 診断 ----------
    public static String runDiagnostics(Context ctx) {
        StringBuilder b = new StringBuilder();
        b.append("=== 温度モニター 診断 v1.21.0 ===\n");
        b.append("device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
         .append(" / Android ").append(Build.VERSION.RELEASE)
         .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n\n");

        // この端末で表示できる項目 (一般向けサマリー)。取れない項目は設定のチェック自体を出さない
        b.append("-- この端末で表示できる項目 --\n");
        try {
            Sample sm = new Sampler().sample(ctx);
            Caps cp = capabilities(ctx);
            b.append("電池温度: ").append(cp.batt ? "○" : "×").append("\n");
            b.append("SoC温度: ").append(cp.soc ? "○ (" + sm.socZoneName + ")" : "× (thermal_zone が読めない)").append("\n");
            b.append("GPU温度: ").append(cp.gpu ? "○" : "× (thermal_zone が読めない)").append("\n");
            b.append("外装温度: ").append(cp.skin ? "○" : "× (外装センサーが読めない)").append("\n");
            b.append("サーマル状態: ").append(cp.thermal ? "○ (現在 " + sm.thermalStatus + ")" : "× (Android 10以降が必要)").append("\n");
            b.append("電力: ").append(cp.power ? "○" : "× (電池電流が読めない)").append("\n");
            b.append("CPU周波数: ").append(cp.freq ? "○" : "× (cpufreq が読めない)").append("\n");
            b.append("メモリ使用量: ").append(cp.mem ? "○" : "×").append("\n");
            b.append("リフレッシュレート: ").append(cp.hz ? "○ (" + sm.refreshHz + "Hz)" : "×").append("\n");
            b.append("CPU使用率: ").append(cp.cpu ? "○" : "× (この端末では値が取得できない)").append("\n");
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }
        b.append("\n");

        // Battery intent
        b.append("-- Battery (intent) --\n");
        try {
            Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                for (String k : new String[]{}) { /* placeholder */ }
                b.append("temperature(tenths C): ").append(bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -999)).append("\n");
                b.append("voltage(mV): ").append(bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -999)).append("\n");
                b.append("level/scale: ").append(bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)).append("/").append(bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1)).append("\n");
                b.append("status: ").append(bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1)).append(" plugged: ").append(bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)).append(" health: ").append(bi.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)).append("\n");
            } else b.append("intent null\n");
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // BatteryManager properties (生値を3回)
        b.append("\n-- BatteryManager properties x3 (1s間隔) --\n");
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            String[] names = {"CURRENT_NOW", "CURRENT_AVERAGE", "CHARGE_COUNTER", "ENERGY_COUNTER", "CAPACITY"};
            int[] ids = {BatteryManager.BATTERY_PROPERTY_CURRENT_NOW, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE,
                    BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER, BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER,
                    BatteryManager.BATTERY_PROPERTY_CAPACITY};
            for (int r = 0; r < 3; r++) {
                for (int i = 0; i < names.length; i++) {
                    long v = bm.getLongProperty(ids[i]);
                    b.append(names[i]).append("=").append(v).append(r == 2 && i == names.length - 1 ? "\n" : "  ");
                }
                if (r < 2) { try { Thread.sleep(1000); } catch (Exception ignored) {} }
            }
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // PowerManager thermal
        b.append("\n-- PowerManager thermal --\n");
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (Build.VERSION.SDK_INT >= 29 && pm != null) {
                b.append("thermalStatus: ").append(pm.getCurrentThermalStatus()).append(" (0=none..6=shutdown)\n");
                b.append("headroom(60s): ").append(pm.getThermalHeadroom(60)).append("\n");
                b.append("headroom(30s): ").append(pm.getThermalHeadroom(30)).append("\n");
                b.append("headroom(10s): ").append(pm.getThermalHeadroom(10)).append("\n");
            } else b.append("SDK<29 or null\n");
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // Display
        b.append("\n-- Display --\n");
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm.getDefaultDisplay();
            b.append("refreshRate: ").append(d.getRefreshRate()).append(" Hz\n");
            if (Build.VERSION.SDK_INT >= 23) {
                for (Display.Mode m : d.getSupportedModes()) {
                    b.append("mode: ").append(m.getPhysicalWidth()).append("x").append(m.getPhysicalHeight())
                     .append(" @").append(m.getRefreshRate()).append("\n");
                }
            }
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // /proc/stat x2
        b.append("\n-- /proc/stat --\n");
        String ps1 = readFirstLine("/proc/stat");
        b.append("1st: ").append(ps1).append("\n");
        try { Thread.sleep(500); } catch (Exception ignored) {}
        String ps2 = readFirstLine("/proc/stat");
        b.append("2nd: ").append(ps2).append("\n");
        b.append("diff computable: ").append(ps1 != null && ps2 != null && !ps1.equals(ps2)).append("\n");

        // thermal zones
        b.append("\n-- /sys/class/thermal/thermal_zone* --\n");
        int zones = 0;
        for (int i = 0; i < 100; i++) {
            String base = "/sys/class/thermal/thermal_zone" + i;
            String type = readFirstLine(base + "/type");
            if (type == null) { if (i > 20 && zones == 0) break; if (i > 20) { /* continue a bit */ } 
                if (i >= 30) break; else continue; }
            zones++;
            String tv = readFirstLine(base + "/temp");
            b.append("zone").append(i).append(" type=").append(type).append(" temp=").append(tv).append("\n");
        }
        b.append("zones found: ").append(zones).append("\n");
        String cz = readFirstLine("/sys/class/thermal/cooling_device0/type");
        b.append("cooling_device0 readable: ").append(cz != null).append("\n");

        // power_supply
        b.append("\n-- /sys/class/power_supply/ --\n");
        try {
            File dir = new File("/sys/class/power_supply");
            File[] subs = dir.listFiles();
            if (subs == null) b.append("listFiles null (読めない)\n");
            else {
                for (File sub : subs) {
                    b.append("[").append(sub.getName()).append("]\n");
                    for (String f : new String[]{"type", "capacity", "status", "current_now", "voltage_now", "temp", "power_now", "current_avg", "voltage_max", "charge_counter"}) {
                        String v = readFirstLine(sub.getAbsolutePath() + "/" + f);
                        if (v != null) b.append("  ").append(f).append("=").append(v).append("\n");
                    }
                }
            }
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // CPU freq
        b.append("\n-- CPU freq (/sys/devices/system/cpu) --\n");
        for (int i = 0; i < 16; i++) {
            String base = "/sys/devices/system/cpu/cpu" + i + "/cpufreq";
            String cur = readFirstLine(base + "/scaling_cur_freq");
            if (cur == null && i > 0) {
                String online = readFirstLine("/sys/devices/system/cpu/cpu" + i + "/online");
                if (online == null) break;
                b.append("cpu").append(i).append(" cur=null online=").append(online).append("\n");
                continue;
            }
            String max = readFirstLine(base + "/cpuinfo_max_freq");
            String min = readFirstLine(base + "/cpuinfo_min_freq");
            b.append("cpu").append(i).append(" cur=").append(cur).append(" max=").append(max).append(" min=").append(min).append("\n");
        }

        // Sensors (温度系を先に、全件は件数+温度系のみ詳細)
        b.append("\n-- Sensors --\n");
        try {
            SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
            List<Sensor> all = sm.getSensorList(Sensor.TYPE_ALL);
            b.append("total: ").append(all.size()).append("\n");
            for (Sensor s : all) {
                String n = s.getName();
                if (n.toLowerCase(Locale.US).contains("temp") || s.getType() == Sensor.TYPE_AMBIENT_TEMPERATURE) {
                    b.append("TEMP sensor: ").append(n).append(" vendor=").append(s.getVendor()).append(" type=").append(s.getType()).append("\n");
                }
            }
            b.append("(温度系以外のセンサー詳細は省略)\n");
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        // meminfo
        b.append("\n-- /proc/meminfo (先頭) --\n");
        try {
            BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"));
            for (int i = 0; i < 3; i++) { String l = br.readLine(); if (l == null) break; b.append(l).append("\n"); }
            br.close();
        } catch (Exception e) { b.append("ERR ").append(e).append("\n"); }

        b.append("\n=== 診断おわり ===\n");
        return b.toString();
    }
}

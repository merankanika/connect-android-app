package com.connect.app;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.StatFs;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;

/** Заряд батареи, RAM, место во внутренней и внешней (SD) памяти - для команды sysinfo/systeminfo. */
public class SysInfo {
    private static final String TAG = "Connect.SysInfo";

    public static void write(Context ctx) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("# Обновлено: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append("\n");
            appendBattery(ctx, sb);
            appendRam(ctx, sb);
            appendStorage(sb, "Внутренняя память", Environment.getDataDirectory());
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) appendStorage(sb, "Внешняя память (/sdcard)", ext);
            File f = new File(ConfigReader.getConfigDir(), "sysinfo.txt");
            FileWriter fw = new FileWriter(f); fw.write(sb.toString()); fw.close();
        } catch (Exception e) { Log.e(TAG, "write: " + e); }
    }

    private static void appendBattery(Context ctx, StringBuilder sb) {
        try {
            Intent bs = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bs == null) return;
            int level = bs.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bs.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int status = bs.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
            if (level >= 0 && scale > 0) {
                int pct = Math.round(level * 100f / scale);
                sb.append("Батарея: ").append(pct).append("%").append(charging ? " (заряжается)" : "").append("\n");
            }
        } catch (Exception e) { Log.w(TAG, "appendBattery: " + e); }
    }
    private static void appendRam(Context ctx, StringBuilder sb) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            sb.append("RAM: свободно ").append(mb(mi.availMem)).append(" из ").append(mb(mi.totalMem))
              .append(mi.lowMemory ? "  [LOW MEMORY]" : "").append("\n");
        } catch (Exception e) { Log.w(TAG, "appendRam: " + e); }
    }
    private static void appendStorage(StringBuilder sb, String label, File dir) {
        try {
            StatFs s = new StatFs(dir.getAbsolutePath());
            long free = s.getAvailableBytes(), total = s.getTotalBytes();
            sb.append(label).append(": свободно ").append(mb(free)).append(" из ").append(mb(total)).append("\n");
        } catch (Exception e) { Log.w(TAG, label + ": " + e); }
    }
    private static String mb(long bytes) {
        return String.format(java.util.Locale.US, "%.0f МБ", bytes / 1024.0 / 1024.0);
    }
}

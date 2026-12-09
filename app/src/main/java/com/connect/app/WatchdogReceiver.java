package com.connect.app;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.*;
import android.os.*;
import android.util.Log;
public class WatchdogReceiver extends BroadcastReceiver {
    private static final String TAG = "Connect.Watchdog";
    private static final String ACTION_ALARM = "com.connect.app.WATCHDOG_ALARM";
    private static final int ALARM_CODE = 0xC0DE;
    private static final long ALARM_INTERVAL = 60 * 1000L; // было 3 мин - резервная сеть чаще ловит падения
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        Log.d(TAG, "onReceive: " + action);
        if ("com.connect.app.RESTART_SSHD".equals(action)) {
            if (SshdService.isRunning(ctx)) reviveSshd(ctx);
            return;
        }
        if (!FrpService.shouldRun(ctx)) return;
        reviveFrp(ctx);
        if (SshdService.isRunning(ctx)) reviveSshd(ctx);
        scheduleAlarm(ctx);
        // Только ACTION_BOOT_COMPLETED: LOCKED_BOOT_COMPLETED приходит до разблокировки,
        // где и /sdcard, и SharedPreferences недоступны (receiver не directBootEnabled).
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            new Thread(new Runnable() { public void run() {
                try { Thread.sleep(60000); } catch (Exception ignored) {}
                new SelfInit(ctx).run(new SelfInit.Callback() {
                    public void onLog(String m) { Log.d(TAG, m); }
                    public void onSuccess() { Log.i(TAG, "Boot init ok"); }
                    public void onError(String m) { Log.w(TAG, m); }
                });
            }}, "boot-init").start();
        }
    }
    public static void reviveFrp(Context ctx) {
        try {
            Intent s = new Intent(ctx, FrpService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(s);
            else ctx.startService(s);
        } catch (Exception e) { Log.e(TAG, "reviveFrp: " + e); }
    }
    public static void reviveSshd(Context ctx) {
        try {
            Intent s = new Intent(ctx, SshdService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(s);
            else ctx.startService(s);
        } catch (Exception e) { Log.e(TAG, "reviveSshd: " + e); }
    }
    public static void scheduleAlarm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = getPI(ctx);
        am.cancel(pi);
        long trigger = SystemClock.elapsedRealtime() + ALARM_INTERVAL;
        if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
        } else {
            // setInexactRepeating в Doze уходит на минуты/десятки минут и будит только на окне
            // обслуживания. setAndAllowWhileIdle не требует SCHEDULE_EXACT_ALARM (ограничен
            // ~9 минутами в idle) и надёжнее, чем вообще без точных будильников.
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
        }
    }
    public static void cancelAlarm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(getPI(ctx));
    }
    private static PendingIntent getPI(Context ctx) {
        Intent i = new Intent(ACTION_ALARM); i.setPackage(ctx.getPackageName());
        return PendingIntent.getBroadcast(ctx, ALARM_CODE, i,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}

package com.connect.app;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.*;
import android.os.*;
import android.util.Log;
/**
 * Широковещательный «будильщик»: alarm, загрузка, подключение питания, разблокировка,
 * замена пакета. Живёт в отдельном процессе :guard (см. манифест), поэтому срабатывает и
 * тогда, когда основной процесс убит или завис в краш-цикле.
 */
public class WatchdogReceiver extends BroadcastReceiver {
    private static final String TAG = "Connect.Watchdog";
    static final String ACTION_ALARM = "com.connect.app.WATCHDOG_ALARM";
    static final int ALARM_CODE = 0xC0DE;
    private static final long ALARM_INTERVAL = 60 * 1000L; // было 3 мин - резервная сеть чаще ловит падения
    @Override
    public void onReceive(Context ctx, Intent intent) {
        CrashGuard.install(ctx);
        String action = intent != null ? intent.getAction() : null;
        Log.d(TAG, "onReceive: " + action);
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action);
        try {
            // Guard.check сам решает, что поднимать (по флагам Wanted), и переставляет будильник
            // с джобой. Если ничего не запрошено — он ничего не трогает, только пишет диагностику.
            Guard.check(ctx, boot ? "boot" : action);
            if (boot) Guard.schedule(ctx);   // будильники AlarmManager перезагрузку НЕ переживают
        } catch (Exception e) { Log.e(TAG, "check: " + e); }
        if (boot) {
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

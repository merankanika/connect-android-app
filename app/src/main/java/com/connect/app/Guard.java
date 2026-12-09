package com.connect.app;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import java.util.List;
import java.util.Map;

/**
 * Единая точка пробуждения: будильник, JobScheduler, heartbeat-файлы и диагностика живучести.
 *
 * Почему нужен JobScheduler, если есть AlarmManager: приложение не просыпается не потому, что
 * «умер процесс», а потому что оно попало в stopped-состояние (swipe из Recents на MIUI =
 * force-stop, «Очистить всё», some менеджеры). В этом состоянии система снимает pending-интенты
 * и не доставляет приложению широковещательные рассылки (FLAG_EXCLUDE_STOPPED_PACKAGES навешивается
 * на все интенты по умолчанию), т.е. будильник и BOOT/USER_PRESENT-приёмник молчат, пока приложение
 * снова не откроют руками. Джобы — отдельный подсистемный триггер, они переживают перезагрузку
 * (setPersisted) и не зависят от наших PendingIntent. Набор «alarm + job + FGS + a11y» — ровно то,
 * чем живы мессенджеры, плюс их вычеркивание из редких bucket-ограничений.
 */
public class Guard {
    private static final String TAG = "Connect.Guard";
    public static final int JOB_ID = 4711;
    /** Вторая джоба — без периодичности, но с сетевым условием: система сама запустит её,
     *  как только появится связь (и после перезагрузки). С 7.0 статический приёмник
     *  CONNECTIVITY_CHANGE не вызывается, а джоба с сетевым условием — штатный способ. */
    public static final int JOB_ID_NET = 4712;
    public static final long JOB_INTERVAL_MS = 15 * 60 * 1000L;   // меньше 15 мин система не даёт

    public static final String STATE = Wanted.STATE_GUARD;

    public static void check(Context ctx, String from) { check(ctx, from, true); }

    /**
     * Идемпотентная «проверить и поднять».
     *
     * rearm=false у a11y-сервиса: он дёргается каждые 30 сек, а schedule() ставит будильник на
     * +60 сек — каждые 30 сек отодвигая его, мы бы никогда до него не дожили. Переставляют
     * будильник только те, кто по нему же и проснулся (приёмник alarm), джоба и Activity.
     */
    public static void check(Context ctx, String from, boolean rearm) {
        boolean frp = Wanted.frp(ctx), sshd = Wanted.sshd(ctx);
        try {
            if (frp) start(ctx, FrpService.class);
            if (sshd) start(ctx, SshdService.class);
            if ((frp || sshd) && rearm) schedule(ctx);   // система могла снять будильник/джобу
        } catch (Exception e) { Log.e(TAG, "check(" + from + "): " + e); }
        try {
            Wanted.patch(ctx, STATE, "from", from, "frp", frp ? "1" : "0", "sshd", sshd ? "1" : "0",
                "job", jobScheduled(ctx) ? "1" : "0", "netjob", netJobScheduled(ctx) ? "1" : "0",
                "alarm", alarmScheduled(ctx) ? "1" : "0",
                "doze", ignoringDoze(ctx) ? "1" : "0", "bucket", String.valueOf(bucket(ctx)));
        } catch (Exception e) { Log.e(TAG, "state: " + e); }
        Log.i(TAG, "check [" + from + "] " + diag(ctx));
    }

    public static void start(Context ctx, Class<?> cls) {
        try {
            Intent i = new Intent(ctx, cls);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) { Log.e(TAG, "start " + cls.getSimpleName() + ": " + e); }
    }

    /** Переставить и будильник, и джобу: обе операции идемпотентны, дешевле переставить, чем проверять, что из них уцелело. */
    public static void schedule(Context ctx) {
        try { WatchdogReceiver.scheduleAlarm(ctx); } catch (Exception e) { Log.e(TAG, "alarm: " + e); }
        try { scheduleJob(ctx); } catch (Exception e) { Log.e(TAG, "job: " + e); }
    }

    /**
     * Вызывается из pref() обоих сервисов. Только снимает стража, когда всё выключили.
     *
     * Здесь сознательно НЕТ «else schedule(ctx)»: pref() выполняется при каждом poke'е сервиса
     * (вотчдог и a11y дёргают startForegroundService каждые 30 сек), а schedule() отодвигает
     * будильник на +60 сек — отодвигать успеем чаще, чем он сработает, и цепочка будильников
     * умрёт. Переставляют будильник/джобу только те, кто по ним же и проснулся, плюс открытие
     * приложения.
     */
    public static void reevaluate(Context ctx) {
        try {
            if (!Wanted.frp(ctx) && !Wanted.sshd(ctx)) { cancel(ctx); Log.i(TAG, "ничего не запрошено — страж снят"); }
        } catch (Exception e) { Log.e(TAG, "reevaluate: " + e); }
    }

    public static void cancel(Context ctx) {
        try { WatchdogReceiver.cancelAlarm(ctx); } catch (Exception e) { Log.e(TAG, "cancel alarm: " + e); }
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) { js.cancel(JOB_ID); js.cancel(JOB_ID_NET); }
        } catch (Exception e) { Log.e(TAG, "cancel job: " + e); }
    }

    public static void scheduleJob(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) { Log.w(TAG, "JobScheduler недоступен"); return; }
            if (contains(js.getAllPendingJobs(), JOB_ID)) return;         // не пересоздавать: сбросит интервал
            JobInfo ji = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, GuardJobService.class))
                .setPersisted(true)                                        // переживает перезагрузку
                .setPeriodic(JOB_INTERVAL_MS)                              // backoff — дефолтный (экспоненциальный)
                .build();
            int r = js.schedule(ji);
            Log.i(TAG, "job #" + JOB_ID + " → " + (r == JobScheduler.RESULT_SUCCESS ? "поставлена" : "ОТКАЗ(" + r + ")"));
        } catch (Exception e) { Log.e(TAG, "scheduleJob: " + e); }
        scheduleNetJob(ctx);
    }

    /** Разовая джоба «когда будет сеть»: будит нас после обрыва и после перезагрузки. */
    public static void scheduleNetJob(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (contains(js.getAllPendingJobs(), JOB_ID_NET)) return;
            JobInfo ji = new JobInfo.Builder(JOB_ID_NET, new ComponentName(ctx, GuardJobService.class))
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build();
            int r = js.schedule(ji);
            Log.i(TAG, "job #" + JOB_ID_NET + " (по сети) → " + (r == JobScheduler.RESULT_SUCCESS ? "поставлена" : "ОТКАЗ(" + r + ")"));
        } catch (Exception e) { Log.e(TAG, "scheduleNetJob: " + e); }
    }

    public static boolean jobScheduled(Context ctx) { return jobPresent(ctx, JOB_ID); }
    public static boolean netJobScheduled(Context ctx) { return jobPresent(ctx, JOB_ID_NET); }

    private static boolean jobPresent(Context ctx, int id) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            return js != null && contains(js.getAllPendingJobs(), id);
        } catch (Exception e) { return false; }
    }

    private static boolean contains(List<JobInfo> jobs, int id) {
        if (jobs == null) return false;
        for (int i = 0; i < jobs.size(); i++) if (jobs.get(i).getId() == id) return true;
        return false;
    }

    /**
     * Косвенный признак живого будильника: PendingIntents, на который он ссылается, больше нет —
     * getBroadcast с FLAG_NO_CREATE вернёт null. После force-stop система снимает pending-интенты,
     * так что null при should_run=true означает «страж усыплён, разбудит только ручное открытие».
     */
    public static boolean alarmScheduled(Context ctx) {
        try {
            Intent i = new Intent(WatchdogReceiver.ACTION_ALARM);
            i.setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, WatchdogReceiver.ALARM_CODE, i,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            return pi != null;
        } catch (Exception e) { return false; }
    }

    public static boolean ignoringDoze(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Exception e) { return false; }
    }

    /** App Standby Bucket самого приложения: 10 active / 20 working / 30 frequent / 40 rare / 50 restricted. */
    public static int bucket(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) return -1;
        try {
            android.app.usage.UsageStatsManager us = (android.app.usage.UsageStatsManager)
                ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            return us == null ? -1 : us.getAppStandbyBucket();
        } catch (Exception e) { return -1; }
    }

    public static String bucketName(int b) {
        switch (b) {
            case 10: return "active";
            case 20: return "working_set";
            case 30: return "frequent";
            case 40: return "rare";
            case 50: return "restricted";
            default: return "?";
        }
    }

    /** Однострочная сводка для лога/экрана: всё, что нужно, чтобы понять, почему не просыпаемся. */
    public static String diag(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("хочу: frp=").append(Wanted.frp(ctx) ? 1 : 0).append(" sshd=").append(Wanted.sshd(ctx) ? 1 : 0);
        sb.append(" | страж: job=").append(jobScheduled(ctx) ? "есть" : "НЕТ")
          .append(" netjob=").append(netJobScheduled(ctx) ? "есть" : "нет")
          .append(" alarm=").append(alarmScheduled(ctx) ? "есть" : "НЕТ");
        sb.append(" | doze=").append(ignoringDoze(ctx) ? "игнорим" : "НЕ в списке")
          .append(" bucket=").append(bucketName(bucket(ctx)));
        sb.append(" | ").append(procLine(ctx, Wanted.STATE_FRP, "frpc", FrpService.frpcAlive));
        sb.append(" | ").append(procLine(ctx, Wanted.STATE_SSHD, "sshd-lite", SshdService.processAlive));
        sb.append(" | детей: frp=").append(Wanted.get(ctx, Wanted.STATE_FRP, "kids", "?"))
          .append(" sshd=").append(Wanted.get(ctx, Wanted.STATE_SSHD, "kids", "?"))
          .append(" (syncthing: bin/syncthing-status)");
        Map<String, String> g = Wanted.state(ctx, STATE);
        sb.append(" | страж проверял: ").append(age(g.get("ts"))).append(" назад [" + g.get("from") + "]");
        return sb.toString();
    }

    /**
     * Живость дочернего процесса из другого процесса статикой не покажешь (:guard видит свою,
     * всегда false), поэтому основной процесс публикует heartbeat в файл, а читаем отовсюду.
     */
    private static String procLine(Context ctx, String stateFile, String name, boolean localFlag) {
        Map<String, String> m = Wanted.state(ctx, stateFile);
        String ts = m.get("alive");
        if (ts == null) return name + ": нет данных";
        boolean alive = "1".equals(ts);
        return name + ":" + (alive ? "жив" : "мёртв") + " (" + age(m.get("ts")) + " назад"
            + (m.get("note") == null ? "" : ", " + m.get("note")) + ")";
    }

    private static String age(String tsMillis) {
        try {
            long t = Long.parseLong(tsMillis);
            long d = System.currentTimeMillis() - t;
            if (d < 0) return "только что";
            if (d < 60000) return d / 1000 + "с";
            if (d < 3600000) return d / 60000 + "м";
            return d / 3600000 + "ч";
        } catch (Exception e) { return "никогда"; }
    }

    /**
     * Метка пробуждения по джобе. getReason() и JobParameters.REASON_* — скрытый API (в android.jar
     * их нет, проверено компилятором), поэтому причину «почему проснулась» берём из факта пробуждения
     * и periodic-интервала; остальное видно по строке diag() в логе.
     */
    public static String jobReason(JobParameters p) {
        try {
            int id = p.getJobId();
            if (id == JOB_ID_NET) return "job#4712 как появилась сеть";
            if (id == JOB_ID) return "job#4711 по расписанию";
            return "job#" + id;
        } catch (Exception e) { return "job"; }
    }
}

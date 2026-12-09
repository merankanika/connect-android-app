package com.connect.app;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

/**
 * Periodic job (15 мин, setPersisted) — независимый от наших PendingIntent триггер пробуждения.
 * Работает в процессе :guard (см. манифест), поэтому просыпается даже когда основной процесс
 * убит LMK/phantom-killer'ом или завис в краш-цикле.
 */
public class GuardJobService extends JobService {
    private static final String TAG = "Connect.GuardJob";

    @Override public boolean onStartJob(JobParameters p) {
        Log.i(TAG, "джоба #" + p.getJobId() + ": " + Guard.jobReason(p));
        Guard.check(this, "job:" + Guard.jobReason(p));   // check(...) уже переставляет будильник и джобу
        return false;   // асинхронной работы нет: check() сам всё раскидывает по потокам
    }

    @Override public boolean onStopJob(JobParameters p) {
        Log.w(TAG, "джобу сняли/прервали, прошу перепланировать");
        return true;    // true = JobScheduler поставит её заново по backoff-критерию
    }
}

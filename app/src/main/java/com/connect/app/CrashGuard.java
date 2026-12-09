package com.connect.app;
import android.content.Context;
import android.os.Process;
import android.util.Log;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Глобальный обработчик необработанных исключений.
 *
 * Без него падение потока уходит в logcat и след простывает: «приложение само перезапустилось,
 * но почему — неизвестно». С ним стек пишется в files/crash.log (он попадает и в «💾 лог»),
 * а страж перед смертью переставляется, чтобы краш не совпал с «и будильника больше нет».
 *
 * Ставится во всех процессах (:guard тоже) и обязательно вызывает прежнего обработчика —
 * иначе Android не убьёт процесс, а зависнет в полуживом состоянии.
 */
public class CrashGuard {
    private static final String TAG = "Connect.Crash";
    public static final String FILE = "crash.log";
    private static Thread.UncaughtExceptionHandler prev;
    private static boolean installed;

    public static synchronized void install(final Context ctx) {
        if (installed) return;
        installed = true;
        prev = Thread.getDefaultUncaughtExceptionHandler();
        final Context app = ctx.getApplicationContext();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try { record(app, t, e); } catch (Exception ignored) {}
                try { Guard.schedule(app); } catch (Exception ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
                else { Process.killProcess(Process.myPid()); System.exit(2); }
            }
        });
    }

    private static void record(Context ctx, Thread t, Throwable e) {
        File f = Wanted.inFiles(ctx, FILE);
        PrintWriter pw = null;
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            String stack = sw.toString();
            if (stack.length() > 6000) stack = stack.substring(0, 6000) + "\n… стек обрезан";
            pw = new PrintWriter(new FileWriter(f, true));
            pw.println("=== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(System.currentTimeMillis()))
                + " pid=" + Process.myPid() + " thr=" + t.getName() + " ===");
            pw.println(stack.trim());
            pw.flush();
        } catch (Exception ex) { Log.e(TAG, "record: " + ex); }
        finally { if (pw != null) pw.close(); }
        Log.e(TAG, "необработанное исключение в " + t.getName() + ": " + e, e);
    }

    /** Сколько записей и что упало последний раз — для лога/экрана. */
    public static String summary(Context ctx) {
        File f = Wanted.inFiles(ctx, FILE);
        if (!f.exists()) return "крашей не было";
        BufferedReader br = null;
        int n = 0; String last = "";
        try {
            br = new BufferedReader(new FileReader(f));
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("=== ")) { n++; last = l; }
                else if (n > 0 && l.trim().length() > 0 && last.indexOf(" → ") < 0) last += " → " + l.trim();
            }
        } catch (Exception e) { return "crash.log: " + e; }
        finally { if (br != null) try { br.close(); } catch (IOException ignored) {} }
        if (last.length() > 220) last = last.substring(0, 220) + "…";
        return "крашей: " + n + ", последний: " + last.replace("=== ", "");
    }

    /** Хвост crash.log — в сохраняемый лог, чтобы разбираться без logcat и без adb. */
    public static String tail(Context ctx, int maxChars) {
        File f = Wanted.inFiles(ctx, FILE);
        if (!f.exists()) return "нет записей";
        try {
            byte[] buf = new byte[(int) Math.min(f.length(), maxChars)];
            RandomAccessFile ra = new RandomAccessFile(f, "r");
            ra.seek(Math.max(0, f.length() - buf.length));
            ra.readFully(buf); ra.close();
            return new String(buf, "UTF-8");
        } catch (Exception e) { return "не читается: " + e; }
    }

    public static void clear(Context ctx) {
        try { if (!Wanted.inFiles(ctx, FILE).delete()) Log.w(TAG, "crash.log не удалился"); } catch (Exception ignored) {}
    }
}

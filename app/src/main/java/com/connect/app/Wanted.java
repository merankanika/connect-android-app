package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;
import java.util.HashMap;
import java.util.Map;

/**
 * kv-файлы в данных приложения: флаги «пользователь хочет, чтобы это работало» и
 * state-снимки процессов.
 *
 * Зачем файлы, а не SharedPreferences: WatchdogReceiver, GuardJobService и
 * AccessibilityService живут в процессе :guard, а SharedPreferences между процессами одного uid
 * НЕ синхронизируются — каждый процесс держит свой кэш в памяти, и страж мог вечно читать
 * should_run=false. Файл перечитывается с диска при каждом обращении; запись — temp+rename
 * (rename атомарен), читающий никогда не увидит половину файла.
 *
 * Если файла с флагами нет (первый запуск после апгрейда на v36) — откат на SharedPreferences.
 */
public class Wanted {
    private static final String TAG = "Connect.Wanted";
    public static final String FRP = "frp", SSHD = "sshd";
    /** Состояние основных процессов — пишет основной процесс, читает страж/UI. */
    public static final String STATE_FRP = "state.frp", STATE_SSHD = "state.sshd", STATE_GUARD = "state.guard";

    private static File flags(Context ctx) { return new File(ctx.getFilesDir(), "connect.wanted"); }

    public static File inFiles(Context ctx, String name) { return new File(ctx.getFilesDir(), name); }

    public static void setFlag(Context ctx, String key, boolean v) {
        File f = flags(ctx);
        try {
            Map<String, String> m = read(f);
            m.put(key, v ? "1" : "0");
            m.put("ts", String.valueOf(System.currentTimeMillis()));
            write(f, m);
        } catch (Exception e) { Log.e(TAG, "set " + key + ": " + e); }
    }

    /** null — ключа нет (файла ещё нет либо в нём нет этой записи). */
    private static Boolean flag(Context ctx, String key) {
        try {
            String v = read(flags(ctx)).get(key);
            return v == null ? null : Boolean.valueOf("1".equals(v));
        } catch (Exception e) { Log.e(TAG, "flag " + key + ": " + e); return null; }
    }

    public static boolean frp(Context ctx) {
        Boolean v = flag(ctx, FRP);
        return v != null ? v.booleanValue() : FrpService.shouldRun(ctx);
    }

    public static boolean sshd(Context ctx) {
        Boolean v = flag(ctx, SSHD);
        return v != null ? v.booleanValue() : SshdService.isRunning(ctx);
    }

    /** Добавить/заменить несколько ключей в state-файле, не трогая остальные. */
    public static void patch(Context ctx, String name, String... kv) {
        try {
            File f = inFiles(ctx, name);
            Map<String, String> m = read(f);
            for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
            m.put("ts", String.valueOf(System.currentTimeMillis()));
            write(f, m);
        } catch (Exception e) { Log.e(TAG, "patch " + name + ": " + e); }
    }

    public static Map<String, String> state(Context ctx, String name) {
        try { return read(inFiles(ctx, name)); } catch (Exception e) { return new HashMap<String, String>(); }
    }

    public static String get(Context ctx, String name, String key, String def) {
        try {
            String v = state(ctx, name).get(key);
            return v == null || v.length() == 0 ? def : v;
        } catch (Exception e) { return def; }
    }

    public static Map<String, String> read(File f) {
        Map<String, String> m = new HashMap<String, String>();
        BufferedReader br = null;
        try {
            if (!f.exists()) return m;
            br = new BufferedReader(new FileReader(f));
            String l;
            while ((l = br.readLine()) != null) {
                int i = l.indexOf('=');
                if (i > 0) m.put(l.substring(0, i), l.substring(i + 1));
            }
        } catch (Exception e) { Log.e(TAG, "read " + f.getName() + ": " + e); }
        finally { if (br != null) try { br.close(); } catch (IOException ignored) {} }
        return m;
    }

    /** Полная перезапись kv-файла: temp + rename. */
    public static synchronized void write(File f, Map<String, String> m) {
        try {
            // temp с pid: файл пишут и основной процесс, и :guard — общий tmp-наконечник дал бы
            // гонку двух писателей в один и тот же файл.
            File tmp = new File(f.getAbsolutePath() + ".tmp." + android.os.Process.myPid());
            PrintWriter pw = new PrintWriter(new FileWriter(tmp));
            for (Map.Entry<String, String> e : m.entrySet()) pw.println(e.getKey() + "=" + e.getValue());
            pw.flush(); pw.close();
            if (!tmp.renameTo(f)) { copyFile(tmp, f); if (!tmp.delete()) tmp.deleteOnExit(); }
        } catch (Exception e) { Log.e(TAG, "write " + f.getName() + ": " + e); }
    }

    private static void copyFile(File src, File dst) throws IOException {
        InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst);
        byte[] b = new byte[4096]; int r;
        while ((r = in.read(b)) != -1) out.write(b, 0, r);
        out.close(); in.close();
    }
}

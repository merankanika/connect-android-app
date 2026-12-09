package com.connect.app;
import android.content.Context; import android.content.Intent;
import android.provider.Settings;
import android.util.Log;
import java.io.*;

/**
 * «Разрешающие» настройки, которые приложение самому себе без root/ADB выставить не может:
 * whitelist в Doze, appops RUN_ANY_IN_BACKGROUND, принудительный active standby bucket,
 * отключение phantom process killer.
 *
 * Два пути:
 *  - root (TVBox): применяем сами через su прямо из ⚡ INIT, по каждой команде отдельный статус;
 *  - без root (Redmi/MIUI): генерируем init_connect.sh в /sdcard/Documents/Connect/ — его один раз
 *    прогоняют командой `adb shell sh <путь>`. Все эти команды доступны uid shell, root не нужен.
 *
 * Важно про phantom-процессы: лимит живёт в DeviceConfig (namespace activity_manager), а не в
 * Settings.Global — запись «max_phantom_processes» в Global молча не делала ничего. Синхронизация
 * DeviceConfig периодически возвращает дефолт, поэтому рядом ставится device_config_sync_disabled.
 */
public class Hardening {
    private static final String TAG = "Connect.Hardening";
    public static final String SCRIPT_NAME = "init_connect.sh";

    /** Команды в том виде, в каком их исполняет shell; $PKG подставляется на лету. */
    private static String[] cmds(String pkg) {
        return new String[] {
            "dumpsys deviceidle whitelist +" + pkg,
            "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow",
            "am set-standby-bucket " + pkg + " active",
            "settings put global app_standby_enabled 0",
            "settings put global settings_enable_monitor_phantom_procs false",
            "device_config put activity_manager max_phantom_processes 2147483644",
            "device_config put global_device_config device_config_sync_disabled true",
        };
    }

    public static String script(String pkg) {
        String[] c = cmds(pkg);
        StringBuilder sb = new StringBuilder();
        sb.append("#!/system/bin/sh\n")
          .append("# Connect — вывод приложения из-под Doze / appops / standby-ограничений.\n")
          .append("# Один раз с компьютера:  adb shell sh /sdcard/Documents/Connect/").append(SCRIPT_NAME).append("\n")
          .append("# С root на телефоне:     su 0 sh /sdcard/Documents/Connect/").append(SCRIPT_NAME).append("\n")
          .append("PKG=").append(pkg).append("\n");
        for (int i = 0; i < c.length; i++) {
            sb.append("echo '-> ").append(label(c[i])).append("'\n");
            sb.append(c[i].replace(pkg, "$PKG")).append(" 2>&1 | head -2\n");
        }
        sb.append("echo 'проверка: am get-standby-bucket → 10 означает active'\n");
        sb.append("am get-standby-bucket $PKG\n");
        sb.append("echo 'если 40/50 — MIUI перетерла: автозапуск + без ограничений в её настройках'\\n");
        return sb.toString();
    }

    /** Пишет скрипт в папку конфигов; null — не удалось. */
    public static File writeScript(Context ctx) {
        try {
            File f = new File(ConfigReader.getConfigDir(), SCRIPT_NAME);
            PrintWriter pw = new PrintWriter(new FileWriter(f));
            pw.print(script(ctx.getPackageName()));
            pw.flush(); pw.close();
            f.setExecutable(true, false);
            Log.i(TAG, "скрипт: " + f.getAbsolutePath());
            return f;
        } catch (Exception e) { Log.e(TAG, "writeScript: " + e); return null; }
    }

    /**
     * Применяет всё через su. Возвращает число успешных команд (0 — root недоступен либо команды
     * отвергнуты: тогда остаётся вариант с ADB и сгенерированным скриптом).
     */
    public static int applyViaRoot(Context ctx, SelfInit.Callback cb) {
        String[] prefix = findSu(ctx);
        File f = writeScript(ctx);
        if (prefix == null) {
            cb.onLog("○ root не найден — ограничения снимаются одной командой с компьютера:");
            cb.onLog("  adb shell sh " + (f == null ? "/sdcard/Documents/Connect/" + SCRIPT_NAME : f.getAbsolutePath()));
            return 0;
        }
        int ok = 0;
        String[] c = cmds(ctx.getPackageName());
        for (int i = 0; i < c.length; i++) {
            String[] argv = new String[prefix.length + 1];
            System.arraycopy(prefix, 0, argv, 0, prefix.length);
            argv[prefix.length] = c[i];
            R r = exec(argv);
            if (r != null && r.exit == 0 && r.out.indexOf("Permission denial") < 0 && r.out.indexOf("not found") < 0) {
                ok++; cb.onLog("  ✓ " + label(c[i]));
            } else {
                cb.onLog("  × " + label(c[i]) + (r == null ? "" : " → " + brief(r.out)));
            }
        }
        cb.onLog(ok > 0 ? "✓ снято ограничений: " + ok + " из " + c.length : "○ ни одна команда не прошла — нужен ADB-скрипт");
        cb.onLog("  проверка: " + verify(ctx));
        return ok;
    }

    /** Перебор синтаксисов su (на TVBox свой): ищем тот, где `true` реально выполняется. */
    private static String[] findSu(Context ctx) {
        String[][] variants = {
            { "su", "0", "sh", "-c", "id -u" },
            { "su", "-c", "id -u" },
            { "su", "root", "sh", "-c", "id -u" },
            { "su", "0", "-c", "id -u" },
        };
        for (int i = 0; i < variants.length; i++) {
            R r = exec(variants[i]);
            if (r != null && r.exit == 0 && r.out.trim().startsWith("0")) {
                String[] p = new String[variants[i].length - 1];   // без последней команды
                System.arraycopy(variants[i], 0, p, 0, p.length);
                Log.i(TAG, "su подходит: " + java.util.Arrays.toString(p));
                return p;
            }
        }
        return null;
    }

    /**
     * Что уже сделано и что человек может включить САМ, без ADB и root. Список печатается
     * в лог при открытии приложения и когда ⚡ INIT не смог ничего сделать: ориентироваться
     * на «что пишет приложение» честнее, чем на «что я думаю про настройку системы».
     */
    public static String[] noAdbChecklist(Context ctx) {
        java.util.List<String> l = new java.util.ArrayList<String>();
        l.add("живучесть без ADB/root:");
        l.add((Guard.ignoringDoze(ctx) ? "  ✓ " : "  ✗ ") + "батарея: «без ограничений»"
            + (Guard.ignoringDoze(ctx) ? "" : " → Настройки → Батарея → Списки приложений → Connect → Без ограничений"));
        l.add((SelfInit.canWriteGlobal(ctx) ? "  ✓ " : "  ○ ") + "WRITE_SECURE_SETTINGS"
            + (SelfInit.canWriteGlobal(ctx) ? "" : " → в MIUI: Приложения → Разрешения → Другое → «Изменение системных настроек» для Connect (если пункт есть), иначе нужен adb один раз"));
        int b = Guard.bucket(ctx);
        l.add((b <= 20 ? "  ✓ " : "  ✗ ") + "App Standby bucket = " + Guard.bucketName(b)
            + (b <= 20 ? "" : " → открывай Connect раз в 2-3 дня: система держает активные приложения в верхних группах"));
        l.add((Guard.jobScheduled(ctx) ? "  ✓ " : "  ✗ ") + "джоба по расписанию (15 мин)");
        l.add((Guard.netJobScheduled(ctx) ? "  ✓ " : "  ○ ") + "джоба «как появится сеть»");
        l.add((Guard.alarmScheduled(ctx) ? "  ✓ " : "  ✗ ") + "будильник стража (60 сек)");
        int procs = selfProcessCount();
        l.add((procs > 20 ? "  ✗ " : "  ✓ ") + "своих процессов сейчас: " + (procs < 0 ? "не известно" : String.valueOf(procs))
            + " из ~32 — лимит Android 12 на «phantom»-процессы считается по cgroup, не по родителю");
        l.add("    (nohup и двойной fork от него не спасают; поднять лимит можно только WRITE_SECURE_SETTINGS или shell)");
        l.add("  ○ MIUI «Автозапуск» и «Контроль фоновой активности → без ограничений» — программно не читаются, проверь руками");
        return l.toArray(new String[l.size()]);
    }

    /**
     * Сколько процессов крутится с нашим uid — это и есть расход по лимиту «phantom processes».
     * Считаем по /proc, а не по родителям: Android 12 (PhantomProcessList) вытаскивает списки
     * из cgroup приложения, то есть перепривязка к init (nohup/двойной fork) от лимита не спасает.
     * Чужие uid читаются через SELinux-ограничение и молча пропускаются — остаются только наши.
     */
    public static int selfProcessCount() {
        int me = android.os.Process.myPid();
        int uid = android.os.Process.myUid();
        File[] pids = new File("/proc").listFiles();
        if (pids == null) return -1;
        int n = 0;
        for (File d : pids) {
            String nm = d.getName();
            if (nm.length() == 0 || !Character.isDigit(nm.charAt(0))) continue;
            int pid;
            try { pid = Integer.parseInt(nm); } catch (Exception e) { continue; }
            if (pid == me) continue;
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(new File(d, "status")));
                String l;
                while ((l = br.readLine()) != null) {
                    if (l.startsWith("Uid:")) {
                        String[] f = l.split("\\s+");
                        if (f.length > 1 && Integer.parseInt(f[1]) == uid) n++;
                        break;
                    }
                }
            } catch (Exception ignored) {
            } finally { if (br != null) try { br.close(); } catch (IOException ignored) {} }
        }
        return n;
    }

    /** Пряник: экран MIUI с автозапуском/разрешениями приложения. false — такого экрана нет (не MIUI). */
    public static boolean openMiuiPermissionEditor(Context ctx) {
        try {
            Intent i = new Intent("miui.intent.action.APP_PERM_EDITOR");
            i.setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity");
            i.putExtra("extra_pkgname", ctx.getPackageName());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            Log.i(TAG, "miui perm editor нет: " + e.getMessage()); return false;
        }
    }

    /** Что действительно удалось — по признакам, которые видно без root. */
    public static String verify(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("doze=").append(Guard.ignoringDoze(ctx) ? "игнорируемся" : "ОГРАНИЧЕН");
        sb.append(" bucket=").append(Guard.bucketName(Guard.bucket(ctx)));
        sb.append(" phantom=").append(phantomOff(ctx) ? "выключен" : "включён/неизвестно");
        sb.append(" job=").append(Guard.jobScheduled(ctx) ? "есть" : "НЕТ");
        sb.append(" alarm=").append(Guard.alarmScheduled(ctx) ? "есть" : "НЕТ");
        return sb.toString();
    }

    private static boolean phantomOff(Context ctx) {
        try {
            String v = Settings.Global.getString(ctx.getContentResolver(), "settings_enable_monitor_phantom_procs");
            return "false".equals(v);
        } catch (Exception e) { return false; }
    }

    private static String label(String cmd) {
        if (cmd.indexOf("deviceidle whitelist") >= 0) return "Doze whitelist";
        if (cmd.indexOf("RUN_ANY_IN_BACKGROUND") >= 0) return "appops: фоновый запуск разрешён";
        if (cmd.indexOf("RUN_IN_BACKGROUND") >= 0) return "appops: фоновые задачи разрешены";
        if (cmd.indexOf("set-standby-bucket") >= 0) return "standby bucket=active";
        if (cmd.indexOf("app_standby_enabled") >= 0) return "app_standby_enabled=0";
        if (cmd.indexOf("monitor_phantom_procs") >= 0) return "phantom process killer off";
        if (cmd.indexOf("max_phantom_processes") >= 0) return "лимит phantom-процессов снят";
        if (cmd.indexOf("device_config_sync_disabled") >= 0) return "DeviceConfig не перезапишет лимит";
        return cmd;
    }

    private static class R { int exit; String out; R(int e, String o) { exit = e; out = o; } }

    /**
     * su может показать свой запрос и зависнуть, а `dumpsys deviceidle` на некоторых прошивках не
     * возвращается — отсюда таймаут. Без него нажатие ⚡ INIT подвешивает поток инициализации
     * (а с ним и весь отчёт пользователю) на неопределённое время.
     */
    private static R exec(String[] argv) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
            final Process fp = p;
            Thread killer = new Thread(new Runnable() { public void run() {
                try { Thread.sleep(EXEC_TIMEOUT_MS); } catch (InterruptedException e) { return; }
                try { fp.destroy(); } catch (Exception ignored) {}
            }}, "hardening-timeout");
            killer.setDaemon(true); killer.start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append("\n");
            int e = p.waitFor();
            return new R(e, sb.toString());
        } catch (Exception ex) { Log.e(TAG, "exec " + argv[0] + ": " + ex); return null; }
        finally { if (p != null) try { p.destroy(); } catch (Exception ignored) {} }
    }
    private static final long EXEC_TIMEOUT_MS = 20000L;

    private static String brief(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }
}

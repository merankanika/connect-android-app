package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;

/** Готовит busybox (ls/grep/awk/nc/...) и наши команды myip/sysinfo для SSH-шелла. */
public class BusyboxSetup {
    private static final String TAG = "Connect.Busybox";
    // Бампается при любом изменении логики ниже - тогда провижининг переезжает на новую версию
    // даже для уже установленного приложения, а не остаётся с устаревшим содержимым навсегда.
    private static final String SETUP_VERSION = "4";

    /** Путь к папке с applet-симлинками busybox и нашими скриптами, уже готовой для добавления в PATH. */
    public static File ensureInstalled(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        File marker = new File(bin, ".installed");
        if (marker.exists() && SETUP_VERSION.equals(readFirstLine(marker))) return bin;
        Log.i(TAG, "ensureInstalled: начинаю установку (bin=" + bin + ")");
        bin.mkdirs();
        boolean busyboxOk = installBusybox(ctx, bin);
        // myip/sysinfo - чистый Java-код, не зависит от busybox: пишем их независимо,
        // чтобы неудача с applet'ами не лишала нас хотя бы этих двух команд.
        boolean scriptsOk = false;
        try { writeScripts(bin); scriptsOk = true; }
        catch (Exception e) { Log.e(TAG, "writeScripts: " + e); }
        Log.i(TAG, "ensureInstalled: busybox=" + busyboxOk + " myip/sysinfo=" + scriptsOk);
        if (busyboxOk && scriptsOk) {
            try { FileWriter fw = new FileWriter(marker); fw.write(SETUP_VERSION + "\n"); fw.close(); }
            catch (Exception e) { Log.e(TAG, "marker write: " + e); }
        } // иначе маркер НЕ пишем - следующий запуск повторит попытку
        return bin;
    }

    private static boolean installBusybox(Context ctx, File bin) {
        try {
            File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libbusybox.so");
            if (!so.exists()) { Log.w(TAG, "libbusybox.so не найден в " + so); return false; }
            so.setExecutable(true, false);
            // Явного DIR-аргумента у некоторых сборок busybox --install капризно обрабатывается
            // (часть applet'ов пытается лезть в системные /bin,/sbin). Пробуем надёжный способ -
            // выполнить установку с рабочей директорией = bin и без аргумента DIR: тогда
            // busybox кладёт симлинки прямо в cwd, что мы и контролируем через pb.directory().
            ProcessBuilder pb = new ProcessBuilder(so.getAbsolutePath(), "--install", "-s");
            pb.directory(bin);
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            final StringBuilder out = new StringBuilder();
            Thread drain = new Thread(new Runnable() { public void run() {
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                    String l; while ((l = br.readLine()) != null) out.append(l).append('\n');
                } catch (IOException ignored) {}
            }}, "bb-install-drain");
            drain.start();
            int exit = p.waitFor();
            drain.join(3000);
            if (out.length() > 0) Log.i(TAG, "busybox --install вывод:\n" + out);
            Log.i(TAG, "busybox --install exit=" + exit);
            File link = new File(bin, "busybox");
            if (!link.exists()) {
                try { java.nio.file.Files.createSymbolicLink(link.toPath(), so.toPath()); }
                catch (Exception e) { copy(so, link); link.setExecutable(true, false); }
            }
            boolean ok = new File(bin, "ls").exists() || new File(bin, "grep").exists();
            Log.i(TAG, "busybox applets " + (ok ? "установлены" : "НЕ установлены (нет ls/grep)") + " в " + bin);
            return ok;
        } catch (Exception e) { Log.e(TAG, "installBusybox: " + e); return false; }
    }

    /**
     * myip и sysinfo не читают кэш вслепую: сначала просят FrpService обновить данные прямо
     * сейчас (через файл-триггер) и ждут до 3 секунд, лишь потом показывают файл. Если сервис
     * не запущен - просто покажут то, что есть (не старше часа по фоновому таймеру), без ошибки.
     * Публичный IP при этом запрашивается не втихую каждую минуту, а по требованию либо раз
     * в час - бережём трафик на тарифицируемых сетях.
     */
    private static void writeScripts(File bin) throws IOException {
        String cfg = ConfigReader.getConfigDir().getAbsolutePath();
        writeScript(new File(bin, "myip"), waitAndCat(cfg, ".refresh_myip", "network.txt"));
        String sys = waitAndCat(cfg, ".refresh_sysinfo", "sysinfo.txt");
        writeScript(new File(bin, "sysinfo"), sys);
        writeScript(new File(bin, "systeminfo"), sys);
    }
    private static String waitAndCat(String cfgDir, String trigger, String dataFile) {
        return "#!/system/bin/sh\n"
            + ": > \"" + cfgDir + "/" + trigger + "\" 2>/dev/null\n"
            + "i=0\n"
            + "while [ -f \"" + cfgDir + "/" + trigger + "\" ] && [ $i -lt 3 ]; do sleep 1; i=$((i+1)); done\n"
            + "cat \"" + cfgDir + "/" + dataFile + "\" 2>/dev/null || echo 'ещё не создан - подожди немного после старта FRP-сервиса'\n";
    }
    private static void writeScript(File f, String content) throws IOException {
        FileWriter fw = new FileWriter(f); fw.write(content); fw.close();
        f.setExecutable(true, false);
    }
    private static String readFirstLine(File f) {
        try { BufferedReader br = new BufferedReader(new FileReader(f)); String l = br.readLine(); br.close(); return l; }
        catch (Exception e) { return null; }
    }
    private static void copy(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst);
        byte[] b = new byte[8192]; int r;
        while ((r = in.read(b)) != -1) out.write(b, 0, r);
        in.close(); out.close(); dst.setExecutable(true, false);
    }
}

package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;

/**
 * С targetSdkVersion=28 (как у Termux) Android больше не блокирует исполнение файлов,
 * которые приложение само пишет в свои данные - значит, можно класть настоящие исполняемые
 * файлы в bin/, без костылей с shell-функциями и ". bin/profile.sh".
 *
 * Единственная тонкость: nativeLibraryDir (где лежит libbusybox.so) Android иногда переносит
 * на новый путь даже без переустановки APK - поэтому симлинк на busybox пересоздаём заново
 * при КАЖДОМ запуске сервиса (дёшево), а не один раз и навсегда.
 */
public class BusyboxSetup {
    private static final String TAG = "Connect.Busybox";
    // Бампается при изменении контента helper-скриптов (myip/sysinfo/bb) - тогда они
    // перезаписываются даже на уже установленном приложении.
    private static final String SETUP_VERSION = "8";

    public static File ensureInstalled(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        bin.mkdirs();
        refreshBusyboxSymlink(ctx, bin); // путь к nativeLibraryDir мог смениться - обновляем всегда
        cleanupOldProfile(bin);
        File marker = new File(bin, ".installed");
        if (marker.exists() && SETUP_VERSION.equals(readFirstLine(marker))) return bin;
        boolean ok = false;
        try { writeHelperScripts(bin); ok = true; }
        catch (Exception e) { Log.e(TAG, "writeHelperScripts: " + e); }
        Log.i(TAG, "ensureInstalled: helper-скрипты=" + ok);
        if (ok) {
            try { FileWriter fw = new FileWriter(marker); fw.write(SETUP_VERSION + "\n"); fw.close(); }
            catch (Exception e) { Log.e(TAG, "marker write: " + e); }
        }
        return bin;
    }

    private static void refreshBusyboxSymlink(Context ctx, File bin) {
        try {
            File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libbusybox.so");
            if (!so.exists()) { Log.w(TAG, "libbusybox.so не найден в " + so); return; }
            File link = new File(bin, "busybox");
            link.delete(); // пересоздаём с нуля - путь-цель мог смениться с прошлого запуска
            try { Files.createSymbolicLink(link.toPath(), so.toPath()); }
            catch (Exception e) { copy(so, link); link.setExecutable(true, false); }
        } catch (Exception e) { Log.e(TAG, "refreshBusyboxSymlink: " + e); }
    }

    private static void cleanupOldProfile(File bin) {
        new File(bin, "profile.sh").delete(); // из версий v29-v31, больше не нужен
    }

    /**
     * - bb: тонкая обёртка, которая зовёт busybox под собственным именем (basename argv[0]
     *   определяет апплет в этой сборке busybox - см. историю багов в /areas/connect-app-android.md);
     * - myip/sysinfo/systeminfo: просят FrpService обновить данные прямо сейчас (файл-триггер),
     *   ждут до 3 секунд и показывают файл. Публичный IP запрашивается не каждую минуту, а по
     *   требованию либо раз в час - бережём трафик на тарифицируемых сетях.
     * Все три - настоящие исполняемые файлы, работают сразу после подключения, без ". profile.sh".
     */
    private static void writeHelperScripts(File bin) throws IOException {
        writeScript(new File(bin, "bb"), "#!/system/bin/sh\nexec \"$(dirname \"$0\")/busybox\" \"$@\"\n");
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
        in.close(); out.close();
    }
}

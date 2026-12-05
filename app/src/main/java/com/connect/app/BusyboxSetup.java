package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;

/** Готовит busybox (ls/grep/awk/nc/...) и наши команды myip/sysinfo для SSH-шелла. */
public class BusyboxSetup {
    private static final String TAG = "Connect.Busybox";
    // Бампается при любом изменении логики ниже - тогда провижининг переезжает на новую версию
    // даже для уже установленного приложения, а не остаётся с устаревшим содержимым навсегда.
    private static final String SETUP_VERSION = "2";

    /** Путь к папке с applet-симлинками busybox и нашими скриптами, уже готовой для добавления в PATH. */
    public static File ensureInstalled(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        File marker = new File(bin, ".installed");
        try {
            if (marker.exists() && SETUP_VERSION.equals(readFirstLine(marker))) return bin;
            File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libbusybox.so");
            if (!so.exists()) { Log.w(TAG, "libbusybox.so не найден"); return bin; }
            so.setExecutable(true, false);
            bin.mkdirs();
            // Явного DIR-аргумента у некоторых сборок busybox --install капризно обрабатывается
            // (часть applet'ов пытается лезть в системные /bin,/sbin). Надёжный способ -
            // выполнить установку с рабочей директорией = bin и без аргумента DIR: тогда
            // busybox кладёт симлинки прямо в cwd, что мы и контролируем через pb.directory().
            ProcessBuilder pb = new ProcessBuilder(so.getAbsolutePath(), "--install", "-s");
            pb.directory(bin);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File("/dev/null"));
            Process p = pb.start();
            p.waitFor();
            File link = new File(bin, "busybox");
            if (!link.exists()) {
                try { java.nio.file.Files.createSymbolicLink(link.toPath(), so.toPath()); }
                catch (Exception e) { copy(so, link); link.setExecutable(true, false); }
            }
            writeScripts(bin);
            boolean ok = new File(bin, "ls").exists() || new File(bin, "grep").exists();
            Log.i(TAG, "busybox applets " + (ok ? "установлены" : "НЕ установлены (нет ls/grep)") + " в " + bin);
            FileWriter fw = new FileWriter(marker); fw.write(SETUP_VERSION + "\n"); fw.close();
        } catch (Exception e) { Log.e(TAG, "ensureInstalled: " + e); }
        return bin;
    }

    private static void writeScripts(File bin) throws IOException {
        writeScript(new File(bin, "myip"),
            "#!/system/bin/sh\ncat \"" + ConfigReader.getConfigDir().getAbsolutePath() + "/network.txt\" 2>/dev/null || echo 'network.txt ещё не создан, подожди минуту после старта FRP-сервиса'\n");
        String sys =
            "#!/system/bin/sh\ncat \"" + ConfigReader.getConfigDir().getAbsolutePath() + "/sysinfo.txt\" 2>/dev/null || echo 'sysinfo.txt ещё не создан, подожди минуту после старта FRP-сервиса'\n";
        writeScript(new File(bin, "sysinfo"), sys);
        writeScript(new File(bin, "systeminfo"), sys);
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

package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.File;

/** Готовит busybox (связка Unix-утилит: ls, grep, awk, ip, nc и т.д.) для SSH-шелла. */
public class BusyboxSetup {
    private static final String TAG = "Connect.Busybox";

    /** Путь к папке с applet-симлинками (ls, grep, ...), готовой к добавлению в PATH. */
    public static File ensureInstalled(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        File marker = new File(bin, ".installed");
        if (marker.exists()) return bin;
        try {
            File so = new File(ctx.getApplicationInfo().nativeLibraryDir, "libbusybox.so");
            if (!so.exists()) { Log.w(TAG, "libbusybox.so не найден"); return bin; }
            so.setExecutable(true, false);
            bin.mkdirs();
            // busybox --install -s создаёт симлинки на все встроенные команды (applets)
            ProcessBuilder pb = new ProcessBuilder(so.getAbsolutePath(), "--install", "-s", bin.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            p.waitFor();
            // Рядом кладём и сам бинарник под коротким именем, на случай ручного вызова ./busybox <applet>
            File link = new File(bin, "busybox");
            if (!link.exists()) {
                try { java.nio.file.Files.createSymbolicLink(link.toPath(), so.toPath()); }
                catch (Exception e) { copy(so, link); link.setExecutable(true, false); }
            }
            new java.io.FileWriter(marker).close();
            Log.i(TAG, "busybox applets установлены в " + bin);
        } catch (Exception e) { Log.e(TAG, "ensureInstalled: " + e); }
        return bin;
    }
    private static void copy(File src, File dst) throws Exception {
        java.io.InputStream in = new java.io.FileInputStream(src);
        java.io.OutputStream out = new java.io.FileOutputStream(dst);
        byte[] b = new byte[8192]; int r;
        while ((r = in.read(b)) != -1) out.write(b, 0, r);
        in.close(); out.close(); dst.setExecutable(true, false);
    }
}

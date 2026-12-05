package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Готовит домашнюю папку (getFilesDir(), она же CWD SSH-сессии):
 * - симлинк Documents-Connect -> /sdcard/Documents/Connect, чтобы конфиги были видны и правились
 *   прямо из дома, без блуждания по абсолютным путям;
 * - каталог startup/ для автозапуска сторонних бинарников/скриптов (например, будущего Syncthing).
 * Выполняется один раз за время жизни процесса - вызывается из FrpService.onCreate().
 */
public class HomeSetup {
    private static final String TAG = "Connect.Home";

    public static void ensureSymlink(Context ctx) {
        try {
            Path link = new File(ctx.getFilesDir(), "Documents-Connect").toPath();
            if (Files.exists(link, LinkOption.NOFOLLOW_LINKS)) return; // уже есть - не трогаем
            Files.createSymbolicLink(link, ConfigReader.getConfigDir().toPath());
            Log.i(TAG, "Documents-Connect -> " + ConfigReader.getConfigDir());
        } catch (Exception e) { Log.e(TAG, "ensureSymlink: " + e); }
    }

    public static File ensureStartupDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "startup");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * Запускает все исполняемые файлы из startup/ по очереди, НЕ дожидаясь завершения
     * предыдущего (асинхронно) - подходит для долгоживущих процессов вроде будущего Syncthing.
     * Называй файлы с цифровым префиксом (01-syncthing.sh, 02-...), если важен порядок запуска.
     */
    public static void runStartupScripts(Context ctx, File binDir) {
        File dir = ensureStartupDir(ctx);
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        Arrays.sort(files, new Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        String oldPath = System.getenv("PATH");
        String path = binDir.getAbsolutePath() + (oldPath != null ? ":" + oldPath : "");
        for (final File f : files) {
            if (f.isDirectory() || f.getName().startsWith(".") || !f.canExecute()) continue;
            try {
                ProcessBuilder pb = new ProcessBuilder(f.getAbsolutePath());
                pb.directory(dir);
                pb.redirectErrorStream(true);
                pb.environment().put("PATH", path);
                final Process p = pb.start();
                final String name = f.getName();
                new Thread(new Runnable() { public void run() {
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                        String l; while ((l = br.readLine()) != null) Log.d(TAG, "[startup:" + name + "] " + l);
                    } catch (IOException ignored) {}
                }}, "startup-" + name).start();
                Log.i(TAG, "startup: запущен " + name + " (не дожидаясь завершения)");
            } catch (Exception e) { Log.e(TAG, "startup " + f.getName() + ": " + e); }
            // p.waitFor() намеренно не вызываем - переходим к следующему файлу сразу же.
        }
    }
}

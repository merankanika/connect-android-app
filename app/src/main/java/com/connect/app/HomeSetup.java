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
     * targetSdkVersion=28 снимает запрет на исполнение файлов из собственных данных приложения
     * (W^X распространяется только на API 29+, см. BusyboxSetup) - поэтому любой бинарник,
     * положенный в bin/ (например, через SFTP), можно просто запускать. Единственное неудобство -
     * право на исполнение после загрузки по SFTP обычно не стоит; выставляем его сами на всё,
     * что лежит в bin/, чтобы не пришлось руками гонять chmod. Дёшево - просто проверка файлов.
     */
    public static void ensureBinExecutable(File bin) {
        File[] files = bin.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && !f.getName().startsWith(".") && !f.canExecute()) {
                f.setExecutable(true, false);
            }
        }
    }

    /** То же самое для startup/ - чтобы положенный туда скрипт не пришлось вручную chmod'ить. */
    public static void ensureStartupExecutable(Context ctx) {
        ensureBinExecutable(ensureStartupDir(ctx));
    }

    /**
     * Симлинки на корни хранилищ (внутренняя память, microSD и т.п.) в files/linked/ - чтобы
     * из домашней папки SSH-сессии было видно всю файловую систему Android, а не только то,
     * что лежит в приватных данных приложения. getExternalFilesDirs() работает с API 19 и не
     * требует StorageManager/StorageVolume (появились позже) - для каждого тома он возвращает
     * ".../Android/data/<pkg>/files", поднимаемся на 4 уровня вверх до корня тома.
     */
    public static void ensureStorageLinks(Context ctx) {
        try {
            File linked = new File(ctx.getFilesDir(), "linked");
            linked.mkdirs();
            File[] dirs = ctx.getExternalFilesDirs(null);
            File primary = android.os.Environment.getExternalStorageDirectory();
            int sdIndex = 1;
            for (File d : dirs) {
                if (d == null) continue;
                File root = d;
                for (int i = 0; i < 4 && root != null; i++) root = root.getParentFile();
                if (root == null || !root.exists()) continue;
                String name = root.equals(primary) ? "internal" : ("sdcard" + (sdIndex++));
                File link = new File(linked, name);
                if (Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
                try { Files.createSymbolicLink(link.toPath(), root.toPath()); Log.i(TAG, name + " -> " + root); }
                catch (Exception e) { Log.w(TAG, "link " + name + ": " + e); }
            }
        } catch (Exception e) { Log.e(TAG, "ensureStorageLinks: " + e); }
    }

    /**
     * Обратная ссылка: files/ (домашняя папка SSH) видна и из /sdcard/Documents/Connect/files-linked.
     * Безопасно с точки зрения "очистителей": это другой UID, и права доступа к приватным данным
     * приложения (обычно owner-only) действуют и ЧЕРЕЗ симлинк - сторонний процесс с другим UID
     * получит "Permission denied" при попытке прочитать или удалить что-то по этому пути, а не
     * доступ к реальным файлам. Полезна в первую очередь для той же SSH-сессии (тот же UID).
     */
    public static void ensureReverseLink(Context ctx) {
        try {
            File link = new File(ConfigReader.getConfigDir(), "files-linked");
            if (Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
            Files.createSymbolicLink(link.toPath(), ctx.getFilesDir().toPath());
            Log.i(TAG, "files-linked -> " + ctx.getFilesDir());
        } catch (Exception e) { Log.e(TAG, "ensureReverseLink: " + e); }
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

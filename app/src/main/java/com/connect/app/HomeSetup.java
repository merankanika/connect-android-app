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

    /**
     * Персистентный склад инструментов: <code>/sdcard/Documents/Connect/store/{bin,startup}</code>.
     *
     * Архитектурное решение пользователя: всё ценное живёт на общей памяти, чтобы «удалил
     * приложение — поставил заново» ничего не ломало (там конфиги, ключ Syncthing и т.д.).
     * Но исполняемые файлы обязаны лежать в files/ (из /storage исполнять нельзя), а files/
     * при удалении стирается целиком. Отсюда склад: копия bin/ и startup/ держится на sdcard,
     * а приложение при старте разворачивает её обратно — после чистой установки достаточно
     * один раз включить сервис, остальное восстановится само.
     */
    public static File sharedStore() {
        File dir = new File(ConfigReader.getConfigDir(), "store");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Файлы в bin/, которые генерирует само приложение — их нечем перекрывать со склада. */
    private static final java.util.Set<String> APP_MANAGED = new java.util.HashSet<String>(
        java.util.Arrays.asList("bb", "busybox", "myip", "sysinfo", "profile.sh", "libbusybox.so"));

    /**
     * Разворачивает склад в files/bin и files/startup. Перезаписывает только то, что реально
     * отличается (размер или более свежий исходник), чтобы не гонять 40 МБ Syncthing впустую.
     * Возвращает число восстановленных файлов; 0 — значит склад не нужен или пуст.
     */
    public static int restoreFromSharedStore(Context ctx) {
        int restored = 0;
        File store = sharedStore();
        File[] dirs = store.listFiles();
        if (dirs == null) return 0;
        for (File src : dirs) {
            if (!src.isDirectory()) continue;
            String name = src.getName();
            if (!name.equals("bin") && !name.equals("startup")) continue;
            File dst = new File(ctx.getFilesDir(), name);
            if (!dst.exists() && !dst.mkdirs()) continue;
            File[] files = src.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile() || f.getName().startsWith(".")) continue;
                if (name.equals("bin") && APP_MANAGED.contains(f.getName())) continue;
                File to = new File(dst, f.getName());
                if (to.exists() && to.length() == f.length() && to.lastModified() >= f.lastModified()) continue;
                if (copyToFile(f, to)) { restored++; }
            }
            ensureBinExecutable(dst);   // после SFTP/копирования бита исполнения нет
        }
        return restored;
    }

    private static boolean copyToFile(File from, File to) {
        java.io.InputStream in = null; java.io.OutputStream out = null;
        try {
            in = new java.io.FileInputStream(from);
            out = new java.io.FileOutputStream(to);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            to.setLastModified(from.lastModified());
            return true;
        } catch (Exception e) {
            Log.e(TAG, "restore " + from + " -> " + to + ": " + e);
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (out != null) out.close(); } catch (Exception ignored) {}
        }
    }

    /** Install the pinned Android-native curl from the APK without replacing a user-managed curl. */
    public static void ensureCurlInstalled(Context ctx) {
        if (android.os.Build.SUPPORTED_ABIS.length == 0 ||
            !android.os.Build.SUPPORTED_ABIS[0].startsWith("arm64")) {
            Log.i(TAG, "bundled curl skipped: this APK asset is arm64-v8a only");
            return;
        }
        final String version = "8.18.0-android1";
        File bin = new File(ctx.getFilesDir(), "bin");
        if (!bin.exists() && !bin.mkdirs()) return;
        File target = new File(bin, "curl-android");
        File marker = new File(bin, ".curl-android-version");
        if (target.isFile() && target.length() > 0) {
            if (!marker.isFile()) return; // preserve a manually installed curl
            try {
                BufferedReader br = new BufferedReader(new FileReader(marker));
                String installed = br.readLine(); br.close();
                if (version.equals(installed)) return;
            } catch (Exception ignored) {}
        }
        File temp = new File(bin, "curl.new");
        java.util.zip.ZipFile apk = null; InputStream in = null; FileOutputStream out = null;
        try {
            apk = new java.util.zip.ZipFile(ctx.getApplicationInfo().sourceDir);
            java.util.zip.ZipEntry entry = apk.getEntry("assets/bin/curl");
            if (entry == null) throw new IOException("APK has no assets/bin/curl");
            in = apk.getInputStream(entry); out = new FileOutputStream(temp);
            byte[] buffer = new byte[32768]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            out.getFD().sync(); out.close(); out = null; in.close(); in = null; apk.close(); apk = null;
            if (temp.length() == 0) throw new IOException("extracted curl is empty");
            temp.setExecutable(true, false);
            if (target.exists() && !target.delete()) throw new IOException("cannot replace old curl");
            if (!temp.renameTo(target)) throw new IOException("cannot install curl");
            FileWriter fw = new FileWriter(marker, false); fw.write(version + "\n"); fw.close();
            Log.i(TAG, "installed Android-native curl " + version + " (" + target.length() + " bytes)");
        } catch (Exception e) { Log.e(TAG, "ensureCurlInstalled: " + e); temp.delete(); }
        finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (apk != null) apk.close(); } catch (Exception ignored) {}
        }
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
     * Прогон каталога startup/: каждый исполняемый файл стартует ОТСДЕЛЬНЫМ процессом, мы не
     * ждём его завершения (файл может быть самим демоном). Это же даёт надзор за сторонними
     * бинарниками: FrpService периодически зовёт runStartupScriptsThrottled(), а скрипты типа
     * syncthing-start идемпотентны (проверяют pid-файл), поэтому «уже живое» не дублируется.
     *
     * Что тут принципиально (и почему Syncthing раньше не стартовал автоматически):
     *   - рабочий каталог = files/ (домашняя папка), а не files/startup/: относительные пути
     *     вида «bin/syncthing-start» в скрипте должны работать ровно так же, как в SSH-сессии;
     *   - окружение CONNECT_HOME / CONNECT_BIN / CONNECT_CONF + PATH с bin/ и HOME=files/;
     *   - если файл положен без +x (SFTP создаёт 0644) — ставим +x сами, а не молча пропускаем;
     *   - если прямой execve не удался (CRLF в shebang → ENOEXEC, кривой interpreter, отсутствие
     *     права на исполнение на FS) — повторяем запуск через «/system/bin/sh <файл>»;
     *   - весь вывод уходит в files/startup.log с метками времени: без adb это единственный
     *     способ увидеть, что там происходит (файл попадает в отчёт «💾 лог»).
     */
    private static long lastPassAt;

    public static void runStartupScripts(Context ctx, File binDir) { runPass(ctx, binDir, "start"); }

    /** Тот же прогон, но не чаще раза в минуту — для периодического надзора. */
    public static synchronized void runStartupScriptsThrottled(Context ctx, File binDir, String why) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastPassAt < 60000L) return;
        lastPassAt = now;
        runPass(ctx, binDir, why);
    }

    private static synchronized void runPass(Context ctx, File binDir, String why) {
        File dir = ensureStartupDir(ctx);
        File home = ctx.getFilesDir();
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.List<File> run = new java.util.ArrayList<File>();
        for (File f : files) {
            if (f.isDirectory() || f.getName().startsWith(".")) continue;
            run.add(f);
        }
        if (run.isEmpty()) return;
        java.util.Collections.sort(run, new Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        String oldPath = null;
        try { oldPath = System.getenv("PATH"); } catch (Exception ignored) {}
        for (File f : run) {
            if (!f.canExecute()) f.setExecutable(true, false);
            String crlf = crlfInFirstLine(f);
            String head = "=== " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                .format(new java.util.Date()) + " [" + why + "] " + f.getName() + " ===";
            if (crlf != null) head += "  ВНИМАНИЕ: " + crlf;
            appendLog(home, head + "\n");
            startOne(ctx, f, home, binDir, oldPath);
        }
    }

    private static void startOne(final Context ctx, final File f, File home, File binDir, String oldPath) {
        String[] direct = new String[]{ f.getAbsolutePath() };
        String[] viaSh = new String[]{ "/system/bin/sh", f.getAbsolutePath() };
        Process p = null;
        String how = "exec";
        try {
            p = spawn(direct, home, binDir, oldPath);
        } catch (Exception e1) {
            appendLog(home, "execve не удался (" + e1 + "), пробую через /system/bin/sh\n");
            how = "sh";
            try { p = spawn(viaSh, home, binDir, oldPath); }
            catch (Exception e2) { appendLog(home, "❌ не запускается и так: " + e2 + "\n"); return; }
        }
        appendLog(home, "→ запущен (" + how + "), pid " + pidOf(p) + "\n");
        final Process fp = p; final String name = f.getName();
        new Thread(new Runnable() { public void run() {
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                String l;
                while ((l = br.readLine()) != null) appendLog(home, "[" + name + "] " + l + "\n");
                int rc = fp.waitFor();
                appendLog(home, "[" + name + "] завершился с кодом " + rc + "\n");
            } catch (Exception ignored) {}
        }}, "startup-out").start();
    }

    private static Process spawn(String[] cmd, File home, File binDir, String oldPath) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(home);                       // тот же CWD, что у SSH-сессии
        pb.redirectErrorStream(true);
        java.util.Map<String, String> env = pb.environment();
        env.put("HOME", home.getAbsolutePath());
        env.put("PATH", binDir.getAbsolutePath() + (oldPath != null && oldPath.length() > 0 ? ":" + oldPath : ""));
        env.put("CONNECT_HOME", home.getAbsolutePath());
        env.put("CONNECT_BIN", binDir.getAbsolutePath());
        env.put("CONNECT_STARTUP", new File(home, "startup").getAbsolutePath());
        env.put("CONNECT_CONF", ConfigReader.getConfigDir().getAbsolutePath());
        env.put("TMPDIR", home.getAbsolutePath() + "/tmp");
        return pb.start();
    }

    private static String pidOf(Process p) {
        try { return String.valueOf(reflectPid(p)); } catch (Exception e) { return "?"; }
    }
    private static long reflectPid(Process p) throws Exception {
        java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
        f.setAccessible(true);
        return f.getInt(p);
    }

    /** CRLF в первой строке ломает shebang (ядро ищет «/system/bin/sh\r») — подсказка в лог. */
    private static String crlfInFirstLine(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[64];
            int n = in.read(buf);
            in.close();
            if (n <= 0) return null;
            for (int i = 0; i < n; i++) if (buf[i] == 0x0d) return "в файле символы CR (Windows-перевод строки), пересохрани в LF";
        } catch (Exception ignored) {}
        return null;
    }

    public static final String STARTUP_LOG = "startup.log";
    private static final long LOG_CAP = 200 * 1024L;

    private static synchronized void appendLog(File home, String line) {
        File f = new File(home, STARTUP_LOG);
        try {
            if (f.length() > LOG_CAP) {                 // держим только хвост
                String tail = tail(home, (int) (LOG_CAP / 2));
                FileWriter fw = new FileWriter(f); fw.write(tail); fw.close();
            }
            FileWriter fw = new FileWriter(f, true); fw.write(line); fw.close();
        } catch (Exception e) { Log.e(TAG, "startup.log: " + e); }
    }

    /**
     * Одна строка для журнала приложения: сколько скриптов лежит и сколько прогонов закончилось
     * явной неудачей. Без adb это единственный способ понять, что «Syncthing не стартует» —
     * а главное, почему: подробности лежат в files/startup.log и попадают в «💾 лог».
     */
    public static String startupSummary(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "startup");
        File[] fs = dir.listFiles();
        int n = 0;
        if (fs != null) for (File f : fs) if (f.isFile() && !f.getName().startsWith(".")) n++;
        File log = new File(ctx.getFilesDir(), STARTUP_LOG);
        if (!log.exists()) return "скриптов в startup/: " + n + ", прогонов ещё не было";
        String t = readTail(log, 8000);
        int bad = occurrences(t, "❌") + occurrences(t, "УМЕР") + occurrences(t, "не запускается");
        return "скриптов в startup/: " + n + ", неудачных запусков в журнале: " + bad
            + " (подробности: files/" + STARTUP_LOG + ")";
    }

    private static int occurrences(String hay, String needle) {
        int c = 0, i = 0;
        while ((i = hay.indexOf(needle, i)) >= 0) { c++; i += needle.length(); }
        return c;
    }

    /** Хвост startup.log — для экрана и для сохраняемого отчёта. */
    public static String tail(Context ctx, int maxChars) {
        File f = new File(ctx.getFilesDir(), STARTUP_LOG);
        if (!f.exists()) return "startup.log ещё нет";
        return readTail(f, maxChars);
    }

    private static String tail(File home, int maxChars) { return readTail(new File(home, STARTUP_LOG), maxChars); }

    private static String readTail(File f, int maxChars) {
        try {
            int len = (int) Math.min(f.length(), maxChars);
            byte[] buf = new byte[len];
            RandomAccessFile ra = new RandomAccessFile(f, "r");
            ra.seek(f.length() - len);
            ra.readFully(buf);
            ra.close();
            return new String(buf, "UTF-8");
        } catch (Exception e) { return "startup.log не читается: " + e; }
    }
}

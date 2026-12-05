package com.connect.app;
import android.content.Context;
import android.util.Log;
import java.io.*;

/**
 * Android запрещает исполнять файлы, которые приложение само записало в свою область данных
 * (/data/data/<pkg>/files) - политика W^X. Поэтому класть симлинк/копию busybox или наши
 * скрипты в getFilesDir()/bin и запускать их оттуда напрямую НЕ работает (проверено на
 * устройстве: "inaccessible or not found" / "Permission denied" даже с chmod +x).
 * Исполняемым остаётся только то, что Android сам распаковал из APK - nativeLibraryDir.
 * Поэтому вместо исполняемых файлов пишем ОБЫЧНЫЙ текстовый файл profile.sh с shell-функциями:
 * функция не требует права на исполнение (sourcing только читает текст), а внутри неё мы уже
 * честно вызываем настоящий исполняемый бинарник из nativeLibraryDir.
 */
public class BusyboxSetup {
    private static final String TAG = "Connect.Busybox";
    // Бампается при любом изменении логики ниже - тогда провижининг переезжает на новую версию
    // даже для уже установленного приложения, а не остаётся с устаревшим содержимым навсегда.
    private static final String SETUP_VERSION = "7";

    /** Путь к папке bin/ (там лежит profile.sh и - для совместимости - PATH можно указывать на неё). */
    public static File ensureInstalled(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        File marker = new File(bin, ".installed");
        if (marker.exists() && SETUP_VERSION.equals(readFirstLine(marker))) return bin;
        Log.i(TAG, "ensureInstalled: пишу profile.sh (bin=" + bin + ")");
        bin.mkdirs();
        cleanupBrokenExecutables(bin); // хвосты от старых версий, которые всё равно не исполнялись
        boolean ok = false;
        try { writeProfile(ctx, bin); ok = true; }
        catch (Exception e) { Log.e(TAG, "writeProfile: " + e); }
        Log.i(TAG, "ensureInstalled: profile.sh=" + ok);
        if (ok) {
            try { FileWriter fw = new FileWriter(marker); fw.write(SETUP_VERSION + "\n"); fw.close(); }
            catch (Exception e) { Log.e(TAG, "marker write: " + e); }
        }
        return bin;
    }

    private static void cleanupBrokenExecutables(File bin) {
        for (String n : new String[]{"busybox", "myip", "sysinfo", "systeminfo"}) {
            new File(bin, n).delete();
        }
    }

    /**
     * profile.sh содержит shell-функции (не отдельные исполняемые файлы!):
     * - busybox() - зовёт настоящий бинарник из nativeLibraryDir (там exec разрешён);
     * - myip/sysinfo/systeminfo() - просят FrpService обновить данные прямо сейчас (через
     *   файл-триггер), ждут до 3 секунд и показывают файл. Публичный IP при этом запрашивается
     *   не втихую каждую минуту, а по требованию либо раз в час - бережём трафик на
     *   тарифицируемых сетях. Если сервис не запущен - просто покажут то, что есть, без ошибки.
     * Активируется один раз за сессию: ". bin/profile.sh" (точка - команда sourcing, встроена
     * в любой POSIX-совместимый шелл, прав на исполнение не требует).
     */
    private static void writeProfile(Context ctx, File bin) throws IOException {
        String cfg = ConfigReader.getConfigDir().getAbsolutePath();
        StringBuilder sb = new StringBuilder();
        sb.append("# . bin/profile.sh - выполни один раз после подключения по SSH\n");
        // ВАЖНО: nativeLibraryDir Android иногда переименовывает (новый хеш в пути) даже без
        // переустановки APK - просто при перезапуске процесса. Поэтому абсолютный путь сюда
        // НЕ зашиваем (он бы протухал, пока profile.sh не перегенерится по SETUP_VERSION) -
        // полагаемся на то, что nativeLibraryDir всегда первым стоит в $PATH (его пересчитывает
        // SshdService при каждом запуске заново), и берём файл по короткому имени через PATH.
        //
        // Эта сборка busybox определяет утилиту СТРОГО по argv[0] (как её вызвали), а не по
        // первому аргументу - поэтому просто "libbusybox.so ls" не работает (сам файл обязан
        // называться так для Android). "exec -a busybox" в подпроцессе подменяет argv[0] на
        // "busybox" без переименования файла - тогда busybox сам разбирает $1 как имя апплета.
        sb.append("busybox() { ( exec -a busybox libbusybox.so \"$@\" ); }\n");
        sb.append("bb() { busybox \"$@\"; }\n");
        sb.append(waitAndCatFn("myip", cfg, ".refresh_myip", "network.txt"));
        sb.append(waitAndCatFn("sysinfo", cfg, ".refresh_sysinfo", "sysinfo.txt"));
        sb.append("systeminfo() { sysinfo; }\n");
        sb.append("echo 'busybox (он же bb), myip, sysinfo, systeminfo готовы'\n");
        File f = new File(bin, "profile.sh");
        FileWriter fw = new FileWriter(f); fw.write(sb.toString()); fw.close();
        // Исполнять этот файл не нужно (он только source'ится), но можно и чуть ослабить
        // возможный noexec - на чтение это никак не влияет.
    }
    private static String waitAndCatFn(String fnName, String cfgDir, String trigger, String dataFile) {
        return fnName + "() {\n"
            + "  : > \"" + cfgDir + "/" + trigger + "\" 2>/dev/null\n"
            + "  i=0\n"
            + "  while [ -f \"" + cfgDir + "/" + trigger + "\" ] && [ $i -lt 3 ]; do sleep 1; i=$((i+1)); done\n"
            + "  cat \"" + cfgDir + "/" + dataFile + "\" 2>/dev/null || echo 'ещё не создан - подожди немного после старта FRP-сервиса'\n"
            + "}\n";
    }
    private static String readFirstLine(File f) {
        try { BufferedReader br = new BufferedReader(new FileReader(f)); String l = br.readLine(); br.close(); return l; }
        catch (Exception e) { return null; }
    }
}

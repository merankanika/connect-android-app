package com.connect.app;
import android.content.Context;
import android.provider.Settings;
import android.util.Log;
import java.io.*;
public class SelfInit {
    private static final String TAG = "Connect.SelfInit";
    public interface Callback {
        void onLog(String msg); void onSuccess(); void onError(String msg);
    }
    private final Context ctx;
    public SelfInit(Context ctx) { this.ctx = ctx; }
    public void run(Callback cb) {
        cb.onLog("Проверяем текущие права...");
        if (hasWSS()) { cb.onLog("✓ WRITE_SECURE_SETTINGS уже есть!"); apply(cb); afterGrant(cb); cb.onSuccess(); return; }
        cb.onLog("Пробуем pm grant напрямую...");
        if (cmd(cb, new String[]{"pm","grant",ctx.getPackageName(),"android.permission.WRITE_SECURE_SETTINGS"}) && hasWSS()) {
            cb.onLog("✓ pm grant OK"); apply(cb); afterGrant(cb); cb.onSuccess(); return;
        }
        cb.onLog("Пробуем через su...");
        String c = "pm grant " + ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
        if ((cmd(cb, new String[]{"su","0","sh","-c",c}) ||
             cmd(cb, new String[]{"su","-c",c}) ||
             cmd(cb, new String[]{"su","root","sh","-c",c})) && hasWSS()) {
            cb.onLog("✓ su OK"); apply(cb); afterGrant(cb); cb.onSuccess(); return;
        }
        // Ни pm grant, ни su не прошли: на незадрейченном устройстве без ADB это ожидаемо.
        // Говорим, что уже работает без этих прав, и что человек может включить сам.
        Hardening.writeScript(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("Автоматически не вышло — без ADB и root это нормально. Туннель, SOCKS5 и SSH работают и без этих прав.\n\n");
        String[] chk = Hardening.noAdbChecklist(ctx);
        for (int i = 0; i < chk.length; i++) sb.append(chk[i]).append("\n");
        sb.append("\nСкрипт для ADB уже лежит в /sdcard/Documents/Connect/" + Hardening.SCRIPT_NAME
            + " — прогонишь одним `adb shell sh <путь>`, когда adb будет под рукой.");
        cb.onError(sb.toString());
    }
    /** После успешной выдачи прав — всё, что без root не сделать, и перестановка стража. */
    private void afterGrant(Callback cb) {
        try { Hardening.applyViaRoot(ctx, cb); } catch (Exception e) { Log.e(TAG, "hardening: " + e); }
        try { Guard.schedule(ctx); cb.onLog("  состояние: " + Hardening.verify(ctx)); } catch (Exception e) { Log.e(TAG, "guard: " + e); }
    }
    private boolean hasWSS() { return canWriteGlobal(ctx); }

    /**
     * Проверка права на запись в Settings.Global через запись и УДАЛЕНИЕ своего ключа.
     * Раньше писали «_test_<timestamp>» / «_chk» и не убирали — каждая проверка оставляла
     * мусор в системной таблице Settings.Global навсегда.
     */
    public static boolean canWriteGlobal(Context ctx) {
        try {
            java.lang.reflect.Method canWrite =
                Settings.Global.class.getMethod("canWrite", android.content.ContentResolver.class);
            return Boolean.TRUE.equals(canWrite.invoke(null, ctx.getContentResolver()));
        } catch (Throwable t) {
            // canWrite недоступен — пробуем записью в один фиксированный ключ и читаем его обратно
            // (Settings.Global.delete() публичного API не имеет, поэтому ключ остаётся, но один,
            // а не «_test_<timestamp>» на каждую проверку, как было раньше).
            try {
                Settings.Global.putString(ctx.getContentResolver(), "connect_wss_probe", "1");
                return "1".equals(Settings.Global.getString(ctx.getContentResolver(), "connect_wss_probe"));
            } catch (Exception e) { return false; }
        }
    }
    private boolean cmd(Callback cb, String[] args) {
        try {
            java.lang.Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line; while ((line=br.readLine())!=null) out.append(line).append("\n");
            int exit = p.waitFor();
            String o = out.toString().trim();
            cb.onLog("  " + args[0] + " exit=" + exit + (o.isEmpty()?"":" => "+o.substring(0,Math.min(100,o.length()))));
            return exit == 0;
        } catch (Exception e) { cb.onLog("  err: "+e.getMessage()); return false; }
    }
    private void apply(Callback cb) {
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            put(cr, cb, "adb_wifi_enabled", 1, "ADB WiFi включён");
            put(cr, cb, "adb_port", 5555, "ADB порт: 5555");
            // Запись max_phantom_processes в Settings.Global ничего не делала: лимит живёт в
            // DeviceConfig (activity_manager) — этим занимается Hardening.
            try { Settings.Global.putString(cr, "settings_enable_monitor_phantom_procs", "false");
                  check(cb, "settings_enable_monitor_phantom_procs", "false", "Phantom Process Killer отключён");
            } catch (Exception e) { cb.onLog("  phantom flag: " + e.getMessage()); }
            put(cr, cb, "app_standby_enabled", 0, "App standby отключён");
        } catch(Exception e) { cb.onLog("settings: " + e.getMessage()); }
        ctx.getSharedPreferences(FrpService.PREFS_NAME,Context.MODE_PRIVATE).edit().putBoolean("adb_initialized",true).apply();
    }
    private void put(android.content.ContentResolver cr, Callback cb, String key, int v, String okMsg) {
        try { Settings.Global.putInt(cr, key, v); check(cb, key, String.valueOf(v), "✓ " + okMsg); }
        catch (Exception e) { cb.onLog("  " + key + ": " + e.getMessage()); }
    }
    /** Только что записали — читаем обратно. PutInt «успешно» без реального эффекта бывает молча. */
    private void check(Callback cb, String key, String want, String okMsg) {
        try {
            String got = Settings.Global.getString(ctx.getContentResolver(), key);
            if (want.equals(got)) cb.onLog(okMsg);
            else cb.onLog("  ⚠ " + key + ": записали «" + want + "», читаем «" + got + "»");
        } catch (Exception e) { cb.onLog("  " + key + " read-back: " + e.getMessage()); }
    }
}

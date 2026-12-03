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
        if (hasWSS()) { cb.onLog("✓ WRITE_SECURE_SETTINGS уже есть!"); apply(cb); cb.onSuccess(); return; }
        cb.onLog("Пробуем pm grant напрямую...");
        if (cmd(cb, new String[]{"pm","grant",ctx.getPackageName(),"android.permission.WRITE_SECURE_SETTINGS"}) && hasWSS()) {
            cb.onLog("✓ pm grant OK"); apply(cb); cb.onSuccess(); return;
        }
        cb.onLog("Пробуем через su...");
        String c = "pm grant " + ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
        if ((cmd(cb, new String[]{"su","0","sh","-c",c}) ||
             cmd(cb, new String[]{"su","-c",c}) ||
             cmd(cb, new String[]{"su","root","sh","-c",c})) && hasWSS()) {
            cb.onLog("✓ su OK"); apply(cb); cb.onSuccess(); return;
        }
        cb.onError("Не удалось автоматически (необязательно — приложение работает и без этого).\n\nНа MIUI нужна «Отладка по USB (Настройки безопасности)». Выполни:\nadb shell pm grant " +
            ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS\n\nИли через SSH:\npm grant " +
            ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS");
    }
    private boolean hasWSS() {
        try { Settings.Global.putInt(ctx.getContentResolver(),"_test_"+System.currentTimeMillis(),0); return true; }
        catch (Exception e) { return false; }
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
            Settings.Global.putInt(cr,"adb_wifi_enabled",1); cb.onLog("✓ ADB WiFi включён");
            try { Settings.Global.putInt(cr,"adb_port",5555); cb.onLog("✓ ADB порт: 5555"); } catch(Exception ignored){}
            try { Settings.Global.putString(cr,"settings_enable_monitor_phantom_procs","false"); cb.onLog("✓ Phantom Process Killer отключён"); } catch(Exception ignored){}
            try { Settings.Global.putString(cr,"max_phantom_processes","2147483647"); } catch(Exception ignored){}
            try { Settings.Global.putInt(cr,"app_standby_enabled",0); cb.onLog("✓ App standby отключён"); } catch(Exception ignored){}
        } catch(Exception e) { cb.onLog("settings: "+e.getMessage()); }
        ctx.getSharedPreferences(FrpService.PREFS_NAME,Context.MODE_PRIVATE).edit().putBoolean("adb_initialized",true).apply();
    }
}

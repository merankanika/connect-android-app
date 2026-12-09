package com.connect.app;
import android.content.Context;
public class AdbInitManager {
    private final Context ctx;
    public interface InitCallback { void onProgress(String m); void onSuccess(String m); void onError(String m); }
    public AdbInitManager(Context ctx) { this.ctx = ctx; }
    public void initialize(final InitCallback cb) {
        cb.onProgress("Запуск инициализации...");
        new SelfInit(ctx).run(new SelfInit.Callback() {
            public void onLog(String m) { cb.onProgress(m); }
            public void onSuccess() { cb.onSuccess("✓ Инициализация завершена!\n\n✓ WRITE_SECURE_SETTINGS выдано\n✓ ADB WiFi включён\n✓ Phantom Process Killer отключён"); }
            public void onError(String m) { cb.onError(m); }
        });
    }
    /** Тот же тест, что и у SelfInit: с записью и удалением, без мусора в Settings.Global. */
    public boolean isInitialized() { return SelfInit.canWriteGlobal(ctx); }
}

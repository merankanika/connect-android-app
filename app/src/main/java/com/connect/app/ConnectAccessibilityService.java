package com.connect.app;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
public class ConnectAccessibilityService extends AccessibilityService {
    private static final String TAG = "Connect.A11y";
    private Handler h;
    private Runnable r;
    @Override public void onServiceConnected() {
        super.onServiceConnected();
        CrashGuard.install(this);
        AccessibilityServiceInfo i = new AccessibilityServiceInfo();
        // TYPE_ANNOUNCEMENT — единственный «ни о чём»: служба не подписывается на смену окон и
        // содержимое интерфейса других приложений. Нам события не нужны вовсе — вотчдог крутится
        // своим Handler-циклом ниже. Это и приватнее, и меньше похоже на автоматизатор/троянца
        // для банковских приложений, которые проверяют включённые службы доступности.
        i.eventTypes = AccessibilityEvent.TYPE_ANNOUNCEMENT;
        i.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        i.notificationTimeout = 100;
        setServiceInfo(i);
        h = new Handler(Looper.getMainLooper());
        r = new Runnable() { public void run() {
            check();
            h.postDelayed(this, 30000);
        }};
        h.postDelayed(r, 10000);
        Log.i(TAG, "Accessibility watchdog active");
    }
    private void check() {
        // rearm=false: вотчдог крутится каждые 30 сек и не должен наступать будильник (см. Guard.check)
        try { Guard.check(this, "a11y", false); } catch (Exception e) { Log.e(TAG, "check: " + e); }
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() {
        super.onDestroy();
        if (h != null && r != null) h.removeCallbacks(r);
    }
}

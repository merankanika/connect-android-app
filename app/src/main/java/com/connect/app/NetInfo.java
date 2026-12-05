package com.connect.app;
import android.content.Context;
import android.net.*;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiInfo;
import android.telephony.TelephonyManager;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Локальный IP через LinkProperties (официальный API), а не через ip/ifconfig/NetworkInterface:
 * на Android 11+ прямые Netlink-вызовы запрещены политикой SELinux для untrusted_app,
 * поэтому busybox-утилиты адрес интерфейса всё равно не покажут - только этот путь надёжен.
 */
public class NetInfo {
    private static final String TAG = "Connect.NetInfo";

    public static void writeLocal(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            StringBuilder sb = new StringBuilder();
            sb.append("# Обновлено: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append("\n");
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    LinkProperties lp = cm.getLinkProperties(n);
                    if (lp == null) continue;
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    String type = "?";
                    if (nc != null) {
                        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) type = "WIFI";
                        else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) type = "MOBILE";
                        else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) type = "VPN";
                        else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) type = "ETH";
                    }
                    String iface = lp.getInterfaceName();
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress a = la.getAddress();
                        if (a.isLoopbackAddress()) continue;
                        sb.append(iface != null ? iface : "?").append(" (").append(type).append("): ")
                          .append(a.getHostAddress()).append("/").append(la.getPrefixLength()).append("\n");
                    }
                    if ("WIFI".equals(type)) appendWifi(ctx, sb);
                    else if ("MOBILE".equals(type)) appendOperator(ctx, sb);
                }
            }
            File f = new File(ConfigReader.getConfigDir(), "network.txt");
            FileWriter fw = new FileWriter(f); fw.write(sb.toString()); fw.close();
        } catch (Exception e) { Log.e(TAG, "writeLocal: " + e); }
    }

    /** SSID без ACCESS_FINE_LOCATION почти всегда будет "<unknown ssid>" - это ограничение Android, не баг. */
    private static void appendWifi(Context ctx, StringBuilder sb) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null) return;
            String ssid = wi.getSSID();
            if (ssid != null) sb.append("  SSID: ").append(ssid.replace("\"", "")).append("\n");
        } catch (Exception e) { Log.w(TAG, "appendWifi: " + e); }
    }
    private static void appendOperator(Context ctx, StringBuilder sb) {
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return;
            String op = tm.getNetworkOperatorName();
            if (op != null && op.length() > 0) sb.append("  Оператор: ").append(op).append("\n");
        } catch (Exception e) { Log.w(TAG, "appendOperator: " + e); }
    }

    /**
     * Публичный IP - реальный сетевой запрос. СИНХРОННЫЙ: вызывать только из фонового потока
     * (watchdog, разовая инициализация, refresh-watcher), никогда из главного потока.
     * Вызывается по таймеру раз в час и по требованию (команда myip) - не чаще, чтобы не тратить
     * трафик в тарифицируемых мобильных сетях.
     */
    public static void fetchPublicIp() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://api.ipify.org").openConnection();
            c.setConnectTimeout(4000); c.setReadTimeout(4000);
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
            String ip = br.readLine(); br.close();
            if (ip != null && ip.trim().length() > 0) {
                File f = new File(ConfigReader.getConfigDir(), "network.txt");
                FileWriter fw = new FileWriter(f, true); fw.write("public: " + ip.trim() + "\n"); fw.close();
            }
        } catch (Exception e) { Log.w(TAG, "fetchPublicIp: " + e); }
        finally { if (c != null) c.disconnect(); }
    }
}

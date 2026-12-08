package com.connect.app;
import android.os.Environment;
import android.util.Log;
import java.io.*;
public class ConfigReader {
    private static final String TAG = "Connect.Config";
    public static File getConfigDir() {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOCUMENTS), "Connect");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }
    public static void ensureDefaultConfigs() {
        try {
            File dir = getConfigDir();
            File socks5 = new File(dir, "socks5.conf");
            if (!socks5.exists()) writeFile(socks5,
                "# SOCKS5-прокси. Слушает на всех интерфейсах, поэтому без пароля\n" +
                "# через frp-туннель им сможет пользоваться кто угодно.\n" +
                "port=1080\nenabled=true\nusername=connect\npassword=" + randomPassword(12) +
                "\n# Резолвер для доменных SOCKS5-запросов (remote DNS в клиенте). system - через сеть телефона.\ndns=1.1.1.1\n");
            File sshd = new File(dir, "sshd.conf");
            if (!sshd.exists()) writeFile(sshd,
                "# SSH/SFTP-сервер. Пароль создан случайно при первом запуске, можно заменить.\n" +
                "port=8022\nusername=connect\npassword=" + randomPassword(12) +
                "\nshell=/system/bin/sh\nenabled=true\n");
            if (getFrpcConfig() == null) writeFile(new File(dir, "frpc.toml"),
                "# Конфиг frpc (TOML). Замени CHANGE_ME на свои значения и нажми START.\n" +
                "# Пока в файле есть CHANGE_ME, frpc не запускается (SOCKS5 и SSH работают отдельно).\n" +
                "serverAddr = \"CHANGE_ME\"\nserverPort = 7000\n" +
                "auth.method = \"token\"\nauth.token = \"CHANGE_ME\"\n" +
                "loginFailExit = false\n\n" +
                "# Локальный API только для проверки состояния туннеля (доступен лишь с самого телефона)\n" +
                "webServer.addr = \"127.0.0.1\"\nwebServer.port = 7400\n\n" +
                "[[proxies]]\nname = \"phone-ssh\"\ntype = \"tcp\"\n" +
                "localIP = \"127.0.0.1\"\nlocalPort = 8022\nremotePort = 21822\n\n" +
                "[[proxies]]\nname = \"phone-socks5\"\ntype = \"tcp\"\n" +
                "localIP = \"127.0.0.1\"\nlocalPort = 1080\nremotePort = 21824\n");
        } catch (Exception e) { Log.e(TAG, "ensureDefaultConfigs: " + e); }
    }
    private static String randomPassword(int n) {
        String a = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(a.charAt(r.nextInt(a.length())));
        return sb.toString();
    }
    /** false, если в конфиге (вне комментариев) остались заглушки CHANGE_ME. */
    public static boolean isConfigReady(File f) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            try {
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.startsWith("#") || t.startsWith(";")) continue;
                    if (t.toUpperCase().contains("CHANGE_ME")) return false;
                }
            } finally { br.close(); }
            return true;
        } catch (Exception e) { Log.e(TAG, "isConfigReady: " + e); return true; }
    }
    /** Порт локального API frpc (webServer.port / admin_port) или -1, если не задан. */
    public static int readFrpcWebPort(File f) {
        try {
            java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "^\\s*(webServer\\.port|admin_port)\\s*=\\s*(\\d+)");
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            try {
                while ((line = br.readLine()) != null) {
                    java.util.regex.Matcher m = p.matcher(line);
                    if (m.find()) return Integer.parseInt(m.group(2));
                }
            } finally { br.close(); }
        } catch (Exception e) { Log.e(TAG, "readFrpcWebPort: " + e); }
        return -1;
    }
    private static void writeFile(File f, String s) throws IOException {
        FileWriter fw = new FileWriter(f); fw.write(s); fw.close();
    }
    public static File getFrpcConfig() {
        File t = new File(getConfigDir(), "frpc.toml"); if (t.exists()) return t;
        File i = new File(getConfigDir(), "frpc.ini"); if (i.exists()) return i;
        return null;
    }
    public static File getFrpsConfig() {
        File t = new File(getConfigDir(), "frps.toml"); if (t.exists()) return t;
        File i = new File(getConfigDir(), "frps.ini"); if (i.exists()) return i;
        return null;
    }
    public static Socks5Config readSocks5Config() {
        Socks5Config cfg = new Socks5Config();
        File f = new File(getConfigDir(), "socks5.conf");
        if (!f.exists()) return cfg;
        try {
            BufferedReader br = new BufferedReader(new FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("=", 2);
                if (p.length != 2) continue;
                String k = p[0].trim().toLowerCase(), v = p[1].trim();
                if ("port".equals(k)) cfg.port = Integer.parseInt(v);
                else if ("username".equals(k)) cfg.username = v;
                else if ("password".equals(k)) cfg.password = v;
                else if ("enabled".equals(k)) cfg.enabled = v.equalsIgnoreCase("true") || v.equals("1");
                else if ("dns".equals(k)) cfg.dns = v;
            }
            br.close();
        } catch (Exception e) { Log.e(TAG, "readSocks5Config: " + e); }
        return cfg;
    }
    public static class Socks5Config {
        public int port = 1080;
        public String username = "";
        public String password = "";
        public boolean enabled = true;
        // DNS-сервер для резолвинга доменных SOCKS5-запросов (клиент в режиме "remote DNS").
        // "" или "system" - резолвить как обычно, через текущую сеть телефона.
        public String dns = "1.1.1.1";
    }
}

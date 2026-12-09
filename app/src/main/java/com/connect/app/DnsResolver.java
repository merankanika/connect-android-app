package com.connect.app;
import java.io.IOException;
import java.net.*;
import java.util.Random;

/**
 * Минимальный DNS-клиент (A-запись по UDP), чтобы резолвить имена для SOCKS5-клиентов
 * с "удалённым DNS" через ВЫБРАННЫЙ сервер (например, 1.1.1.1), а не через тот, что
 * выдаёт мобильный оператор/роутер по умолчанию. При ошибке/таймауте вызывающий код
 * сам решает, откатываться ли на системный резолвинг.
 *
 * Разбор ответа защищён от битого/враждебного пакета (все границы проверяются), а сокет
 * "connect"'нут к серверу — ответ от другого источника не принимается. Обрезанный ответ
 * (TC) и чужие id отбрасываются, а не трактуются как успех.
 */
public class DnsResolver {
    private static final int DNS_PORT = 53;
    private static final int MAX_ATTEMPTS = 3;
    private static final Random RND = new Random();

    /** @param server IP DNS-сервера (не имя — резолвить его через себя же нельзя). */
    public static InetAddress resolve(String host, String server, int timeoutMs) throws IOException {
        if (host == null || host.length() == 0) throw new IOException("пустое имя");
        if (host.length() > 253) throw new IOException("имя слишком длинное");
        // Литерал IPv4/IPv6 не должен уходить в DNS вообще.
        if (isIpLiteral(host)) return InetAddress.getByName(host);
        if (server == null || server.length() == 0) throw new IOException("не задан DNS-сервер");
        byte[] query = buildQuery(host);
        InetAddress dst = InetAddress.getByName(server);
        if (!(dst instanceof Inet4Address) && !(dst instanceof Inet6Address)) throw new IOException("bad dns server");
        DatagramSocket s = new DatagramSocket();
        try {
            s.setSoTimeout(timeoutMs);
            s.connect(new InetSocketAddress(dst, DNS_PORT)); // принимаем только ответы от своего сервера
            s.send(new DatagramPacket(query, query.length, dst, DNS_PORT));
            int qid = id(query);
            byte[] buf = new byte[4096];
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                s.receive(resp);
                int len = resp.getLength();
                if (len < 12) continue;                                   // заведомо битый
                if (id(buf) != qid) continue;                             // ответ на другой запрос
                if ((buf[2] & 0x80) == 0) continue;                       // QR=0 — это не ответ
                if ((buf[2] & 0x02) != 0) throw new IOException("DNS-ответ обрезан (TC)");
                int rcode = buf[3] & 0x0F;
                if (rcode == 3) throw new IOException("NXDOMAIN: " + host);
                if (rcode != 0) throw new IOException("DNS rcode=" + rcode + " для " + host);
                InetAddress a = parseFirstA(buf, len);
                if (a != null) return a;
                throw new IOException("нет A-записи у " + host);           // empty/NODATA — повторять бессмысленно
            }
            throw new IOException("нет валидного ответа от " + server);
        } finally { s.close(); }
    }

    private static int id(byte[] b) { return ((b[0] & 0xFF) << 8) | (b[1] & 0xFF); }

    private static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) return true;
        if (host.length() == 0 || host.charAt(0) < '0' || host.charAt(0) > '9') return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) return false;
        }
        return true;
    }

    private static byte[] buildQuery(String host) throws IOException {
        String[] parts = host.split("\\.");
        int len = 12 + 1 + 4;
        for (String p : parts) {
            if (p.length() == 0 || p.length() > 63) throw new IOException("некорректное имя: " + host);
            len += 1 + p.length();
        }
        byte[] b = new byte[len];
        int id = RND.nextInt(0xFFFF);
        b[0] = (byte) (id >> 8); b[1] = (byte) id;
        b[2] = 0x01; b[3] = 0x00; // recursion desired
        b[5] = 1; // QDCOUNT=1
        int p = 12;
        for (String part : parts) {
            b[p++] = (byte) part.length();
            for (int i = 0; i < part.length(); i++) b[p++] = (byte) part.charAt(i);
        }
        b[p++] = 0;
        b[p++] = 0; b[p++] = 1; // QTYPE=A
        b[p++] = 0; b[p++] = 1; // QCLASS=IN
        return b;
    }

    /** @return первый A-запись из ANSWER, либо null, если пакета не хватило/записи нет. */
    private static InetAddress parseFirstA(byte[] b, int len) throws IOException {
        int qd = ((b[4] & 0xFF) << 8) | (b[5] & 0xFF);
        int an = ((b[6] & 0xFF) << 8) | (b[7] & 0xFF);
        int p = 12;
        for (int i = 0; i < qd; i++) {
            p = skipName(b, len, p);
            if (p < 0 || p + 4 > len) return null;
            p += 4; // QTYPE + QCLASS
        }
        for (int i = 0; i < an; i++) {
            p = skipName(b, len, p);
            if (p < 0 || p + 10 > len) return null;
            int type = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
            int rdlen = ((b[p + 8] & 0xFF) << 8) | (b[p + 9] & 0xFF);
            p += 10;
            if (p + rdlen > len) return null;
            if (type == 1 && rdlen == 4) {
                return InetAddress.getByAddress(new byte[]{b[p], b[p + 1], b[p + 2], b[p + 3]});
            }
            p += rdlen; // CNAME и прочие — идём дальше по цепочке
        }
        return null;
    }

    /** Позиция сразу за NAME. -1, если имя вышло за границы пакета (битый или трюкацкий ответ). */
    private static int skipName(byte[] b, int len, int p) {
        for (int hops = 0; hops <= 128; hops++) {
            if (p >= len) return -1;
            int n = b[p] & 0xFF;
            if (n == 0) return p + 1;
            if ((n & 0xC0) == 0xC0) return p + 2; // DNS-компрессия (указатель) — в RR всегда в конце имени
            p += 1 + n;
        }
        return -1;
    }
}

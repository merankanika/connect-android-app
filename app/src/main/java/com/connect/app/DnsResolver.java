package com.connect.app;
import java.io.IOException;
import java.net.*;
import java.util.Random;

/**
 * Минимальный DNS-клиент (A-запись по UDP), чтобы резолвить имена для SOCKS5-клиентов
 * с "удалённым DNS" через ВЫБРАННЫЙ сервер (например, 1.1.1.1), а не через тот, что
 * выдаёт мобильный оператор/роутер по умолчанию. При ошибке/таймауте вызывающий код
 * сам решает, откатываться ли на системный резолвинг.
 */
public class DnsResolver {
    public static InetAddress resolve(String host, String server, int timeoutMs) throws IOException {
        byte[] q = buildQuery(host);
        DatagramSocket s = new DatagramSocket();
        try {
            s.setSoTimeout(timeoutMs);
            DatagramPacket req = new DatagramPacket(q, q.length, InetAddress.getByName(server), 53);
            s.send(req);
            byte[] buf = new byte[512];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            s.receive(resp);
            return parseFirstA(buf);
        } finally { s.close(); }
    }
    private static byte[] buildQuery(String host) {
        String[] parts = host.split("\\.");
        int len = 12 + 1 + 4;
        for (String p : parts) len += 1 + p.length();
        byte[] b = new byte[len];
        int id = new Random().nextInt(0xFFFF);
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
    private static InetAddress parseFirstA(byte[] b) throws IOException {
        int qd = ((b[4] & 0xFF) << 8) | (b[5] & 0xFF);
        int an = ((b[6] & 0xFF) << 8) | (b[7] & 0xFF);
        int p = 12;
        for (int i = 0; i < qd; i++) { p = skipName(b, p) + 4; }
        for (int i = 0; i < an; i++) {
            p = skipName(b, p);
            int type = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); p += 2;
            p += 2; // class
            p += 4; // ttl
            int rdlen = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); p += 2;
            if (type == 1 && rdlen == 4) {
                return InetAddress.getByAddress(new byte[]{b[p], b[p + 1], b[p + 2], b[p + 3]});
            }
            p += rdlen;
        }
        throw new IOException("no A record for this name");
    }
    private static int skipName(byte[] b, int p) {
        while (true) {
            int len = b[p] & 0xFF;
            if (len == 0) return p + 1;
            if ((len & 0xC0) == 0xC0) return p + 2; // DNS-компрессия (указатель)
            p += 1 + len;
        }
    }
}

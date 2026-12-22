package com.basa.bashframe;

import java.io.*;
import java.net.*;
import java.security.KeyPair;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;

/** TV: pronalazi mobitel, uparuje se i uzima slike. */
final class Client {
    static final class Denied extends IOException {}
    static final class Missing extends IOException {}
    static final class Busy extends IOException {}
    static final class Phone {
        final String host, id, name;
        Phone(String host, String id, String name) { this.host = host; this.id = id; this.name = name; }
    }
    interface CodeShown { void code(String code); }

    private static Socket connect(String host, int connectMs, int readMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, Proto.TCP), connectMs);
            s.setSoTimeout(readMs);
            return s;
        } catch (IOException e) { s.close(); throw e; }
    }

    static Phone hello(String host, int ms) {
        try (Socket s = connect(host, ms, 2500)) {
            Proto.line(s.getOutputStream(), "HELLO");
            String[] p = Proto.readLine(s.getInputStream(), 512).split(" ");
            if (p.length != 3 || !p[0].equals(Proto.MAGIC)) return null;
            return new Phone(host, p[1], new String(Proto.unhex(p[2]), Proto.U8));
        } catch (Exception e) { return null; }
    }

    /** Zašto se ne može spojiti: "ok", "off" (mobitel se vidi, dijeljenje ugašeno), "blocked" (nema odgovora). */
    static String probe(String host) {
        try (Socket s = connect(host, 5000, 4000)) {
            Proto.line(s.getOutputStream(), "HELLO");
            return Proto.readLine(s.getInputStream(), 512).startsWith(Proto.MAGIC + " ") ? "ok" : "off";
        } catch (ConnectException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            return m.contains("refused") ? "off" : "blocked";
        } catch (Exception e) { return "blocked"; }
    }

    /** Adrese na Wi-Fi-ju, kablu ili hotspotu (bez mobilnog interneta i VPN-a). */
    static List<String> addresses() {
        List<String> r = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || !n.getName().matches("(wlan|swlan|ap|softap|eth|wifi|br).*")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) r.add(a.getHostAddress());
            }
        } catch (SocketException ignored) {}
        return r;
    }

    /** Vraća ključ ili null ako je vlasnik odbio. */
    static byte[] pair(String host, String tvId, String tvName, CodeShown ui) throws Exception {
        try (Socket s = connect(host, 4000, 130000)) {
            KeyPair kp = Proto.newKeys();
            Proto.line(s.getOutputStream(), "PAIR " + tvId + " " + Proto.hex(tvName.getBytes(Proto.U8))
                    + " " + Proto.hex(kp.getPublic().getEncoded()));
            InputStream in = s.getInputStream();
            String[] p = Proto.readLine(in, 2048).split(" ");
            if (!p[0].equals("KEY")) throw new Busy();
            byte[] key = Proto.secret(kp, p[1]);
            ui.code(Proto.code(key));
            return Proto.readLine(in, 16).equals("YES") ? key : null;
        }
    }

    static void get(String host, String tvId, byte[] key, String cmd, OutputStream to) throws IOException {
        try (Socket s = connect(host, 4000, 20000)) {
            InputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            Cipher c;
            try {
                Proto.line(s.getOutputStream(), "REQ " + tvId + " " + Proto.seal(key, cmd));
                String[] p = Proto.readLine(in, 256).split(" ");
                if (p[0].equals("DENIED")) throw new Denied();
                if (!p[0].equals("OK")) throw new Missing();
                c = Proto.body(key, Proto.unhex(p[1]), Cipher.DECRYPT_MODE);
            } catch (java.security.GeneralSecurityException e) { throw new IOException(e); }
            DataInputStream d = new DataInputStream(new CipherInputStream(in, c));
            byte[] buf = new byte[32768];
            int n;
            while ((n = d.readInt()) != 0) {
                if (n < 0 || n > buf.length) throw new IOException("format");
                d.readFully(buf, 0, n);
                to.write(buf, 0, n);
            }
        }
    }

    static byte[] get(String host, String tvId, byte[] key, String cmd) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(65536);
        get(host, tvId, key, cmd, o);
        return o.toByteArray();
    }

    /** wantId == null: bilo koji mobitel. */
    static Phone find(String lastHost, String wantId, boolean scan) {
        if (lastHost != null) {
            Phone p = hello(lastHost, 1500);
            if (fits(p, wantId)) return p;
        }
        Phone p = broadcast(wantId);
        return p != null || !scan ? p : scan(wantId);
    }

    private static boolean fits(Phone p, String id) { return p != null && (id == null || id.equals(p.id)); }

    private static Phone broadcast(String wantId) {
        try (DatagramSocket u = new DatagramSocket()) {
            u.setBroadcast(true);
            byte[] q = (Proto.MAGIC + "?").getBytes(Proto.U8);
            Set<InetAddress> to = new LinkedHashSet<>();
            to.add(InetAddress.getByName("255.255.255.255"));
            for (InterfaceAddress a : lan()) if (a.getBroadcast() != null) to.add(a.getBroadcast());
            for (InetAddress a : to)
                try { u.send(new DatagramPacket(q, q.length, a, Proto.UDP)); } catch (IOException ignored) {}
            u.setSoTimeout(400);
            long end = System.nanoTime() + 1500000000L;
            byte[] buf = new byte[128];
            while (System.nanoTime() < end) {
                DatagramPacket r = new DatagramPacket(buf, buf.length);
                try { u.receive(r); } catch (SocketTimeoutException e) { continue; }
                if (!new String(buf, 0, r.getLength(), Proto.U8).startsWith(Proto.MAGIC + " ")) continue;
                Phone p = hello(r.getAddress().getHostAddress(), 1500);
                if (fits(p, wantId)) return p;
            }
        } catch (IOException ignored) {}
        return null;
    }

    /** Rezerva kad ruter blokira broadcast: provjeri sve adrese u svojoj mreži (do 1022). */
    private static Phone scan(final String wantId) {
        ExecutorService ex = Executors.newFixedThreadPool(32);
        try {
            CompletionService<Phone> cs = new ExecutorCompletionService<>(ex);
            int n = 0;
            for (InterfaceAddress a : lan()) {
                for (final String h : hosts(a.getAddress().getAddress(), a.getNetworkPrefixLength())) {
                    cs.submit(() -> hello(h, 1200));
                    n++;
                }
            }
            for (int i = 0; i < n; i++) {
                Phone p = cs.take().get();
                if (fits(p, wantId)) return p;
            }
        } catch (InterruptedException | ExecutionException ignored) {
        } finally { ex.shutdownNow(); }
        return null;
    }

    static List<String> hosts(byte[] ip, int prefix) {
        int p = Math.max(22, Math.min(prefix <= 0 ? 24 : prefix, 30));
        int me = (ip[0] & 255) << 24 | (ip[1] & 255) << 16 | (ip[2] & 255) << 8 | (ip[3] & 255);
        int size = 1 << (32 - p), net = me & -size;
        List<String> r = new ArrayList<>();
        for (int i = 1; i < size - 1; i++) {
            int x = net + i;
            if (x != me) r.add((x >>> 24) + "." + (x >> 16 & 255) + "." + (x >> 8 & 255) + "." + (x & 255));
        }
        return r;
    }

    private static List<InterfaceAddress> lan() {
        List<InterfaceAddress> r = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a != null && a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()) r.add(a);
            }
        } catch (SocketException ignored) {}
        return r;
    }

    private Client() {}
}

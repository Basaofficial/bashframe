package com.basa.bashframe;

import java.io.*;
import java.net.*;
import java.security.KeyPair;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;

/** Mobitel: šalje original slike TV-u koji je odobren. */
final class Server {
    interface Backend {
        String phoneId();
        String phoneName();
        byte[] key(String tvId);
        /** Pita vlasnika; blokira dok ne odgovori. */
        boolean askPair(String tvId, String tvName, String code);
        void paired(String tvId, String tvName, byte[] key);
        /** null = ne postoji ili nije dozvoljeno. */
        InputStream open(String cmd) throws IOException;
        void seen(String tvId);
    }

    private final Backend b;
    private final ExecutorService pool = new ThreadPoolExecutor(0, 12, 30, TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(), new ThreadPoolExecutor.AbortPolicy());
    private final AtomicBoolean pairing = new AtomicBoolean();
    private volatile boolean run = true;
    private ServerSocket tcp;
    private DatagramSocket udp;

    Server(Backend b) { this.b = b; }

    void start() throws IOException {
        tcp = new ServerSocket();
        tcp.setReuseAddress(true);
        tcp.bind(new InetSocketAddress(Proto.TCP));
        try {
            udp = new DatagramSocket(null);
            udp.setReuseAddress(true);
            udp.bind(new InetSocketAddress(Proto.UDP));
        } catch (IOException e) { udp = null; }
        new Thread(this::acceptLoop, "okvir-tcp").start();
        if (udp != null) new Thread(this::udpLoop, "okvir-udp").start();
    }

    void stop() {
        run = false;
        try { tcp.close(); } catch (Exception ignored) {}
        if (udp != null) udp.close();
        pool.shutdownNow();
    }

    /** Samo kućna mreža: nikad javne adrese (npr. mobilni internet). */
    static boolean local(InetAddress a) {
        return a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress();
    }

    private void udpLoop() {
        byte[] buf = new byte[64];
        while (run) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                udp.receive(p);
                String s = new String(buf, 0, p.getLength(), Proto.U8);
                if (!s.equals(Proto.MAGIC + "?") || !local(p.getAddress())) continue;
                byte[] r = (Proto.MAGIC + " " + b.phoneId()).getBytes(Proto.U8);
                udp.send(new DatagramPacket(r, r.length, p.getSocketAddress()));
            } catch (IOException e) {
                if (run) try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
        }
    }

    private void acceptLoop() {
        while (run) {
            Socket s = null;
            try {
                s = tcp.accept();
                if (!local(s.getInetAddress())) { s.close(); continue; }
                final Socket t = s;
                pool.execute(() -> handle(t));
            } catch (RejectedExecutionException e) {
                try { s.close(); } catch (IOException ignored) {}
            } catch (IOException e) {
                if (run) try { Thread.sleep(200); } catch (InterruptedException ignored) {}
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);
            String[] p = Proto.readLine(in, 4096).split(" ");
            if (p[0].equals("HELLO")) {
                Proto.line(out, Proto.MAGIC + " " + b.phoneId() + " " + Proto.hex(b.phoneName().getBytes(Proto.U8)));
            } else if (p[0].equals("PAIR") && p.length == 4) {
                pair(p, out);
            } else if (p[0].equals("REQ") && p.length == 3) {
                request(p, out);
            }
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private void pair(String[] p, OutputStream out) throws Exception {
        if (!p[1].matches("[0-9a-f]{16}")) return;
        if (!pairing.compareAndSet(false, true)) { Proto.line(out, "BUSY"); return; }
        try {
            String name = new String(Proto.unhex(p[2]), Proto.U8).replaceAll("\\p{Cntrl}", " ");
            if (name.length() > 40) name = name.substring(0, 40);
            KeyPair kp = Proto.newKeys();
            byte[] key = Proto.secret(kp, p[3]);
            Proto.line(out, "KEY " + Proto.hex(kp.getPublic().getEncoded()));
            boolean ok = b.askPair(p[1], name, Proto.code(key));
            if (ok) b.paired(p[1], name, key);
            Proto.line(out, ok ? "YES" : "NO");
        } finally { pairing.set(false); }
    }

    private void request(String[] p, OutputStream out) throws Exception {
        byte[] key = b.key(p[1]);
        String cmd;
        try {
            if (key == null) throw new SecurityException();
            cmd = Proto.open(key, p[2]);
        } catch (Exception e) { Proto.line(out, "DENIED"); return; }
        b.seen(p[1]);
        InputStream src = null;
        try {
            try { src = b.open(cmd); } catch (Exception e) { src = null; }
            if (src == null) { Proto.line(out, "NONE"); return; }
            byte[] iv = Proto.random(16);
            Proto.line(out, "OK " + Proto.hex(iv));
            DataOutputStream d = new DataOutputStream(
                    new CipherOutputStream(out, Proto.body(key, iv, Cipher.ENCRYPT_MODE)));
            byte[] buf = new byte[32768];
            int n;
            while ((n = src.read(buf)) >= 0) {
                if (n == 0) continue;
                d.writeInt(n);
                d.write(buf, 0, n);
            }
            d.writeInt(0); // potvrda da je sve stiglo
            d.close();
        } finally { if (src != null) src.close(); }
    }
}

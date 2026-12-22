package com.basa.bashframe;

import java.io.*;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.*;
import java.security.spec.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.*;

/** Zajednički protokol: uparivanje (ECDH), šifrovani zahtjevi (AES-GCM) i sadržaj (AES-CTR). Bez Android klasa. */
final class Proto {
    static final int TCP = 47821, UDP = 47820;
    static final String MAGIC = "BASHFRAME1";
    static final Charset U8 = Charset.forName("UTF-8");
    private static final SecureRandom RND = new SecureRandom();

    static byte[] random(int n) { byte[] b = new byte[n]; RND.nextBytes(b); return b; }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    static byte[] unhex(String s) {
        if (s.length() % 2 != 0) throw new IllegalArgumentException("hex");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0) throw new EOFException();
            if (o.size() >= max) throw new IOException("predugacko");
            o.write(c);
        }
        return new String(o.toByteArray(), U8);
    }

    static void line(OutputStream out, String s) throws IOException {
        out.write((s + "\n").getBytes(U8));
        out.flush();
    }

    static KeyPair newKeys() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    static byte[] secret(KeyPair mine, String otherPub) throws GeneralSecurityException {
        PublicKey pub = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(unhex(otherPub)));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(mine.getPrivate());
        ka.doPhase(pub, true);
        return sha(ka.generateSecret(), "key");
    }

    /** Šestocifreni kod koji mora biti isti na oba ekrana. */
    static String code(byte[] key) {
        int n = new BigInteger(1, sha(key, "code")).mod(BigInteger.valueOf(1000000)).intValue();
        String s = "00000" + n;
        return s.substring(s.length() - 6);
    }

    private static byte[] sha(byte[] a, String label) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update(a);
            return d.digest(label.getBytes(U8));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String seal(byte[] key, String text) throws GeneralSecurityException {
        byte[] iv = random(12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sha(key, "req"), "AES"), new GCMParameterSpec(128, iv));
        return hex(iv) + hex(c.doFinal(text.getBytes(U8)));
    }

    static String open(byte[] key, String sealed) throws GeneralSecurityException {
        byte[] b = unhex(sealed);
        if (b.length < 28) throw new GeneralSecurityException("kratko");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(sha(key, "req"), "AES"),
                new GCMParameterSpec(128, Arrays.copyOf(b, 12)));
        return new String(c.doFinal(b, 12, b.length - 12), U8);
    }

    static Cipher body(byte[] key, byte[] iv, int mode) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(mode, new SecretKeySpec(sha(key, "body"), "AES"), new IvParameterSpec(iv));
        return c;
    }

    private Proto() {}
}

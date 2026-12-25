package com.mihir.tvhome;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * Minimal ADB client that talks to the TV's own adbd over 127.0.0.1:5555 and runs one shell command
 * (used for "reboot", which a normal app may not do). The first time, the TV asks to allow this key.
 */
final class AdbSelf {
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    interface Status { void say(String s); }

    static void shell(File dir, String cmd, Status st) throws Exception { exec(dir, cmd, st, 5000); }

    /** Runs one shell command and returns its output (stdout+stderr), waiting at most timeoutMs for it to finish. */
    static String exec(File dir, String cmd, Status st, long timeoutMs) throws Exception {
        java.io.ByteArrayOutputStream res = new java.io.ByteArrayOutputStream();
        try (Socket s = new Socket()) {
            DataInputStream in = login(s, dir, st);
            OutputStream out = s.getOutputStream();
            send(out, OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes("UTF-8"));
            long end = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < end) {
                Msg m = read(in);
                if (m.cmd == WRTE) { res.write(m.data); send(out, OKAY, 1, m.arg0, new byte[0]); }
                if (m.cmd == CLSE) break;
            }
        }
        return res.toString("UTF-8");
    }

    /** Follows a command that never ends (logcat), handing over its output line by line, until the socket is closed. */
    static void follow(Socket s, File dir, String cmd, java.util.function.Consumer<String> line) throws Exception {
        DataInputStream in = login(s, dir, m -> { });
        OutputStream out = s.getOutputStream();
        s.setSoTimeout(0);
        send(out, OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes("UTF-8"));
        StringBuilder b = new StringBuilder();
        while (true) {
            Msg m = read(in);
            if (m.cmd == CLSE) return;
            if (m.cmd != WRTE) continue;
            send(out, OKAY, 1, m.arg0, new byte[0]);
            b.append(new String(m.data, "UTF-8"));
            for (int n; (n = b.indexOf("\n")) >= 0; b.delete(0, n + 1)) line.accept(b.substring(0, n).trim());
            if (b.length() > 8192) b.setLength(0);
        }
    }

    /** Connects to this TV's own adbd and signs in. */
    private static DataInputStream login(Socket s, File dir, Status st) throws Exception {
        KeyPair kp = keys(dir);
        s.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
        s.setSoTimeout(90_000);
        OutputStream out = s.getOutputStream();
        DataInputStream in = new DataInputStream(s.getInputStream());
        send(out, CNXN, 0x01000000, 4096, "host::\0".getBytes("UTF-8"));
        boolean sentSig = false, sentKey = false;
        while (true) {
            Msg m = read(in);
            if (m.cmd == CNXN) break;
            if (m.cmd != AUTH) continue;
            if (!sentSig) {
                javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
                c.init(javax.crypto.Cipher.ENCRYPT_MODE, kp.getPrivate());
                c.update(SHA1_PREFIX);
                send(out, AUTH, 2, 0, c.doFinal(m.data));
                sentSig = true;
            } else if (!sentKey) {
                st.say("Zezwól na debugowanie na ekranie TV (zaznacz „Zawsze”)");
                send(out, AUTH, 3, 0, (androidKey((RSAPublicKey) kp.getPublic()) + " tvhome@launcher\0").getBytes("UTF-8"));
                sentKey = true;
            } else throw new IOException("odmowa");
        }
        return in;
    }

    private static final class Msg { int cmd, arg0, arg1; byte[] data; }

    private static Msg read(DataInputStream in) throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = b.getInt(); m.arg0 = b.getInt(); m.arg1 = b.getInt();
        int len = b.getInt();
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    private static void send(OutputStream out, int cmd, int a0, int a1, byte[] data) throws IOException {
        int sum = 0;
        for (byte x : data) sum += x & 0xff;
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(~cmd).put(data);
        out.write(b.array());
        out.flush();
    }

    private static KeyPair keys(File dir) throws Exception {
        File pub = new File(dir, "adbkey.pub.der"), pri = new File(dir, "adbkey.der");
        KeyFactory f = KeyFactory.getInstance("RSA");
        if (pub.exists() && pri.exists()) {
            return new KeyPair(f.generatePublic(new X509EncodedKeySpec(readAll(pub))), f.generatePrivate(new PKCS8EncodedKeySpec(readAll(pri))));
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        try (FileOutputStream o = new FileOutputStream(pub)) { o.write(kp.getPublic().getEncoded()); }
        try (FileOutputStream o = new FileOutputStream(pri)) { o.write(kp.getPrivate().getEncoded()); }
        return kp;
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream i = new FileInputStream(f)) { new DataInputStream(i).readFully(b); }
        return b;
    }

    /** adbd's public-key format: {len words, n0inv, modulus[64], rr[64], exponent}, little-endian, base64. */
    private static String androidKey(RSAPublicKey k) {
        final int words = 64;
        BigInteger r32 = BigInteger.ONE.shiftLeft(32), n = k.getModulus();
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(words * 32).pow(2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words).putInt(n0inv.intValue());
        putWords(b, n, words);
        putWords(b, rr, words);
        b.putInt(k.getPublicExponent().intValue());
        return android.util.Base64.encodeToString(b.array(), android.util.Base64.NO_WRAP);
    }

    private static void putWords(ByteBuffer b, BigInteger v, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < words; i++) { b.putInt(v.and(mask).intValue()); v = v.shiftRight(32); }
    }
}

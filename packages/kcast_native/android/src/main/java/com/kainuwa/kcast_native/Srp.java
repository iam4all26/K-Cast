package com.kainuwa.kcast_native;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * SRP-6a (password-authenticated key exchange) over the RFC 3526 2048-bit group.
 *
 * The PIN is the password. A listener on the network learns nothing that lets
 * them test PIN guesses offline, and both sides end up with the same secret key
 * only if they used the same PIN. That key then protects the video stream.
 */
public final class Srp {
    private Srp() {}

    private static final int LEN = 256; // bytes in a 2048-bit number
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final BigInteger N = new BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74"
        + "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437"
        + "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
        + "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05"
        + "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB"
        + "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
        + "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718"
        + "3995497CEA956AE515D2261898FA051015728E5A8AACAA68FFFFFFFFFFFFFFFF", 16);
    public static final BigInteger G = BigInteger.valueOf(2);
    private static final BigInteger K = bi(sha(pad(N), pad(G)));

    // ---- helpers ----

    static byte[] sha(byte[]... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) d.update(p);
            return d.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static BigInteger bi(byte[] b) {
        return new BigInteger(1, b);
    }

    public static byte[] pad(BigInteger x) {
        byte[] raw = x.toByteArray();
        byte[] out = new byte[LEN];
        if (raw.length > LEN + 1 || (raw.length == LEN + 1 && raw[0] != 0)) {
            throw new IllegalArgumentException("number too large");
        }
        int copy = Math.min(raw.length, LEN);
        System.arraycopy(raw, raw.length - copy, out, LEN - copy, copy);
        return out;
    }

    private static byte[] utf8(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static BigInteger randomSecret() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return bi(b);
    }

    private static BigInteger x(byte[] salt, String password) {
        return bi(sha(salt, sha(utf8("kcast:" + password))));
    }

    private static byte[] m1(byte[] salt, BigInteger a, BigInteger b, byte[] key) {
        byte[] hn = sha(pad(N));
        byte[] hg = sha(pad(G));
        byte[] xor = new byte[hn.length];
        for (int i = 0; i < xor.length; i++) xor[i] = (byte) (hn[i] ^ hg[i]);
        return sha(xor, sha(utf8("kcast")), salt, pad(a), pad(b), key);
    }

    private static byte[] m2(BigInteger a, byte[] m1, byte[] key) {
        return sha(pad(a), m1, key);
    }

    public static byte[] newSalt() {
        byte[] s = new byte[16];
        RANDOM.nextBytes(s);
        return s;
    }

    /** Stored by the broadcaster instead of the PIN itself. */
    public static BigInteger verifier(byte[] salt, String password) {
        return G.modPow(x(salt, password), N);
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) {
            sb.append(Character.forDigit((v >> 4) & 15, 16));
            sb.append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    public static byte[] unhex(String s) {
        if (s == null || s.length() % 2 != 0 || s.length() > 1200) {
            throw new IllegalArgumentException("bad hex");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16);
            int lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("bad hex");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    // ---- broadcaster ----

    public static final class Server {
        private final byte[] salt;
        private final BigInteger v;
        private final BigInteger b = randomSecret();
        private final BigInteger bigB;
        private BigInteger bigA;
        private byte[] key;

        public Server(byte[] salt, BigInteger verifier) {
            this.salt = salt;
            this.v = verifier;
            this.bigB = K.multiply(v).add(G.modPow(b, N)).mod(N);
        }

        public byte[] salt() { return salt; }

        public BigInteger publicB() { return bigB; }

        /** Returns false if the viewer's public value is invalid. */
        public boolean setA(BigInteger a) {
            if (a.mod(N).signum() == 0) return false;
            BigInteger u = bi(sha(pad(a.mod(N)), pad(bigB)));
            if (u.signum() == 0) return false;
            BigInteger s = a.multiply(v.modPow(u, N)).mod(N).modPow(b, N);
            bigA = a.mod(N);
            key = sha(pad(s));
            return true;
        }

        /** Returns the proof to send back, or null if the PIN was wrong. */
        public byte[] verify(byte[] clientProof) {
            if (key == null) return null;
            byte[] expected = m1(salt, bigA, bigB, key);
            if (!MessageDigest.isEqual(expected, clientProof)) return null;
            return m2(bigA, clientProof, key);
        }

        public byte[] key() { return key; }
    }

    // ---- viewer ----

    public static final class Client {
        private final String password;
        private final BigInteger a = randomSecret();
        private final BigInteger bigA = G.modPow(a, N);
        private byte[] key;
        private byte[] proof;
        private BigInteger bigB;

        public Client(String password) {
            this.password = password;
        }

        public BigInteger publicA() { return bigA; }

        /** Returns the proof to send, or null if the broadcaster's values are invalid. */
        public byte[] process(byte[] salt, BigInteger serverB) {
            if (serverB.mod(N).signum() == 0) return null;
            bigB = serverB.mod(N);
            BigInteger u = bi(sha(pad(bigA), pad(bigB)));
            if (u.signum() == 0) return null;
            BigInteger x = x(salt, password);
            BigInteger base = bigB.subtract(K.multiply(G.modPow(x, N)).mod(N)).mod(N);
            BigInteger s = base.modPow(a.add(u.multiply(x)), N);
            key = sha(pad(s));
            proof = m1(salt, bigA, bigB, key);
            return proof;
        }

        /** True only if the broadcaster proved it knew the same PIN. */
        public boolean verifyServer(byte[] serverProof) {
            if (key == null || proof == null) return false;
            return MessageDigest.isEqual(m2(bigA, proof, key), serverProof);
        }

        public byte[] key() { return key == null ? null : Arrays.copyOf(key, key.length); }
    }
}

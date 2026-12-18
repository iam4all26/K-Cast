package com.kainuwa.kcast_native;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protects one direction of one viewer's stream with AES-256-GCM.
 *
 * The nonce is a counter, so a packet that is repeated, reordered or removed
 * by someone on the network fails to open. The packet type and timestamp are
 * authenticated too.
 */
public final class SessionCipher {
    public static final int TAG_BYTES = 16;

    private final SecretKeySpec key;
    private long counter = 0;

    public SessionCipher(byte[] sessionKey, String label) {
        this.key = new SecretKeySpec(hkdf(sessionKey, label), "AES");
    }

    private static byte[] hmac(byte[] k, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(k, "HmacSHA256"));
        for (byte[] p : parts) mac.update(p);
        return mac.doFinal();
    }

    /** HKDF-SHA256 (RFC 5869), 32 bytes out. */
    static byte[] hkdf(byte[] ikm, String label) {
        try {
            byte[] prk = hmac(new byte[32], ikm);
            return hmac(prk, label.getBytes(java.nio.charset.StandardCharsets.UTF_8), new byte[] {1});
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] nonce() {
        ByteBuffer bb = ByteBuffer.allocate(12);
        bb.putInt(0);
        bb.putLong(counter);
        return bb.array();
    }

    private static byte[] nonceAt(long seq) {
        ByteBuffer bb = ByteBuffer.allocate(12);
        bb.putInt(1); // different nonce space from the in-order counter above
        bb.putLong(seq);
        return bb.array();
    }

    /**
     * For datagrams, which can be lost or arrive out of order: the caller gives a
     * number that is never used twice. The type and timestamp are still authenticated.
     */
    public byte[] sealAt(int type, long pts, byte[] plain, long seq) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonceAt(seq)));
            c.updateAAD(aad(type, pts));
            return c.doFinal(plain);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Throws if the datagram data was changed or belongs to another number. */
    public byte[] openAt(int type, long pts, byte[] sealed, long seq) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonceAt(seq)));
        c.updateAAD(aad(type, pts));
        return c.doFinal(sealed);
    }

    private static byte[] aad(int type, long pts) {
        ByteBuffer bb = ByteBuffer.allocate(9);
        bb.put((byte) type);
        bb.putLong(pts);
        return bb.array();
    }

    /** Output is ciphertext followed by the 16-byte tag. */
    public byte[] seal(int type, long pts, byte[] plain) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce()));
            c.updateAAD(aad(type, pts));
            byte[] out = c.doFinal(plain);
            counter++;
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Throws if the packet was changed, repeated or arrived out of order. */
    public byte[] open(int type, long pts, byte[] sealed) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce()));
        c.updateAAD(aad(type, pts));
        byte[] out = c.doFinal(sealed);
        counter++;
        return out;
    }
}

package com.qirsh.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Encrypts small secrets for the database (AES-GCM). What was closed for one owner doesn't open for another. */
public final class SecretBox {

    public static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom random = new SecureRandom();
    private final SecretKey encryption;
    private final SecretKey hashing;

    /** Without a key, {@link #isUsable} is false and the rest fails. */
    public SecretBox(byte[] key) {
        // Two keys from the one, because a key should do only one job.
        encryption = key == null ? null : new SecretKeySpec(hmac(new SecretKeySpec(key, "HmacSHA256"), "encrypt"), "AES");
        hashing = key == null ? null : new SecretKeySpec(hmac(new SecretKeySpec(key, "HmacSHA256"), "hash"), "HmacSHA256");
    }

    public boolean isUsable() {
        return encryption != null;
    }

    public byte[] close(byte[] secret, long owner) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] closed = run(Cipher.ENCRYPT_MODE, nonce, secret, 0, owner);
        return ByteBuffer.allocate(NONCE_BYTES + closed.length).put(nonce).put(closed).array();
    }

    public byte[] open(byte[] closed, long owner) {
        return run(Cipher.DECRYPT_MODE, closed, closed, NONCE_BYTES, owner);
    }

    /** Can't be tried out without our key, so also short codes can be stored this way. */
    public String hash(String text) {
        return HexFormat.of().formatHex(hmac(hashing, text));
    }

    /** The nonce is the first bytes of {@code nonce}. */
    private byte[] run(int mode, byte[] nonce, byte[] input, int from, long owner) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, encryption, new GCMParameterSpec(TAG_BITS, nonce, 0, NONCE_BYTES));
            cipher.updateAAD(ByteBuffer.allocate(Long.BYTES).putLong(owner).array());
            return cipher.doFinal(input, from, input.length - from);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(SecretKey key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

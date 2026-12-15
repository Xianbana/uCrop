package com.yalantis.ucrop.interstitial;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okio.ByteString;

final class InterstitialConfigCipher {
    static final String PREFIX = "gcm1:";
    static final int NONCE_BYTES = 12;
    static final int TAG_BYTES = 16;
    // Shared with the publisher and distributed in the SDK.
    private static final String KEY_BASE64 = "muIBe3VNa2PBrrNtI/sChRBtRALRrF0puDiOQtucoQM=";

    private InterstitialConfigCipher() {}

    static String open(String text, int maxJsonBytes) throws IOException {
        String sealed = text.trim();
        if (!sealed.startsWith(PREFIX)) throw new IOException("Invalid interstitial config format");
        ByteString payload = ByteString.decodeBase64(sealed.substring(PREFIX.length()));
        int overhead = NONCE_BYTES + TAG_BYTES;
        if (payload == null || payload.size() <= overhead || payload.size() > maxJsonBytes + overhead) {
            throw new IOException("Invalid interstitial config size");
        }
        byte[] bytes = payload.toByteArray();
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] key = ByteString.decodeBase64(KEY_BASE64).toByteArray();
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BYTES * 8, bytes, 0, NONCE_BYTES));
            byte[] json = cipher.doFinal(bytes, NONCE_BYTES, bytes.length - NONCE_BYTES);
            return new String(json, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException error) {
            throw new IOException("Could not decrypt interstitial config", error);
        }
    }
}

package com.yalantis.ucrop.interstitial;

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.annotation.RequiresApi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Used only by the outbox worker. The key stays in the host application's Android Keystore. */
final class EventCipher {
    private static final String PREFIX = "gcm1:";
    private static final String ALIAS = "com.yalantis.ucrop.events.v1";
    private static final String PROVIDER = "AndroidKeyStore";

    private EventCipher() {}

    static String seal(String json) throws GeneralSecurityException, IOException {
        // Android Keystore added symmetric keys in API 23.
        if (Build.VERSION.SDK_INT < 23) return json;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        return PREFIX + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    static String open(String stored) throws GeneralSecurityException, IOException {
        if (stored.startsWith("{")) return stored; // Pending rows from older versions.
        if (!stored.startsWith(PREFIX) || Build.VERSION.SDK_INT < 23) throw new AEADBadTagException();
        String[] parts = stored.split(":", -1);
        if (parts.length != 3) throw new AEADBadTagException();
        byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
        byte[] body = Base64.decode(parts[2], Base64.NO_WRAP);
        if (iv.length != 12 || body.length < 16) throw new AEADBadTagException();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
    }

    @RequiresApi(23)
    private static synchronized SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}

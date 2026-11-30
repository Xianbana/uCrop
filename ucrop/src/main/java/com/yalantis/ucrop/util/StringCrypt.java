package com.yalantis.ucrop.util;

import androidx.annotation.Nullable;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import okio.ByteString;

/** UTF-8 string encoding compatible with PureMusic's StringCrypt. */
public final class StringCrypt {
    private static final byte[] KEY = createKey();

    private StringCrypt() { }

    public static String StringEnc(String value) {
        return ByteString.of(xor(value.getBytes(StandardCharsets.UTF_8))).base64();
    }

    @Nullable
    public static String StringDec(String value) {
        ByteString encoded = ByteString.decodeBase64(value);
        if (encoded == null) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(xor(encoded.toByteArray()))).toString();
        } catch (CharacterCodingException error) {
            return null;
        }
    }

    private static byte[] xor(byte[] input) {
        for (int i = 0; i < input.length; i++) input[i] ^= KEY[i % KEY.length];
        return input;
    }

    private static byte[] createKey() {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest("yGHKsyGH".getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}

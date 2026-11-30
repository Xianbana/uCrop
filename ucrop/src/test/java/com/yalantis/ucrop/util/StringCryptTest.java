package com.yalantis.ucrop.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class StringCryptTest {
    @Test public void matchesPureMusicKnownValuesInBothDirections() {
        assertEquals("Asia/Shanghai", StringCrypt.StringDec("W3u+U18cqg5P5lzgNA=="));
        assertEquals("W3u+U18cqg5P5lzgNA==", StringCrypt.StringEnc("Asia/Shanghai"));
        assertEquals("eWe6HBEhph1O6FCvK8bMOT10Iw==", StringCrypt.StringEnc("com.android.vending"));
    }

    @Test public void roundTripsUtf8AndRejectsMalformedBase64() {
        String text = "你好，音乐 🎵";
        assertEquals(text, StringCrypt.StringDec(StringCrypt.StringEnc(text)));
        assertNull(StringCrypt.StringDec("!"));
    }
}

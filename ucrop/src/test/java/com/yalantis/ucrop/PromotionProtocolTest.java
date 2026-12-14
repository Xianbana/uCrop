package com.yalantis.ucrop;

import org.junit.Test;
import okhttp3.HttpUrl;
import static org.junit.Assert.*;

public class PromotionProtocolTest {
    private HttpUrl inner(String link) {
        HttpUrl outer = HttpUrl.get(link);
        assertEquals("play.google.com", outer.host());
        return HttpUrl.get("https://referrer.local/?" + outer.queryParameter("referrer"));
    }

    @Test public void passesSourceIdentityAndPopupMetadata() {
        String link = PromotionProtocol.buildLink(PromotionProtocol.DEFAULT_TARGET_PACKAGE,
                "1000", "source-user", "popup-1", "2", "zh", false);
        assertEquals("com.xianban.dora.music", HttpUrl.get(link).queryParameter("id"));
        HttpUrl referrer = inner(link);
        assertEquals("xianban", referrer.queryParameter("promo_code"));
        assertEquals("1000", referrer.queryParameter("invite_code"));
        assertEquals("source-user", referrer.queryParameter("user_id"));
        assertEquals("popup-1", referrer.queryParameter("impression_id"));
        assertEquals("2", referrer.queryParameter("content_id"));
        assertEquals("zh", referrer.queryParameter("locale"));
        assertNull(referrer.queryParameter("test"));
    }

    @Test public void preservesReservedCharactersAcrossBothEncodingLayers() {
        String user = "user&=+% 中文";
        String customPackage = "com.example.notes";
        String link = PromotionProtocol.buildLink(customPackage, "1000", user, "a&b", null, null, true);
        assertEquals(customPackage, HttpUrl.get(link).queryParameter("id"));
        assertEquals(customPackage, PromotionProtocol.listing(customPackage).queryParameter("id"));
        HttpUrl referrer = inner(link);
        assertEquals(user, referrer.queryParameter("user_id"));
        assertEquals("a&b", referrer.queryParameter("impression_id"));
        assertEquals("1", referrer.queryParameter("test"));
        assertNull(referrer.queryParameter("content_id"));
    }

    @Test public void rejectsInvalidSourceOrIdentity() {
        for (String source : new String[]{"0", "01", "pure", ""}) {
            try { PromotionProtocol.buildLink(PromotionProtocol.DEFAULT_TARGET_PACKAGE, source, "u", "p", null, null, false); fail(source); }
            catch (IllegalArgumentException expected) { }
        }
        try { PromotionProtocol.buildLink(PromotionProtocol.DEFAULT_TARGET_PACKAGE, "1000", " ", "p", null, null, false); fail(); }
        catch (IllegalArgumentException expected) { }
    }
}

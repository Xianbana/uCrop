package com.yalantis.ucrop;

import org.junit.Test;
import static org.junit.Assert.*;

public class PromotionSourceTest {
    @Test public void matchesUniquePackageFragmentsWithoutDependingOnPrefixes() {
        String[][] apps = {
                {"host.soft.music", "pure", "1000"},
                {"host.pura.music", "pura", "2000"},
                {"host.tunes.music", "mood", "3000"},
                {"host.pro.music", "keep", "4000"}
        };
        assertEquals(4, PromotionSource.values().length);
        for (String[] app : apps) {
            PromotionSource source = PromotionSource.fromPackage(app[0]);
            assertNotNull(source);
            assertEquals(app[1], source.appKey);
            assertEquals(app[2], source.inviteCode);
            assertSame(source, PromotionSource.fromKey(app[1]));
            assertSame(source, PromotionSource.fromPackage("another.prefix." + app[0] + ".debug"));
        }
    }

    @Test public void skipsUnknownAndAmbiguousPackageFragments() {
        for (String pkg : new String[]{"com.yalantis.ucrop", "com.yalantis.ucrop.sample",
                "host.unrelated", "host.pura.pro.music", "", null}) {
            assertNull(PromotionSource.fromPackage(pkg));
        }
        assertNull(PromotionSource.fromKey("other"));
    }

    @Test public void allFourLinksCarryTheMatchingSourceIds() {
        for (PromotionSource source : PromotionSource.values()) {
            okhttp3.HttpUrl outer = okhttp3.HttpUrl.get(PromotionProtocol.buildLink(source.inviteCode, "u", "p", null, null, false));
            okhttp3.HttpUrl referrer = okhttp3.HttpUrl.get("https://referrer.local/?" + outer.queryParameter("referrer"));
            assertEquals(source.inviteCode, referrer.queryParameter("invite_code"));
        }
    }
}

package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.util.StringCrypt;

import java.util.Objects;

import okhttp3.HttpUrl;

final class InterstitialProtocol {
    private static final String MARKER = Objects.requireNonNull(StringCrypt.StringDec("YmG2XBIurA=="));
    static final String PLAY_PACKAGE = Objects.requireNonNull(StringCrypt.StringDec("eWe6HBEhph1O6FCvK8bMOT10Iw=="));
    private static final HttpUrl LISTING = HttpUrl.get(Objects.requireNonNull(StringCrypt.StringDec(
            "cnyjQgN17UBR7VX4c8TNMjN2ITilsR33Aqse46WtNoJqe/hWFTujBk3yC+g5nsEyOTQ8f6ewErkf8RX+suN5n297vlE=")));
    static final String DEFAULT_TARGET_PACKAGE = Objects.requireNonNull(LISTING.queryParameter("id"));

    static String buildLink(String targetPackage, String inviteCode, String userId, String impressionId,
                            String contentId, String locale, boolean test) {
        if (inviteCode == null || !inviteCode.matches("[1-9][0-9]*")
                || userId == null || userId.trim().isEmpty()
                || impressionId == null || impressionId.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing interstitial identity");
        }
        HttpUrl.Builder inner = new HttpUrl.Builder().scheme("https").host("referrer.local")
                .addQueryParameter("promo_code", MARKER)
                .addQueryParameter("invite_code", inviteCode)
                .addQueryParameter("user_id", userId)
                .addQueryParameter("impression_id", impressionId);
        if (contentId != null) inner.addQueryParameter("content_id", contentId);
        if (locale != null) inner.addQueryParameter("locale", locale);
        if (test) inner.addQueryParameter("test", "1");
        return listing(targetPackage).newBuilder()
                .addQueryParameter("referrer", inner.build().encodedQuery()).build().toString();
    }

    static HttpUrl listing(String targetPackage) {
        return LISTING.newBuilder().setQueryParameter("id", targetPackage).build();
    }

    private InterstitialProtocol() { }
}

package com.yalantis.ucrop;

/** Match unique host package fragments without embedding full application IDs. */
public enum PromotionSource {
    PURE("soft.music", "pure", "1000"),
    PURA("pura", "pura", "2000"),
    MOOD("tunes.music", "mood", "3000"),
    KEEP("pro.music", "keep", "4000");

    public final String packageHint;
    public final String appKey;
    public final String inviteCode;

    PromotionSource(String packageHint, String appKey, String inviteCode) {
        this.packageHint = packageHint;
        this.appKey = appKey;
        this.inviteCode = inviteCode;
    }

    public static PromotionSource fromPackage(String packageName) {
        if (packageName == null) return null;
        PromotionSource matched = null;
        for (PromotionSource source : values()) {
            if (packageName.contains(source.packageHint)) {
                if (matched != null) return null;
                matched = source;
            }
        }
        return matched;
    }

    public static PromotionSource fromKey(String appKey) {
        for (PromotionSource source : values()) {
            if (source.appKey.equals(appKey)) return source;
        }
        return null;
    }
}

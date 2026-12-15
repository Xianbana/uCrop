package com.yalantis.ucrop;

import okhttp3.OkHttpClient;

public final class TestClients {
    private TestClients() {}
    public static void set(OkHttpClient client) {
        OkHttpClientStore.INSTANCE.setClient(client);
    }
}

package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.os.Bundle;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import java.util.Locale;

/** Test-only host: deliberately has no AppCompat or Material component theme. */
public class InterstitialHostActivity extends ComponentActivity {
    static float previewFontScale = 1f;
    static Locale previewLocale = Locale.SIMPLIFIED_CHINESE;
    static boolean previewNight;

    static Context pureHost(Context context) {
        return new ContextWrapper(context) {
            @Override public String getPackageName() { return "test.remote.host"; }
        };
    }

    @Override public Context getApplicationContext() {
        Context app = super.getApplicationContext();
        String host = getIntent() == null ? null : getIntent().getStringExtra("simulatedHost");
        if (host != null) return new ContextWrapper(app) {
            @Override public String getPackageName() { return host; }
        };
        return getIntent() != null && getIntent().getBooleanExtra("production", false) ? pureHost(app) : app;
    }

    @Override protected void attachBaseContext(Context base) {
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(previewLocale);
        config.fontScale = previewFontScale;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (previewNight ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        super.attachBaseContext(base.createConfigurationContext(config));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        if (getIntent().getBooleanExtra("appcompat", false)) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar);
        }
        super.onCreate(savedInstanceState);
        TextView title = new TextView(this);
        title.setText("推广弹窗本地预览");
        title.setTextSize(20);
        title.setPadding(32, 64, 32, 0);
        setContentView(title);
    }
}

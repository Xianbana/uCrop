package com.yalantis.ucrop.interstitial;

import com.yalantis.ucrop.R;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.activity.ComponentActivity;

/** Platform window with a complete private theme, independent of the host's UI toolkit. */
final class InterstitialDialog extends Dialog {
    private final ComponentActivity activity;

    InterstitialDialog(ComponentActivity activity) {
        super(isolatedContext(activity), R.style.ucrop_InterstitialDialog);
        this.activity = activity;
    }

    private static Context isolatedContext(Context context) {
        return new ContextThemeWrapper(context, R.style.ucrop_InterstitialDialog) {
            private Resources.Theme dialogTheme;

            @Override public Resources.Theme getTheme() {
                if (dialogTheme == null) {
                    dialogTheme = getResources().newTheme();
                    dialogTheme.applyStyle(R.style.ucrop_InterstitialDialog, true);
                }
                return dialogTheme;
            }
        };
    }

    @Override protected void onStart() {
        super.onStart();
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        window.setDimAmount(0.45f);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        Rect visible = new Rect();
        activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
        float density = getContext().getResources().getDisplayMetrics().density;
        int width = Math.min(visible.width(), Math.round(560 * density));
        int heightLimit = Math.round(visible.height() * 0.9f);
        if (width <= 0 || heightLimit <= 0) throw new IllegalStateException("Interstitial host has no visible area");
        View content = findViewById(R.id.ucrop_interstitial_root);
        content.setClipToOutline(true);
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST));
        if (content.getMeasuredHeight() <= 0) throw new IllegalStateException("Interstitial window has no visible content");
        window.setLayout(width, Math.min(content.getMeasuredHeight(), heightLimit));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
}

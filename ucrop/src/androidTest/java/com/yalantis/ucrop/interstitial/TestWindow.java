package com.yalantis.ucrop.interstitial;

import android.os.ParcelFileDescriptor;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.IOException;

/** Optional foreground bootstrap for test devices with background launch restrictions. */
final class TestWindow {
    private TestWindow() {}

    static void prepare() throws IOException {
        if ("true".equals(InstrumentationRegistry.getArguments().getString("foregroundTest"))) {
            try (ParcelFileDescriptor.AutoCloseInputStream output =
                         new ParcelFileDescriptor.AutoCloseInputStream(
                                 InstrumentationRegistry.getInstrumentation().getUiAutomation()
                                         .executeShellCommand("am start -W -n com.yalantis.ucrop.test/android.app.Activity"))) {
                while (output.read() != -1) { /* Wait for the foreground window. */ }
            }
        }
    }
}

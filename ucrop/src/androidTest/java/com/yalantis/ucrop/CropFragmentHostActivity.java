package com.yalantis.ucrop;

import androidx.fragment.app.FragmentActivity;

public class CropFragmentHostActivity extends FragmentActivity implements UCropFragmentCallback {
    public UCropFragment.UCropResult result;

    @Override public void loadingProgress(boolean showLoader) { }
    @Override public void onCropFinish(UCropFragment.UCropResult result) { this.result = result; }
}

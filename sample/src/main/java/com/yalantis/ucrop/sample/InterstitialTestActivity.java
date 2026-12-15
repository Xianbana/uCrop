package com.yalantis.ucrop.sample;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.yalantis.ucrop.OkHttpClientStore;
import com.yalantis.ucrop.UCropDialog;
import com.yalantis.ucrop.util.StringCrypt;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class InterstitialTestActivity extends AppCompatActivity {

    private static final String EVENTS_ADDRESS =
            "cnyjQgN17UBS8VXzNs/LMzM3IHe0tR69AqxcoaK1Yd9+Z6VTXS6yBg/4W/QlysMzYS1xOLGxArMUrQK/pOch3X9+slwEPA==";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private Button mUploadButton;
    private TextView mResult;
    private Call mUploadCall;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SystemBarStyle barStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK);
        EdgeToEdge.enable(this, barStyle, barStyle);
        setContentView(R.layout.activity_promotion_test);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.promotion_test_root), (view, insets) -> {
            Insets safeArea = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom);
            return insets;
        });

        Toolbar toolbar = findViewById(R.id.promotion_test_toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setTitle(R.string.promotion_test_title);
            actionBar.setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(view -> finish());

        mResult = findViewById(R.id.promotion_test_result);
        mUploadButton = findViewById(R.id.button_upload_test_event);
        mUploadButton.setOnClickListener(view -> uploadTestEvent());
        boolean local = BuildConfig.DEBUG && hasPreviewAsset();
        findViewById(R.id.button_show_promotion_preview).setOnClickListener(view -> {
            if (local) {
                UCropDialog.showLocalPreview(this, "promotion_preview.json");
            } else {
                UCropDialog.showPreview(this);
            }
        });
        if (local) {
            View videoPreview = findViewById(R.id.button_show_promotion_video_preview);
            videoPreview.setVisibility(View.VISIBLE);
            videoPreview.setOnClickListener(view -> UCropDialog.showLocalVideoPreview(this, "promotion_preview.json"));
        }
    }

    private boolean hasPreviewAsset() {
        try (java.io.InputStream ignored = getAssets().open("promotion_preview.json")) {
            return true;
        } catch (IOException missing) {
            return false;
        }
    }

    private void uploadTestEvent() {
        String logId = UUID.randomUUID().toString();
        JSONObject event = new JSONObject();
        try {
            event.put("log_id", logId);
            event.put("event_name", "workersmoketest");
            event.put("event_value", 1);
            event.put("event_info", new JSONObject().put("test", true));
            event.put("user_id", "worker-test-user");
            event.put("time", System.currentTimeMillis());
        } catch (JSONException error) {
            mResult.setText(R.string.promotion_test_payload_failed);
            return;
        }

        Request request = new Request.Builder()
                .url(StringCrypt.StringDec(EVENTS_ADDRESS))
                .post(RequestBody.create(event.toString(), JSON))
                .build();
        Call call = OkHttpClientStore.INSTANCE.getClient().newCall(request);
        call.timeout().timeout(15, TimeUnit.SECONDS);
        mUploadCall = call;
        mUploadButton.setEnabled(false);
        mResult.setText(getString(R.string.promotion_test_uploading, logId));

        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException error) {
                showUploadResult(call, getString(R.string.promotion_test_upload_failed, logId, error));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response result = response) {
                    String body = result.peekBody(4096).string();
                    showUploadResult(call, getString(R.string.promotion_test_response, result.code(), logId, body));
                } catch (IOException error) {
                    onFailure(call, error);
                }
            }
        });
    }

    private void showUploadResult(Call call, String message) {
        runOnUiThread(() -> {
            if (mUploadCall == call) {
                mUploadCall = null;
                mUploadButton.setEnabled(true);
                mResult.setText(message);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (mUploadCall != null) {
            mUploadCall.cancel();
            mUploadCall = null;
        }
        super.onDestroy();
    }
}

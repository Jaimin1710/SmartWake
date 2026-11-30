package com.sololine.smartwake.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.ImageButton;

import com.sololine.smartwake.R;
import com.sololine.smartwake.SmartWakeConfig;
import com.sololine.smartwake.ads.SmartWakeAdManager;
import com.sololine.smartwake.analytics.SmartWakeAnalytics;
import com.sololine.smartwake.model.SmartWakeRemoteModel;
import com.sololine.smartwake.net.SmartWakeApiClient;

/**
 * Post-unlock bottom dialog controlled by server {@code showdialog}.
 * Slides up from bottom with ad + top-right X close.
 */
public class SmartWakeUnlockDialogActivity extends Activity {

    private static final String TAG = "SmartWake";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean sLaunching;

    private View sheet;
    private ViewGroup adContainer;
    private boolean closing;

    public static void launchIfEnabled(Context context) {
        if (context == null || sLaunching) return;
        try {
            String json = SmartWakeConfig.getLastConfigJson(context);
            if (json == null || json.trim().isEmpty()) return;
            SmartWakeRemoteModel model = SmartWakeApiClient.parseConfigJson(json);
            if (model == null || !model.showDialog) {
                Log.d(TAG, "UnlockDialog skip showdialog=false");
                return;
            }
            if (!model.showAd) {
                Log.d(TAG, "UnlockDialog skip show_ad=false");
                return;
            }

            sLaunching = true;
            Context app = context.getApplicationContext();
            Intent intent = new Intent(app, SmartWakeUnlockDialogActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            app.startActivity(intent);
            Log.d(TAG, "UnlockDialog launched");
            MAIN.postDelayed(() -> sLaunching = false, 1500);
        } catch (Throwable t) {
            sLaunching = false;
            Log.e(TAG, "UnlockDialog launch failed: " + t.getMessage(), t);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(R.anim.smartwake_fade_in, 0);
        setContentView(R.layout.activity_smart_wake_unlock_dialog);

        View root = findViewById(R.id.smartwake_unlock_dialog_root);
        sheet = findViewById(R.id.smartwake_unlock_sheet);
        adContainer = findViewById(R.id.smartwake_unlock_ad_container);
        ImageButton btnClose = findViewById(R.id.smartwake_unlock_btn_close);

        if (sheet != null) {
            Animation slideIn = AnimationUtils.loadAnimation(this, R.anim.smartwake_slide_in_bottom);
            sheet.startAnimation(slideIn);
        }

        if (root != null) {
            root.setOnClickListener(v -> closeWithAnimation());
        }
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> closeWithAnimation());
        }
        // Prevent sheet taps from closing via root
        if (sheet != null) {
            sheet.setOnClickListener(v -> { /* consume */ });
        }

        loadAdIntoSheet();
    }

    private void loadAdIntoSheet() {
        String json = SmartWakeConfig.getLastConfigJson(this);
        SmartWakeRemoteModel model = SmartWakeApiClient.parseConfigJson(json);
        if (model == null || !model.showAd || adContainer == null) {
            finish();
            return;
        }

        adContainer.setVisibility(View.VISIBLE);
        SmartWakeAdManager.showCachedAdOnly(this, adContainer, model, new SmartWakeAdManager.AdLoadCallback() {
            @Override
            public void onAdLoaded(View adView) {
                Log.d(TAG, "UnlockDialog ad loaded");
                if (adContainer != null) adContainer.setVisibility(View.VISIBLE);
            }

            @Override
            public void onAdFailedAll() {
                Log.w(TAG, "UnlockDialog no ad — closing");
                // User asked: show when ads loaded; if none, don't keep empty dialog
                closeWithAnimation();
            }

            @Override
            public void onAdClicked() {
                Log.d(TAG, "UnlockDialog ad clicked → close");
                SmartWakeAnalytics.logEvent(SmartWakeUnlockDialogActivity.this,
                        SmartWakeAnalytics.EVENT_AD_CLICK, null);
                // Let destination open, then close sheet
                MAIN.postDelayed(() -> closeWithAnimation(), 400);
            }
        });
    }

    private void closeWithAnimation() {
        if (closing || isFinishing()) return;
        closing = true;
        if (sheet != null) {
            Animation slideOut = AnimationUtils.loadAnimation(this, R.anim.smartwake_slide_out_bottom);
            slideOut.setAnimationListener(new Animation.AnimationListener() {
                @Override public void onAnimationStart(Animation animation) { }
                @Override public void onAnimationRepeat(Animation animation) { }
                @Override
                public void onAnimationEnd(Animation animation) {
                    finish();
                    overridePendingTransition(0, R.anim.smartwake_fade_out);
                }
            });
            sheet.startAnimation(slideOut);
        } else {
            finish();
            overridePendingTransition(0, R.anim.smartwake_fade_out);
        }
    }

    @Override
    public void onBackPressed() {
        closeWithAnimation();
    }
}

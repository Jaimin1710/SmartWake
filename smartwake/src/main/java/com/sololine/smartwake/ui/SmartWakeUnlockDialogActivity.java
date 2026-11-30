package com.sololine.smartwake.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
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

    private View root;
    private View sheet;
    private ViewGroup adContainer;
    private boolean closing;
    private boolean dialogVisible;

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
            Log.d(TAG, "UnlockDialog launched (hidden until ad loads)");
            MAIN.postDelayed(() -> sLaunching = false, 1500);
        } catch (Throwable t) {
            sLaunching = false;
            Log.e(TAG, "UnlockDialog launch failed: " + t.getMessage(), t);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // No enter animation yet — only show after ad success
        overridePendingTransition(0, 0);
        setContentView(R.layout.activity_smart_wake_unlock_dialog);

        root = findViewById(R.id.smartwake_unlock_dialog_root);
        sheet = findViewById(R.id.smartwake_unlock_sheet);
        adContainer = findViewById(R.id.smartwake_unlock_ad_container);
        ImageButton btnClose = findViewById(R.id.smartwake_unlock_btn_close);

        // Keep fully invisible until ad loads — fail = user never sees dialog
        if (root != null) {
            root.setVisibility(View.INVISIBLE);
            root.setAlpha(0f);
        }
        if (sheet != null) {
            sheet.setVisibility(View.INVISIBLE);
        }

        applyNavBarInsetsToSheet();

        if (root != null) {
            root.setOnClickListener(v -> closeWithAnimation());
        }
        if (btnClose != null) {
            btnClose.setOnClickListener(v -> closeWithAnimation());
        }
        if (sheet != null) {
            sheet.setOnClickListener(v -> { /* consume */ });
        }

        loadAdIntoSheet();
    }

    /** Keep ad CTA above system nav / gesture / back bar. */
    private void applyNavBarInsetsToSheet() {
        if (sheet == null) return;
        final int baseBottomPx = (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 24f, getResources().getDisplayMetrics());

        sheet.setOnApplyWindowInsetsListener((v, insets) -> {
            int navBottom = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                navBottom = sys.bottom;
            } else {
                navBottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
                    baseBottomPx + Math.max(navBottom, 0));
            return insets;
        });
        sheet.requestApplyInsets();

        // Fallback if insets arrive late / zero on some OEMs
        sheet.post(() -> {
            int nav = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = getWindow() != null ? getWindow().getDecorView() : null;
                if (decor != null && decor.getRootWindowInsets() != null) {
                    WindowInsets wi = decor.getRootWindowInsets();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        nav = wi.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    } else {
                        nav = wi.getSystemWindowInsetBottom();
                    }
                }
            }
            if (nav <= 0) {
                // Common gesture/nav height fallback (~48dp)
                nav = (int) TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 48f, getResources().getDisplayMetrics());
            }
            sheet.setPadding(sheet.getPaddingLeft(), sheet.getPaddingTop(),
                    sheet.getPaddingRight(), baseBottomPx + nav);
        });
    }

    private void loadAdIntoSheet() {
        String json = SmartWakeConfig.getLastConfigJson(this);
        SmartWakeRemoteModel model = SmartWakeApiClient.parseConfigJson(json);
        if (model == null || !model.showAd || adContainer == null) {
            finishSilently();
            return;
        }

        adContainer.setVisibility(View.VISIBLE);
        SmartWakeAdManager.showCachedAdOnly(this, adContainer, model, new SmartWakeAdManager.AdLoadCallback() {
            @Override
            public void onAdLoaded(View adView) {
                Log.d(TAG, "UnlockDialog ad loaded → show dialog");
                if (adContainer != null) adContainer.setVisibility(View.VISIBLE);
                revealDialog();
            }

            @Override
            public void onAdFailedAll() {
                Log.w(TAG, "UnlockDialog ad failed → dialog not shown");
                finishSilently();
            }

            @Override
            public void onAdClicked() {
                Log.d(TAG, "UnlockDialog ad clicked → close");
                SmartWakeAnalytics.logEvent(SmartWakeUnlockDialogActivity.this,
                        SmartWakeAnalytics.EVENT_AD_CLICK, null);
                MAIN.postDelayed(() -> closeWithAnimation(), 400);
            }
        });
    }

    /** Only called after ad success — user sees bottom dialog now. */
    private void revealDialog() {
        if (isFinishing() || dialogVisible) return;
        dialogVisible = true;
        if (root != null) {
            root.setVisibility(View.VISIBLE);
            root.animate().alpha(1f).setDuration(220).start();
        }
        if (sheet != null) {
            sheet.setVisibility(View.VISIBLE);
            Animation slideIn = AnimationUtils.loadAnimation(this, R.anim.smartwake_slide_in_bottom);
            sheet.startAnimation(slideIn);
        }
    }

    /** Ad failed / never shown — exit without any dialog flash. */
    private void finishSilently() {
        if (isFinishing()) return;
        closing = true;
        if (root != null) {
            root.setVisibility(View.GONE);
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void closeWithAnimation() {
        if (closing || isFinishing()) return;
        // Never shown → silent finish
        if (!dialogVisible) {
            finishSilently();
            return;
        }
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

package com.sololine.smartwake.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
 * Hidden until ad loads; if ad fails after retries → never shown.
 */
public class SmartWakeUnlockDialogActivity extends Activity {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int MAX_AD_ATTEMPTS = 6;
    private static final long AD_RETRY_MS = 700;
    private static volatile boolean sLaunching;

    private View root;
    private View sheet;
    private ViewGroup adContainer;
    private boolean closing;
    private boolean dialogVisible;
    private int adAttempts;
    private SmartWakeRemoteModel wakeModel;

    public static void launchIfEnabled(Context context) {
        if (context == null || sLaunching) return;
        try {
            String json = SmartWakeConfig.getLastConfigJson(context);
            if (json == null || json.trim().isEmpty()) {
                return;
            }
            SmartWakeRemoteModel model = SmartWakeApiClient.parseConfigJson(json);
            if (model == null || !model.showDialog) {
                return;
            }
            if (!model.showAd) {
                return;
            }

            // Warm ads before activity opens (critical when show_lockscreen=false)
            SmartWakeAdManager.preloadAds(context.getApplicationContext(), model);

            sLaunching = true;
            Context app = context.getApplicationContext();
            Intent intent = new Intent(app, SmartWakeUnlockDialogActivity.class);
            // Isolated task — must NOT join host app task (that surfaces app in Recents)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            app.startActivity(intent);
            MAIN.postDelayed(() -> sLaunching = false, 2000);
        } catch (Throwable t) {
            sLaunching = false;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        setContentView(R.layout.activity_smart_wake_unlock_dialog);

        root = findViewById(R.id.smartwake_unlock_dialog_root);
        sheet = findViewById(R.id.smartwake_unlock_sheet);
        adContainer = findViewById(R.id.smartwake_unlock_ad_container);
        ImageButton btnClose = findViewById(R.id.smartwake_unlock_btn_close);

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

        String json = SmartWakeConfig.getLastConfigJson(this);
        wakeModel = SmartWakeApiClient.parseConfigJson(json);

        loadAdIntoSheet();
    }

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
                nav = (int) TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 48f, getResources().getDisplayMetrics());
            }
            sheet.setPadding(sheet.getPaddingLeft(), sheet.getPaddingTop(),
                    sheet.getPaddingRight(), baseBottomPx + nav);
        });
    }

    private void loadAdIntoSheet() {
        if (wakeModel == null || !wakeModel.showAd || adContainer == null) {
            finishSilently();
            return;
        }

        adAttempts++;

        adContainer.setVisibility(View.VISIBLE);
        SmartWakeAdManager.showCachedAdOnly(this, adContainer, wakeModel, new SmartWakeAdManager.AdLoadCallback() {
            @Override
            public void onAdLoaded(View adView) {
                if (adContainer != null) adContainer.setVisibility(View.VISIBLE);
                revealDialog();
            }

            @Override
            public void onAdFailedAll() {
                // Preload still running OR first attempts — retry (show_lockscreen=false race)
                boolean canRetry = adAttempts < MAX_AD_ATTEMPTS
                        && (SmartWakeAdManager.isAdsLoading()
                        || SmartWakeAdManager.hasCachedNetworkAd()
                        || adAttempts < 4);
                if (canRetry && !isFinishing()) {
                    SmartWakeAdManager.preloadAds(getApplicationContext(), wakeModel);
                    MAIN.postDelayed(() -> {
                        if (!isFinishing() && !dialogVisible) {
                            loadAdIntoSheet();
                        }
                    }, AD_RETRY_MS);
                    return;
                }
                finishSilently();
            }

            @Override
            public void onAdClicked() {
                SmartWakeAnalytics.logEvent(SmartWakeUnlockDialogActivity.this,
                        SmartWakeAnalytics.EVENT_AD_CLICK, null);
                // Remove dialog task ASAP so host app never sticks in Recents after CTR
                MAIN.postDelayed(() -> removeTaskNow(), 350);
            }
        });
    }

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

    /** Always wipe this isolated task — never leave host app in Recents. */
    private void removeTaskNow() {
        if (isFinishing()) return;
        closing = true;
        try {
            finishAndRemoveTask();
        } catch (Throwable t) {
            finish();
        }
        overridePendingTransition(0, 0);
    }

    private void finishSilently() {
        removeTaskNow();
    }

    private void closeWithAnimation() {
        if (closing || isFinishing()) return;
        if (!dialogVisible) {
            removeTaskNow();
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
                    try {
                        finishAndRemoveTask();
                    } catch (Throwable t) {
                        finish();
                    }
                    overridePendingTransition(0, R.anim.smartwake_fade_out);
                }
            });
            sheet.startAnimation(slideOut);
        } else {
            removeTaskNow();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Ad click / external app took focus — drop our task so Recents stays clean
        if (dialogVisible && !isFinishing()) {
            MAIN.post(() -> {
                if (!isFinishing()) removeTaskNow();
            });
        }
    }

    @Override
    public void onBackPressed() {
        closeWithAnimation();
    }
}

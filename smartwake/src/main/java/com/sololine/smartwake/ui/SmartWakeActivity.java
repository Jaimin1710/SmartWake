package com.sololine.smartwake.ui;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.viewpager2.widget.ViewPager2;

import com.sololine.smartwake.R;
import com.sololine.smartwake.SmartWake;
import com.sololine.smartwake.SmartWakeConfig;
import com.sololine.smartwake.SmartWakeListener;
import com.sololine.smartwake.ads.SmartWakeAdManager;
import com.sololine.smartwake.ads.TradPlusHelper;
import com.sololine.smartwake.analytics.SmartWakeAnalytics;
import com.sololine.smartwake.model.SmartWakeRemoteModel;
import com.sololine.smartwake.net.SmartWakeApiClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Wake path goal: first frame = lock UI + preloaded center ad with zero network delay.
 * API / weather network / wallpaper deferred until after first frame (or skipped on wake).
 * Next ad is preloaded on unlock/dismiss, not during the wake paint path.
 */
public class SmartWakeActivity extends Activity {

    private static final String TAG = "SmartWake";

    private ObjectAnimator bounceAnimator;
    private BroadcastReceiver unlockReceiver;
    private boolean isTorchOn = false;
    private final Handler keyguardHandler = new Handler(Looper.getMainLooper());
    private Runnable keyguardCheckRunnable;
    private boolean preloadScheduled = false;
    private SmartWakeRemoteModel wakeModel;
    private float swipeStartX, swipeStartY;
    private boolean swipeTrackingOutsideAd;
    private boolean fbClickFinishPending;
    private boolean dismissFromAdClick;
    private static final int SWIPE_UP_THRESHOLD = 90;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // setShowWhenLocked before setContentView; window flags right after super.onCreate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        super.onCreate(savedInstanceState);
        applyWindowLockFlags();
        overridePendingTransition(0, 0);

        if (com.sololine.smartwake.util.SmartWakeGuard.shouldSkipSmartWake(this)) {
            Log.d(TAG, "ACTIVITY: Active call, VoIP call, or Alarm detected. Closing immediately.");
            finish();
            return;
        }

        SmartWakeConfig.incrementScreenOnCount(this);
        setContentView(R.layout.activity_smart_wake);
        hideSystemNavigationBar();

        // Instant path: cached JSON only — no API / weather network / wallpaper before first frame
        String jsonConfig = SmartWakeConfig.getLastConfigJson(this);
        if (jsonConfig != null && !jsonConfig.trim().isEmpty()) {
            wakeModel = SmartWakeApiClient.parseConfigJson(jsonConfig);
        } else {
            wakeModel = new SmartWakeRemoteModel();
        }

        Log.d(TAG, "ACTIVITY onCreate INSTANT. displayMode=" + wakeModel.displayMode
                + ", showAd=" + wakeModel.showAd
                + ", hasCachedNetworkAd=" + SmartWakeAdManager.hasCachedNetworkAd());

        setupInstantWakeUI(wakeModel);

        registerUnlockReceiver();
        startKeyguardUnlockMonitor();

        View rootLayout = findViewById(R.id.smartwake_root_layout);
        View swipeHint = findViewById(R.id.smartwake_swipe_hint_container);
        if (swipeHint != null) {
            swipeHint.bringToFront();
            swipeHint.setElevation(64f);
            setupVerticalSwipeToDismiss(swipeHint);
        }
        View clockContainer = findViewById(R.id.smartwake_clock_container);
        if (clockContainer != null) {
            clockContainer.setOnClickListener(v -> triggerFingerprintKeyguardPrompt());
            setupVerticalSwipeToDismiss(clockContainer);
        }
        if (rootLayout != null) {
            rootLayout.post(this::setupDeferredAfterFirstFrame);
        }

        SmartWakeAnalytics.logEvent(this, SmartWakeAnalytics.EVENT_SHOW, null);

        SmartWakeListener listener = SmartWake.getListener();
        if (listener != null) {
            listener.onScreenOn();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // singleInstance reuse: treat as a fresh power-on → new cached ad
        if (com.sololine.smartwake.util.SmartWakeGuard.shouldSkipSmartWake(this)) {
            finish();
            return;
        }
        preloadScheduled = false;
        fbClickFinishPending = false;
        dismissFromAdClick = false;
        SmartWakeConfig.incrementScreenOnCount(this);
        String jsonConfig = SmartWakeConfig.getLastConfigJson(this);
        if (jsonConfig != null && !jsonConfig.trim().isEmpty()) {
            wakeModel = SmartWakeApiClient.parseConfigJson(jsonConfig);
        } else {
            wakeModel = new SmartWakeRemoteModel();
        }
        setupInstantWakeUI(wakeModel);
        View root = findViewById(R.id.smartwake_root_layout);
        if (root != null) {
            root.post(this::setupDeferredAfterFirstFrame);
        }
        SmartWakeListener listener = SmartWake.getListener();
        if (listener != null) {
            listener.onScreenOn();
        }
    }

    /**
     * First-frame UI only: clock, swipe hint, shortcuts, cached center ad.
     * No API fetch, no weather network, no wallpaper ViewPager.
     */
    private void setupInstantWakeUI(SmartWakeRemoteModel model) {
        if (model == null) return;

        View clockContainer = findViewById(R.id.smartwake_clock_container);
        TextView tvWeather = findViewById(R.id.smartwake_tv_weather);
        ViewGroup adContainer = findViewById(R.id.smartwake_ad_container);
        ImageView btnFlashlight = findViewById(R.id.smartwake_btn_flashlight);
        ImageView btnCamera = findViewById(R.id.smartwake_btn_camera);
        View swipeHintContainer = findViewById(R.id.smartwake_swipe_hint_container);
        View swipeIcon = findViewById(R.id.smartwake_swipe_icon);
        ViewPager2 viewPager = findViewById(R.id.smartwake_wallpaper_viewpager);

        SmartWakeAnalytics.logShow(this, model.displayMode);

        if (clockContainer != null) {
            clockContainer.setVisibility(SmartWakeConfig.isShowClock(this) ? View.VISIBLE : View.GONE);
        }
        if (swipeHintContainer != null) swipeHintContainer.setVisibility(View.VISIBLE);

        // Keep wallpaper gone until deferred setup (if FULL_SCREEN)
        if (viewPager != null) viewPager.setVisibility(View.GONE);

        // Cached weather string only (no network on wake)
        if (tvWeather != null) {
            if (model.showWeather && model.weatherTemp != null && !model.weatherTemp.isEmpty()) {
                tvWeather.setVisibility(View.VISIBLE);
                String city = model.weatherCity != null ? model.weatherCity : "";
                tvWeather.setText(" • " + city + " " + model.weatherTemp);
            } else {
                tvWeather.setVisibility(View.GONE);
            }
        }

        if (btnFlashlight != null) {
            btnFlashlight.setOnClickListener(v -> toggleFlashlight(btnFlashlight));
        }
        if (btnCamera != null) {
            btnCamera.setOnClickListener(v -> launchCamera());
        }

        // Center ad — Google cache / FB cache-or-live; click → unlock
        if (model.showAd && adContainer != null) {
            adContainer.setVisibility(View.VISIBLE);
            // No OnTouchListener on adContainer — FB needs unobstructed touch dispatch
            adContainer.setClickable(false);
            adContainer.setFocusable(false);
            SmartWakeAdManager.showCachedAdOnly(this, adContainer, model, new SmartWakeAdManager.AdLoadCallback() {
                @Override
                public void onAdLoaded(View adView) {
                    if (adContainer != null) adContainer.setVisibility(View.VISIBLE);
                }

                @Override
                public void onAdFailedAll() {
                    if (adContainer != null) adContainer.setVisibility(View.GONE);
                }

                @Override
                public void onAdClicked() {
                    SmartWakeAnalytics.logEvent(SmartWakeActivity.this, SmartWakeAnalytics.EVENT_AD_CLICK, null);
                    String adType = SmartWakeAdManager.getActiveAdType();
                    Log.d(TAG, "AD CLICK → unlock path type=" + adType);
                    dismissFromAdClick = true;
                    if ("facebook".equals(adType)) {
                        // Keep activity alive so Play Store can open after keyguard dismiss
                        scheduleFinishAfterFbClick();
                    } else {
                        onLockScreenDismissed();
                    }
                }
            });
        } else if (adContainer != null) {
            adContainer.setVisibility(View.GONE);
        }

        if (swipeIcon != null) {
            bounceAnimator = ObjectAnimator.ofFloat(swipeIcon, "translationY", 0f, -14f, 0f);
            bounceAnimator.setDuration(1200);
            bounceAnimator.setRepeatCount(ValueAnimator.INFINITE);
            bounceAnimator.start();
        }
    }

    /**
     * After first paint: optional wallpaper for FULL_SCREEN only.
     * No API fetch here — WorkManager / Builder handle config sync.
     * No weather network — avoid wake-path delay.
     */
    private void setupDeferredAfterFirstFrame() {
        if (isFinishing() || wakeModel == null) return;

        boolean isFullScreen = "FULL_SCREEN".equalsIgnoreCase(wakeModel.displayMode);
        if (!isFullScreen) return;

        ViewPager2 viewPager = findViewById(R.id.smartwake_wallpaper_viewpager);
        if (viewPager == null) return;

        viewPager.setVisibility(View.VISIBLE);
        List<String> urls = wakeModel.wallpapers;
        if (urls == null || urls.isEmpty()) {
            urls = new ArrayList<>();
            urls.add("https://images.unsplash.com/photo-1506744038136-46273834b3fb");
            urls.add("https://images.unsplash.com/photo-1511884642898-4c92249e20b6");
        }

        com.sololine.smartwake.content.WallpaperCacheManager.preloadWallpapersAsync(this, urls);
        WallpaperPagerAdapter adapter = new WallpaperPagerAdapter(this, urls);
        viewPager.setAdapter(adapter);

        if (!urls.isEmpty()) {
            int count = SmartWakeConfig.getScreenOnCount(this);
            int wallpaperOffset = count % urls.size();
            int startPos = (Integer.MAX_VALUE / 2) - ((Integer.MAX_VALUE / 2) % urls.size()) + wallpaperOffset;
            viewPager.setCurrentItem(startPos, false);
        }

        if (viewPager.getChildCount() > 0) {
            setupVerticalSwipeToDismiss(viewPager.getChildAt(0));
        }
    }

    private void setupVerticalSwipeToDismiss(View view) {
        if (view == null) return;

        view.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private static final int SWIPE_THRESHOLD = 90;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = event.getRawX();
                        startY = event.getRawY();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float deltaX = event.getRawX() - startX;
                        float deltaY = event.getRawY() - startY;
                        if (Math.abs(deltaY) > Math.abs(deltaX) && deltaY < -SWIPE_THRESHOLD) {
                            Log.d(TAG, "GESTURE: Swipe-Up on " + v.getClass().getSimpleName());
                            onLockScreenDismissed();
                            return true;
                        }
                        break;
                }
                return false;
            }
        });
    }

    private static boolean isRawInsideView(View view, float rawX, float rawY) {
        if (view == null || !view.isShown()) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + view.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + view.getHeight();
    }

    private void triggerFingerprintKeyguardPrompt() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            try {
                KeyguardManager keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                if (keyguardManager != null) {
                    keyguardManager.requestDismissKeyguard(this, null);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void startKeyguardUnlockMonitor() {
        keyguardCheckRunnable = new Runnable() {
            @Override
            public void run() {
                try {
                    KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                    if (km != null && !km.isKeyguardLocked()) {
                        Log.d(TAG, "FaceUnlock or Fingerprint unlocked device! Dismissing SmartWake Activity immediately.");
                        onLockScreenDismissed();
                        return;
                    }
                } catch (Exception ignored) {
                }
                keyguardHandler.postDelayed(this, 300);
            }
        };
        keyguardHandler.postDelayed(keyguardCheckRunnable, 300);
    }

    /**
     * FB click: wait for Play Store (onPause) or timeout, then dismiss lockscreen.
     * Finishing immediately cancels the ad destination intent.
     */
    private void scheduleFinishAfterFbClick() {
        if (fbClickFinishPending || isFinishing()) return;
        fbClickFinishPending = true;
        Log.d(TAG, "FB click → defer finish (wait for Play Store / 3s safety)");
        keyguardHandler.postDelayed(() -> {
            if (!isFinishing()) {
                Log.d(TAG, "FB click safety timeout → dismiss lockscreen");
                onLockScreenDismissed();
            }
        }, 3000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Play Store / browser likely opened after FB click — finish shortly
        if (fbClickFinishPending && !isFinishing()) {
            Log.d(TAG, "FB click onPause → dismiss lockscreen (destination opened)");
            keyguardHandler.postDelayed(() -> {
                if (!isFinishing()) onLockScreenDismissed();
            }, 200);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (com.sololine.smartwake.util.SmartWakeGuard.shouldSkipSmartWake(this)) {
            Log.d(TAG, "ACTIVITY onResume: Active call, VoIP call, or Alarm detected. Closing immediately.");
            finish();
            return;
        }
        hideSystemNavigationBar();
        if (!fbClickFinishPending) {
            checkInstantUnlock();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemNavigationBar();
        } else {
            checkInstantUnlock();
        }
    }

    private void checkInstantUnlock() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && !km.isKeyguardLocked()) {
                Log.d(TAG, "Instant check: Keyguard unlocked! Closing Activity.");
                onLockScreenDismissed();
            }
        } catch (Exception ignored) {
        }
    }

    private void hideSystemNavigationBar() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                View decorView = getWindow().getDecorView();
                decorView.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                );
            }
        } catch (Exception ignored) {
        }
    }

    private void applyWindowLockFlags() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            );
        }
    }

    private void toggleFlashlight(ImageView btnFlashlight) {
        try {
            triggerHapticFeedback();
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cm != null) {
                String cameraId = cm.getCameraIdList()[0];
                isTorchOn = !isTorchOn;
                cm.setTorchMode(cameraId, isTorchOn);

                if (btnFlashlight != null) {
                    if (isTorchOn) {
                        btnFlashlight.setBackgroundResource(R.drawable.bg_smartwake_shortcut_active);
                    } else {
                        btnFlashlight.setBackgroundResource(R.drawable.bg_smartwake_shortcut);
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error toggling flashlight: " + e.getMessage());
        }
    }

    private void launchCamera() {
        triggerHapticFeedback();

        boolean launched = false;

        try {
            Intent samsungSecure = new Intent("com.sec.android.app.camera.action.STILL_IMAGE_CAMERA_SECURE");
            samsungSecure.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(samsungSecure);
            launched = true;
        } catch (Exception ignored) {
        }

        if (!launched) {
            try {
                Intent secureIntent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE);
                secureIntent.setPackage("com.sec.android.app.camera");
                secureIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(secureIntent);
                launched = true;
            } catch (Exception ignored) {
            }
        }

        if (!launched) {
            try {
                Intent secureIntent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE);
                secureIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(secureIntent);
                launched = true;
            } catch (Exception ignored) {
            }
        }

        if (!launched) {
            try {
                Intent standardIntent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                standardIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(standardIntent);
            } catch (Exception ignored) {
            }
        }

        schedulePreloadNextAd();
        if (keyguardHandler != null && keyguardCheckRunnable != null) {
            keyguardHandler.removeCallbacks(keyguardCheckRunnable);
        }
        finish();
        overridePendingTransition(0, android.R.anim.fade_out);
    }

    private void registerUnlockReceiver() {
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                    Log.d(TAG, "Phone unlocked by user (ACTION_USER_PRESENT). Dismissing Activity.");
                    onLockScreenDismissed();
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(unlockReceiver, filter);
        }
    }

    private void unregisterUnlockReceiver() {
        if (unlockReceiver != null) {
            try {
                unregisterReceiver(unlockReceiver);
            } catch (Exception ignored) {
            }
            unlockReceiver = null;
        }
    }

    /** Unlock / dismiss → background preload next ad for the following power-on. */
    private void schedulePreloadNextAd() {
        if (preloadScheduled) return;
        preloadScheduled = true;
        try {
            SmartWakeRemoteModel model = wakeModel;
            if (model == null) {
                String cachedJson = SmartWakeConfig.getLastConfigJson(this);
                if (cachedJson != null && !cachedJson.trim().isEmpty()) {
                    model = SmartWakeApiClient.parseConfigJson(cachedJson);
                }
            }
            if (model != null) {
                Log.d(TAG, "ACTIVITY: Unlock/dismiss — preloading next ad in background.");
                SmartWakeAdManager.preloadAds(getApplicationContext(), model);
            }
        } catch (Exception e) {
            Log.w(TAG, "ACTIVITY: preload on unlock failed: " + e.getMessage());
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
            TradPlusHelper.logTouchHit(rawX, rawY, action == MotionEvent.ACTION_DOWN ? "DOWN" : "UP");
        }

        // Swipe-up unlock outside the ad (ad taps must still reach Facebook)
        View adContainer = findViewById(R.id.smartwake_ad_container);
        if (action == MotionEvent.ACTION_DOWN) {
            swipeStartX = rawX;
            swipeStartY = rawY;
            swipeTrackingOutsideAd = !isRawInsideView(adContainer, rawX, rawY);
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                && swipeTrackingOutsideAd) {
            float dx = rawX - swipeStartX;
            float dy = rawY - swipeStartY;
            if (Math.abs(dy) > Math.abs(dx) && dy < -SWIPE_UP_THRESHOLD) {
                Log.d(TAG, "GESTURE: Swipe-Up outside ad → unlock");
                onLockScreenDismissed();
                return true;
            }
        }

        return super.dispatchTouchEvent(ev);
    }

    private void onLockScreenDismissed() {
        if (keyguardHandler != null && keyguardCheckRunnable != null) {
            keyguardHandler.removeCallbacks(keyguardCheckRunnable);
        }

        // Consume done on show; reload next ad now (not during wake paint)
        schedulePreloadNextAd();

        triggerHapticFeedback();
        SmartWakeAnalytics.logEvent(this, SmartWakeAnalytics.EVENT_DISMISS, null);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            KeyguardManager keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (keyguardManager != null) {
                keyguardManager.requestDismissKeyguard(this, null);
            }
        }

        // Server showdialog=true → bottom ad dialog after unlock (skip if leaving for ad CTR)
        if (!dismissFromAdClick) {
            try {
                SmartWakeUnlockDialogActivity.launchIfEnabled(getApplicationContext());
            } catch (Throwable t) {
                Log.w(TAG, "UnlockDialog launch error: " + t.getMessage());
            }
        }

        SmartWakeListener listener = SmartWake.getListener();
        if (listener != null) {
            listener.onDismissed();
        }

        finishAndRemoveTask();
        overridePendingTransition(0, android.R.anim.fade_out);
    }

    private void triggerHapticFeedback() {
        if (!SmartWakeConfig.isVibrationEnabled(this)) return;

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vibratorManager = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vibratorManager != null) {
                    vibratorManager.getDefaultVibrator().vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
                }
            } else {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE));
                    } else {
                        v.vibrate(40);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        if (keyguardHandler != null && keyguardCheckRunnable != null) {
            keyguardHandler.removeCallbacks(keyguardCheckRunnable);
        }
        if (bounceAnimator != null) {
            bounceAnimator.cancel();
        }
        unregisterUnlockReceiver();
        // Safety net if dismiss path was skipped
        schedulePreloadNextAd();
        super.onDestroy();
    }
}

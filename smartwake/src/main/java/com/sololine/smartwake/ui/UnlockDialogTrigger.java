package com.sololine.smartwake.ui;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.sololine.smartwake.ads.SmartWakeAdManager;
import com.sololine.smartwake.model.SmartWakeRemoteModel;
import com.sololine.smartwake.util.SmartWakeGuard;

/**
 * When {@code show_lockscreen=false} + {@code showdialog=true}, Samsung/OEM often
 * never delivers {@link android.content.Intent#ACTION_USER_PRESENT}.
 * We poll keyguard after SCREEN_ON and launch the bottom dialog once unlocked.
 */
public final class UnlockDialogTrigger {

    private static final String TAG = "SmartWake";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long POLL_MS = 350;
    private static final long MAX_WAIT_MS = 90_000;

    private static Runnable sWatchRunnable;
    private static long sWatchStartedAt;
    private static boolean sFiredThisScreenOn;

    private UnlockDialogTrigger() {}

    /** Call on SCREEN_ON when lockscreen is off and showdialog is on. */
    public static void watchAfterScreenOn(Context context, SmartWakeRemoteModel model) {
        if (context == null || model == null || !model.showDialog || model.showLockscreen) {
            return;
        }
        final Context app = context.getApplicationContext();
        cancelWatch();
        sFiredThisScreenOn = false;
        sWatchStartedAt = System.currentTimeMillis();
        SmartWakeAdManager.preloadAds(app, model);

        Log.d(TAG, "UnlockDialogTrigger: watching for unlock (USER_PRESENT may be missing on OEM)");

        sWatchRunnable = new Runnable() {
            @Override
            public void run() {
                if (sFiredThisScreenOn) return;
                if (System.currentTimeMillis() - sWatchStartedAt > MAX_WAIT_MS) {
                    Log.d(TAG, "UnlockDialogTrigger: stop watch (timeout)");
                    sWatchRunnable = null;
                    return;
                }
                if (SmartWakeGuard.shouldSkipSmartWake(app)) {
                    MAIN.postDelayed(this, POLL_MS);
                    return;
                }
                if (isDeviceUnlocked(app)) {
                    sFiredThisScreenOn = true;
                    sWatchRunnable = null;
                    Log.d(TAG, "UnlockDialogTrigger: device unlocked → launch dialog");
                    // Small delay so launcher/home is ready; ads already cached
                    MAIN.postDelayed(() -> SmartWakeUnlockDialogActivity.launchIfEnabled(app), 400);
                    return;
                }
                MAIN.postDelayed(this, POLL_MS);
            }
        };
        MAIN.post(sWatchRunnable);
    }

    /** Call on USER_PRESENT as a fast path (also cancels poll). */
    public static void onUserPresent(Context context, SmartWakeRemoteModel model) {
        if (context == null || model == null || !model.showDialog || model.showLockscreen) {
            return;
        }
        if (sFiredThisScreenOn) {
            Log.d(TAG, "UnlockDialogTrigger: USER_PRESENT ignored (already fired)");
            return;
        }
        sFiredThisScreenOn = true;
        cancelWatch();
        final Context app = context.getApplicationContext();
        if (SmartWakeGuard.shouldSkipSmartWake(app)) {
            Log.d(TAG, "UnlockDialogTrigger: USER_PRESENT skip (call/alarm)");
            return;
        }
        Log.d(TAG, "UnlockDialogTrigger: USER_PRESENT → launch dialog");
        SmartWakeAdManager.preloadAds(app, model);
        MAIN.postDelayed(() -> SmartWakeUnlockDialogActivity.launchIfEnabled(app), 400);
    }

    /** Call on SCREEN_OFF to reset. */
    public static void onScreenOff() {
        cancelWatch();
        sFiredThisScreenOn = false;
    }

    private static void cancelWatch() {
        if (sWatchRunnable != null) {
            MAIN.removeCallbacks(sWatchRunnable);
            sWatchRunnable = null;
        }
    }

    private static boolean isDeviceUnlocked(Context context) {
        try {
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null) return true;
            // false = user can use the device (no lock UI / already unlocked)
            return !km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }
}

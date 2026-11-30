package com.sololine.smartwake.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.sololine.smartwake.SmartWake;
import com.sololine.smartwake.SmartWakeConfig;
import com.sololine.smartwake.ads.SmartWakeAdManager;
import com.sololine.smartwake.model.SmartWakeRemoteModel;
import com.sololine.smartwake.net.SmartWakeApiClient;
import com.sololine.smartwake.ui.SmartWakeUnlockDialogActivity;
import com.sololine.smartwake.util.SmartWakeGuard;

public class SmartWakeReceiver extends BroadcastReceiver {

    private static final String TAG = "SmartWake";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        Log.d(TAG, "RECEIVER onReceive action: " + action);

        if (!SmartWakeConfig.isEnabled(context)) {
            Log.d(TAG, "RECEIVER: SmartWake disabled. Ignoring " + action);
            return;
        }

        SmartWakeRemoteModel model = readCachedModel(context);

        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            if (SmartWakeGuard.shouldSkipSmartWake(context)) {
                Log.d(TAG, "RECEIVER: Active Call/Ringtone/Alarm. Skipping.");
                return;
            }
            if (model != null && model.showLockscreen) {
                Log.d(TAG, "RECEIVER: Screen-On → lockscreen (show_lockscreen=true)");
                SmartWake.showNow(context);
            } else {
                Log.d(TAG, "RECEIVER: Screen-On → lockscreen OFF (show_lockscreen=false)");
                // Keep ads warm for post-unlock dialog
                if (model != null && model.showDialog) {
                    SmartWakeAdManager.preloadAds(context.getApplicationContext(), model);
                }
            }
        } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
            // Phone unlocked. If lockscreen is OFF but showdialog=true → bottom dialog only.
            // If lockscreen is ON, SmartWakeActivity already launches dialog on dismiss.
            if (model != null && model.showDialog && !model.showLockscreen) {
                Log.d(TAG, "RECEIVER: USER_PRESENT → unlock dialog only (no lockscreen)");
                if (SmartWakeGuard.shouldSkipSmartWake(context)) {
                    Log.d(TAG, "RECEIVER: Skip unlock dialog (call/alarm).");
                    return;
                }
                final Context appCtx = context.getApplicationContext();
                // Preload first, slight delay so AdMob/FB cache can fill before dialog opens
                SmartWakeAdManager.preloadAds(appCtx, model);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        () -> SmartWakeUnlockDialogActivity.launchIfEnabled(appCtx),
                        600
                );
            } else {
                Log.d(TAG, "RECEIVER: USER_PRESENT — dialog via lockscreen path or showdialog=false"
                        + " modelNull=" + (model == null)
                        + " showDialog=" + (model != null && model.showDialog)
                        + " showLockscreen=" + (model != null && model.showLockscreen));
            }
        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            Log.d(TAG, "RECEIVER: Screen-Off → preloadAds");
            if (model != null) {
                SmartWakeAdManager.preloadAds(context.getApplicationContext(), model);
            }
        }
    }

    private static SmartWakeRemoteModel readCachedModel(Context context) {
        try {
            String cachedJson = SmartWakeConfig.getLastConfigJson(context);
            if (cachedJson != null && !cachedJson.trim().isEmpty()) {
                return SmartWakeApiClient.parseConfigJson(cachedJson);
            }
        } catch (Throwable t) {
            Log.w(TAG, "RECEIVER: config read failed: " + t.getMessage());
        }
        return null;
    }
}

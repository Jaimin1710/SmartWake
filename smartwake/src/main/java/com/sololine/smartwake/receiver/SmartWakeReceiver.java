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
import com.sololine.smartwake.ui.UnlockDialogTrigger;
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
                if (model != null && model.showDialog) {
                    // Ads warm + watch unlock (USER_PRESENT often missing on Samsung)
                    UnlockDialogTrigger.watchAfterScreenOn(context, model);
                }
            }
        } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
            if (model != null && model.showDialog && !model.showLockscreen) {
                Log.d(TAG, "RECEIVER: USER_PRESENT → unlock dialog path");
                UnlockDialogTrigger.onUserPresent(context, model);
            } else {
                Log.d(TAG, "RECEIVER: USER_PRESENT — lockscreen path or showdialog=false"
                        + " showDialog=" + (model != null && model.showDialog)
                        + " showLockscreen=" + (model != null && model.showLockscreen));
            }
        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            UnlockDialogTrigger.onScreenOff();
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

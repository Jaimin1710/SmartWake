package com.sololine.smartwake.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.sololine.smartwake.SmartWake;
import com.sololine.smartwake.SmartWakeConfig;
import com.sololine.smartwake.ads.SmartWakeAdManager;
import com.sololine.smartwake.model.SmartWakeRemoteModel;
import com.sololine.smartwake.net.SmartWakeApiClient;
import com.sololine.smartwake.ui.UnlockDialogTrigger;
import com.sololine.smartwake.util.SmartWakeGuard;

public class SmartWakeReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String action = intent.getAction();

        if (!SmartWakeConfig.isEnabled(context)) {
            return;
        }

        SmartWakeRemoteModel model = readCachedModel(context);

        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            if (SmartWakeGuard.shouldSkipSmartWake(context)) {
                return;
            }
            if (model != null && model.showLockscreen) {
                SmartWake.showNow(context);
            } else {
                if (model != null && model.showDialog) {
                    // Ads warm + watch unlock (USER_PRESENT often missing on Samsung)
                    UnlockDialogTrigger.watchAfterScreenOn(context, model);
                }
            }
        } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
            if (model != null && model.showDialog && !model.showLockscreen) {
                UnlockDialogTrigger.onUserPresent(context, model);
            } else {
            }
        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            UnlockDialogTrigger.onScreenOff();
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
        }
        return null;
    }
}

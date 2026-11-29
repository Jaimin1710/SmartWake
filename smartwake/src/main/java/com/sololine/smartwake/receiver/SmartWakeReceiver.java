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
import com.sololine.smartwake.util.SmartWakeGuard;

public class SmartWakeReceiver extends BroadcastReceiver {

    private static final String TAG = "SmartWake";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        Log.d(TAG, "RECEIVER onReceive action: " + action);

        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            if (SmartWakeConfig.isEnabled(context)) {
                if (SmartWakeGuard.shouldSkipSmartWake(context)) {
                    Log.d(TAG, "RECEIVER: Active Call, Ringtone, or Alarm detected. Skipping SmartWake.");
                    return;
                }
                // Fast path only — Activity paints cached center ad; no preload/API here
                Log.d(TAG, "RECEIVER: Screen-On → showNow (instant cache ad path).");
                SmartWake.showNow(context);
            } else {
                Log.d(TAG, "RECEIVER: SmartWake is disabled in config. Ignoring ACTION_SCREEN_ON.");
            }
        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            if (SmartWakeConfig.isEnabled(context)) {
                // Ensure next wake has a fresh preloaded ad ready
                Log.d(TAG, "RECEIVER: Screen-Off → preloadAds for next power-on.");
                String cachedJson = SmartWakeConfig.getLastConfigJson(context);
                if (cachedJson != null && !cachedJson.trim().isEmpty()) {
                    SmartWakeRemoteModel model = SmartWakeApiClient.parseConfigJson(cachedJson);
                    SmartWakeAdManager.preloadAds(context.getApplicationContext(), model);
                }
            }
        }
    }
}

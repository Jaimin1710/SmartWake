package com.sololine.smartwake.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import com.sololine.smartwake.R;
import com.sololine.smartwake.SmartWake;
import com.sololine.smartwake.SmartWakeListener;
import com.sololine.smartwake.receiver.SmartWakeReceiver;

/**
 * Silent MIN foreground service — required for SCREEN_ON/OFF receiver survival.
 * No full-screen intent. Channel IMPORTANCE_MIN + "System Engine" / "Running".
 */
public class SmartWakeService extends Service {

    private static final String TAG = "SmartWake";
    /** New channel id so IMPORTANCE_MIN is applied (Android locks channel importance after create). */
    private static final String CHANNEL_ID = "smartwake_fgs_min_v2";
    private static final int NOTIFICATION_ID = 9901;

    private SmartWakeReceiver screenReceiver;
    private boolean isRegistered = false;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "SERVICE onCreate executed.");
        registerScreenReceiver();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "SERVICE onStartCommand executed.");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                createSilentNotificationChannel();
                Notification notification = createSilentNotification();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIFICATION_ID, notification,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
                Log.d(TAG, "SERVICE startForeground silent MIN notification active.");
            } catch (Exception e) {
                Log.w(TAG, "SERVICE startForeground failed: " + e.getMessage());
            }
        }

        SmartWakeListener listener = SmartWake.getListener();
        if (listener != null) {
            listener.onServiceStarted();
        }

        return START_STICKY;
    }

    private void createSilentNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "System Engine",
                    NotificationManager.IMPORTANCE_MIN
            );
            channel.setDescription("");
            channel.setSound(null, null);
            channel.enableVibration(false);
            channel.enableLights(false);
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                channel.setAllowBubbles(false);
            }

            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                // Drop legacy louder channel if present
                try {
                    manager.deleteNotificationChannel("smartwake_silent_service_channel");
                } catch (Exception ignored) {
                }
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification createSilentNotification() {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("System Engine")
                .setContentText("Running")
                .setSmallIcon(R.drawable.ic_smartwake_lock)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setShowWhen(false)
                .setLocalOnly(true)
                .setSilent(true)
                .setSound(null)
                .setVibrate(null)
                .setDefaults(0);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED);
        }

        return builder.build();
    }

    private void registerScreenReceiver() {
        if (!isRegistered) {
            screenReceiver = new SmartWakeReceiver();
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
            isRegistered = true;
            Log.d(TAG, "SERVICE: Dynamic ScreenReceiver registered.");
        }
    }

    private void unregisterScreenReceiver() {
        if (isRegistered && screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception e) {
                Log.e(TAG, "SERVICE: Error unregistering receiver", e);
            }
            isRegistered = false;
            Log.d(TAG, "SERVICE: Dynamic ScreenReceiver unregistered.");
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        unregisterScreenReceiver();
        SmartWakeListener listener = SmartWake.getListener();
        if (listener != null) {
            listener.onServiceStopped();
        }
        Log.d(TAG, "SERVICE onDestroy executed.");
        super.onDestroy();
    }
}

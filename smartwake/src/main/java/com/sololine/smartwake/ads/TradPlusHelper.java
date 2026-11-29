package com.sololine.smartwake.ads;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;

public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";

    public interface TradPlusCallback {
        void onSuccess(TPNative tpNative);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String placementId, TradPlusCallback callback) {
        Log.i(TAG, "loadNativeAd placement=" + placementId
                + " ctx=" + (context != null ? context.getClass().getSimpleName() : "null"));
        if (context == null || placementId == null || placementId.trim().isEmpty()) {
            if (callback != null) callback.onFailure("Empty TradPlus placement id");
            return;
        }

        try {
            Context loadCtx = resolveActivityContext(context);
            Log.i(TAG, "load using ctx=" + loadCtx.getClass().getSimpleName());
            TPNative nativeAd = new TPNative(loadCtx, placementId.trim());

            nativeAd.setAdListener(new NativeAdListener() {
                @Override
                public void onAdLoaded(TPAdInfo tpAdInfo, TPBaseAd tpBaseAd) {
                    String source = tpAdInfo != null ? String.valueOf(tpAdInfo.adSourceName) : "?";
                    Log.i(TAG, "TradPlus onAdLoaded source=" + source);
                    if (callback != null) callback.onSuccess(nativeAd);
                }

                @Override
                public void onAdClicked(TPAdInfo tpAdInfo) {
                    String source = tpAdInfo != null ? String.valueOf(tpAdInfo.adSourceName) : "?";
                    Log.i(TAG, ">>> TradPlus onAdClicked SDK FIRED source=" + source);

                    dismissKeyguardIfLocked(loadCtx);
                    SmartWakeAdManager.notifyAdClicked();
                    if (callback != null) callback.onAdClicked();
                }

                @Override
                public void onAdImpression(TPAdInfo tpAdInfo) {
                    Log.i(TAG, "TradPlus onAdImpression");
                }

                @Override
                public void onAdLoadFailed(TPAdError tpAdError) {
                    int code = tpAdError != null ? tpAdError.getErrorCode() : -1;
                    String err = tpAdError != null ? tpAdError.getErrorMsg() : "Load failed";
                    Log.e(TAG, "TradPlus onAdLoadFailed code=" + code + " msg=" + err);
                    if (callback != null) callback.onFailure("code=" + code + " msg=" + err);
                }
            });

            nativeAd.loadAd();
            Log.i(TAG, "TradPlus loadAd() invoked");
        } catch (Throwable t) {
            Log.e(TAG, "loadNativeAd EXCEPTION: " + t.getMessage(), t);
            if (callback != null) {
                callback.onFailure(t.getMessage() != null ? t.getMessage() : "TradPlus load crash");
            }
        }
    }

    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        Log.i(TAG, "showAd START isReady=" + isReady(nativeAd));
        if (container == null || nativeAd == null) {
            Log.e(TAG, "showAd ABORT null");
            return false;
        }

        try {
            container.removeAllViews();
            container.setVisibility(View.VISIBLE);

            // Official TradPlus showAd method with layout resource
            nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
            Log.i(TAG, "TradPlus showAd executed successfully! childCount=" + container.getChildCount());

            // Keyguard Dismissal Touch Wrapper for CTA button on lockscreen
            container.post(() -> {
                View ctaBtn = container.findViewById(R.id.tp_native_cta_btn);
                if (ctaBtn != null) {
                    ctaBtn.setOnClickListener(v -> {
                        Log.i(TAG, "CTA Button tapped directly! Requesting keyguard dismissal & notifying click.");
                        dismissKeyguardIfLocked(context);
                        SmartWakeAdManager.notifyAdClicked();
                    });
                }
            });

            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd RENDER EXCEPTION: " + t.getMessage(), t);
            return false;
        }
    }

    public static boolean isReady(TPNative nativeAd) {
        if (nativeAd == null) return false;
        try {
            return nativeAd.isReady();
        } catch (Throwable t) {
            return true;
        }
    }

    public static void logTouchHit(float rawX, float rawY, String actionName) {
    }

    private static void dismissKeyguardIfLocked(Context context) {
        try {
            Activity activity = null;
            if (context instanceof Activity) {
                activity = (Activity) context;
            } else {
                Context c = resolveActivityContext(context);
                if (c instanceof Activity) {
                    activity = (Activity) c;
                }
            }

            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                KeyguardManager km = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null) {
                    km.requestDismissKeyguard(activity, null);
                    Log.i(TAG, "Keyguard dismissal requested successfully!");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "dismissKeyguardIfLocked failed: " + t.getMessage());
        }
    }

    private static Context resolveActivityContext(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return context != null ? context.getApplicationContext() : null;
    }
}

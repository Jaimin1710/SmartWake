package com.sololine.smartwake.ads;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;

/** All FB/TradPlus logs use tag {@link #TAG} — filter: adb logcat -s SmartWake_FB */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface TradPlusCallback {
        void onSuccess(TPNative tpNative);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String placementId, TradPlusCallback callback) {
        Log.i(TAG, "loadNativeAd called. placement=" + placementId
                + ", context=" + (context != null ? context.getClass().getSimpleName() : "null"));

        if (context == null || placementId == null || placementId.trim().isEmpty()) {
            Log.e(TAG, "ABORT: empty context or placement id");
            if (callback != null) callback.onFailure("Empty TradPlus placement id");
            return;
        }

        try {
            Context appContext = context.getApplicationContext();
            TPNative nativeAd = new TPNative(appContext, placementId.trim());
            Log.i(TAG, "TPNative created OK. calling loadAd()...");

            nativeAd.setAdListener(createListener(nativeAd, callback));
            nativeAd.loadAd();
            Log.i(TAG, "loadAd() invoked for placement=" + placementId.trim());
        } catch (Throwable t) {
            Log.e(TAG, "EXCEPTION in loadNativeAd: " + t.getMessage(), t);
            if (callback != null) {
                callback.onFailure(t.getMessage() != null ? t.getMessage() : "TradPlus load crash");
            }
        }
    }

    /**
     * Show FB/TradPlus native. Rebinds click listener so click → unlock like AdMob
     * (requestDismissKeyguard + finish via SmartWakeAdManager.notifyAdClicked).
     */
    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        Log.i(TAG, "showAd called. container=" + (container != null)
                + " nativeAd=" + (nativeAd != null)
                + " isReady=" + safeIsReady(nativeAd));
        if (container == null || nativeAd == null) {
            Log.e(TAG, "showAd ABORT: null container or nativeAd");
            return false;
        }
        try {
            // Rebind listener so click always unlocks lockscreen (same as Google Ads)
            nativeAd.setAdListener(createListener(nativeAd, new TradPlusCallback() {
                @Override
                public void onSuccess(TPNative tpNative) { }

                @Override
                public void onFailure(String reason) { }

                @Override
                public void onAdClicked() {
                    Log.i(TAG, "CLICK → notifyAdClicked (unlock + dismiss)");
                    MAIN.post(SmartWakeAdManager::notifyAdClicked);
                }
            }));

            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);
            nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native);

            // Ensure CTA / assets remain clickable above lockscreen touch handlers
            container.post(() -> ensureFbClickable(container));

            Log.i(TAG, "showAd SUCCESS layout=item_smart_wake_tradplus_native childCount="
                    + container.getChildCount());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd EXCEPTION: " + t.getMessage(), t);
            return false;
        }
    }

    private static NativeAdListener createListener(TPNative nativeAd, TradPlusCallback callback) {
        return new NativeAdListener() {
            @Override
            public void onAdLoaded(TPAdInfo tpAdInfo, TPBaseAd tpBaseAd) {
                String source = tpAdInfo != null ? String.valueOf(tpAdInfo.adSourceName) : "?";
                Log.i(TAG, "onAdLoaded SUCCESS source=" + source + " isReady=" + safeIsReady(nativeAd));
                if (callback != null) callback.onSuccess(nativeAd);
            }

            @Override
            public void onAdClicked(TPAdInfo tpAdInfo) {
                Log.i(TAG, "onAdClicked from TradPlus SDK");
                // Always unlock like Google Ads path
                MAIN.post(SmartWakeAdManager::notifyAdClicked);
                if (callback != null) callback.onAdClicked();
            }

            @Override
            public void onAdImpression(TPAdInfo tpAdInfo) {
                Log.i(TAG, "onAdImpression");
            }

            @Override
            public void onAdLoadFailed(TPAdError tpAdError) {
                int code = tpAdError != null ? tpAdError.getErrorCode() : -1;
                String err = tpAdError != null ? tpAdError.getErrorMsg() : "Load failed";
                Log.e(TAG, "onAdLoadFailed code=" + code + " msg=" + err);
                if (callback != null) callback.onFailure("code=" + code + " msg=" + err);
            }
        };
    }

    /**
     * Bring FB ad views above lockscreen gesture layer; do NOT replace SDK click listeners.
     */
    private static void ensureFbClickable(ViewGroup container) {
        try {
            if (container.getChildCount() == 0) return;
            View root = container.getChildAt(0);
            root.setClickable(true);
            root.setFocusable(true);

            View cta = root.findViewById(R.id.tp_native_cta_btn);
            if (cta != null) {
                cta.setClickable(true);
                cta.setFocusable(true);
                cta.bringToFront();
                Log.i(TAG, "CTA made clickable/front");
            }

            View title = root.findViewById(R.id.tp_native_title);
            if (title != null) {
                title.setClickable(true);
            }
            View media = root.findViewById(R.id.tp_mopub_native_main_image);
            if (media != null) {
                media.setClickable(true);
            }
            View icon = root.findViewById(R.id.tp_native_icon_image);
            if (icon != null) {
                icon.setClickable(true);
            }

            // Prevent parent swipe/root from eating FB ad touches
            container.setOnTouchListener((v, event) -> {
                // Let children handle; don't steal
                return false;
            });
            Log.i(TAG, "ensureFbClickable done");
        } catch (Throwable t) {
            Log.w(TAG, "ensureFbClickable: " + t.getMessage());
        }
    }

    public static boolean isReady(TPNative nativeAd) {
        return safeIsReady(nativeAd);
    }

    private static boolean safeIsReady(TPNative nativeAd) {
        if (nativeAd == null) return false;
        try {
            return nativeAd.isReady();
        } catch (Throwable t) {
            Log.w(TAG, "isReady() threw: " + t.getMessage() + " — treating as ready");
            return true;
        }
    }
}

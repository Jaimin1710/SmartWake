package com.sololine.smartwake.ads;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.ViewGroup;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;

/** Filter: adb logcat -s SmartWake_FB */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface TradPlusCallback {
        void onSuccess(TPNative tpNative);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String placementId, TradPlusCallback callback) {
        Log.i(TAG, "loadNativeAd placement=" + placementId);
        if (context == null || placementId == null || placementId.trim().isEmpty()) {
            Log.e(TAG, "ABORT empty placement");
            if (callback != null) callback.onFailure("Empty TradPlus placement id");
            return;
        }

        try {
            Context appContext = context.getApplicationContext();
            TPNative nativeAd = new TPNative(appContext, placementId.trim());
            nativeAd.setAdListener(createListener(nativeAd, callback));
            nativeAd.loadAd();
            Log.i(TAG, "loadAd() invoked");
        } catch (Throwable t) {
            Log.e(TAG, "loadNativeAd EXCEPTION: " + t.getMessage(), t);
            if (callback != null) {
                callback.onFailure(t.getMessage() != null ? t.getMessage() : "TradPlus load crash");
            }
        }
    }

    /**
     * Show using official TradPlus ID layout + 3-arg showAd(scene="") like demo.
     * Click → notifyAdClicked → unlock (same as Google).
     */
    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        Log.i(TAG, "showAd isReady=" + safeIsReady(nativeAd));
        if (container == null || nativeAd == null) {
            Log.e(TAG, "showAd ABORT null");
            return false;
        }
        try {
            nativeAd.setAdListener(createListener(nativeAd, new TradPlusCallback() {
                @Override public void onSuccess(TPNative tpNative) { }
                @Override public void onFailure(String reason) { }
                @Override
                public void onAdClicked() {
                    Log.i(TAG, "CLICK callback → unlock");
                    MAIN.post(SmartWakeAdManager::notifyAdClicked);
                }
            }));

            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);
            // Do NOT set OnTouchListener on container — steals FB MediaView/CTA clicks

            // Demo uses 3-arg: showAd(container, layout, sceneId)
            nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");

            Log.i(TAG, "showAd SUCCESS childCount=" + container.getChildCount());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd EXCEPTION: " + t.getMessage(), t);
            // Fallback 2-arg
            try {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native);
                Log.i(TAG, "showAd 2-arg fallback OK");
                return true;
            } catch (Throwable t2) {
                Log.e(TAG, "showAd fallback failed: " + t2.getMessage(), t2);
                return false;
            }
        }
    }

    private static NativeAdListener createListener(TPNative nativeAd, TradPlusCallback callback) {
        return new NativeAdListener() {
            @Override
            public void onAdLoaded(TPAdInfo tpAdInfo, TPBaseAd tpBaseAd) {
                String source = tpAdInfo != null ? String.valueOf(tpAdInfo.adSourceName) : "?";
                Log.i(TAG, "onAdLoaded source=" + source + " ready=" + safeIsReady(nativeAd));
                if (callback != null) callback.onSuccess(nativeAd);
            }

            @Override
            public void onAdClicked(TPAdInfo tpAdInfo) {
                Log.i(TAG, "onAdClicked SDK");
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

    public static boolean isReady(TPNative nativeAd) {
        return safeIsReady(nativeAd);
    }

    private static boolean safeIsReady(TPNative nativeAd) {
        if (nativeAd == null) return false;
        try {
            return nativeAd.isReady();
        } catch (Throwable t) {
            return true;
        }
    }
}

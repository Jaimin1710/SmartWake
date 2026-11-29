package com.sololine.smartwake.ads;

import android.content.Context;
import android.util.Log;
import android.view.ViewGroup;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;

public class TradPlusHelper {

    private static final String TAG = "SmartWake";

    public interface TradPlusCallback {
        void onSuccess(TPNative tpNative);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String placementId, TradPlusCallback callback) {
        if (context == null || placementId == null || placementId.trim().isEmpty()) {
            if (callback != null) callback.onFailure("Empty TradPlus placement id");
            return;
        }

        try {
            Context appContext = context.getApplicationContext();
            TPNative nativeAd = new TPNative(appContext, placementId.trim());
            nativeAd.setAdListener(new NativeAdListener() {
                @Override
                public void onAdLoaded(TPAdInfo tpAdInfo, TPBaseAd tpBaseAd) {
                    Log.d(TAG, "TRADPLUS HELPER: Native Ad loaded successfully!"
                            + (tpAdInfo != null ? (" source=" + tpAdInfo.adSourceName) : ""));
                    if (callback != null) callback.onSuccess(nativeAd);
                }

                @Override
                public void onAdClicked(TPAdInfo tpAdInfo) {
                    Log.d(TAG, "TRADPLUS HELPER: Ad clicked!");
                    if (callback != null) callback.onAdClicked();
                }

                @Override
                public void onAdImpression(TPAdInfo tpAdInfo) {
                    Log.d(TAG, "TRADPLUS HELPER: Impression logged.");
                }

                @Override
                public void onAdLoadFailed(TPAdError tpAdError) {
                    String err = (tpAdError != null) ? tpAdError.getErrorMsg() : "Load failed";
                    int code = (tpAdError != null) ? tpAdError.getErrorCode() : -1;
                    Log.w(TAG, "TRADPLUS HELPER: onAdLoadFailed code=" + code + " msg=" + err);
                    if (callback != null) callback.onFailure(err);
                }
            });

            nativeAd.loadAd();
            Log.d(TAG, "TRADPLUS HELPER: Requested TradPlus Native Ad placement=" + placementId);
        } catch (Throwable t) {
            Log.e(TAG, "TRADPLUS HELPER ERROR: " + t.getMessage(), t);
            if (callback != null) callback.onFailure(t.getMessage() != null ? t.getMessage() : "TradPlus load crash");
        }
    }

    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        if (container == null || nativeAd == null) return false;
        try {
            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);

            // Must use TradPlus-mapped IDs (tp_native_title, tp_native_text, ...)
            nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native);
            Log.d(TAG, "TRADPLUS HELPER: showAd rendered with TradPlus layout IDs.");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "TRADPLUS HELPER ERROR showing ad: " + t.getMessage(), t);
            return false;
        }
    }

    public static boolean isReady(TPNative nativeAd) {
        if (nativeAd == null) return false;
        try {
            return nativeAd.isReady();
        } catch (Throwable t) {
            return true; // older SDKs may not expose isReady the same way
        }
    }
}

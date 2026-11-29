package com.sololine.smartwake.ads;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.sololine.smartwake.R;
import com.sololine.smartwake.SmartWakeConfig;
import com.sololine.smartwake.analytics.SmartWakeAnalytics;
import com.sololine.smartwake.model.SmartWakeRemoteModel;

import java.util.List;

/**
 * Wake path = cache-hit ONLY (0 network delay).
 * Cache miss on wake = hide ad + background preload for next power-on.
 * Live network load is never started from the lockscreen frame path.
 */
public class SmartWakeAdManager {

    private static final String TAG = "SmartWake";

    private static Object cachedAdMobNativeAd = null;
    private static Object cachedTradPlusNativeAd = null;

    private static boolean isAdMobLoading = false;
    private static boolean isTradPlusLoading = false;

    private static AdLoadCallback activeAdCallback = null;
    private static String activeAdType = "unknown";

    public interface AdLoadCallback {
        void onAdLoaded(View adView);
        void onAdFailedAll();
        void onAdClicked();
    }

    public static void notifyAdClicked() {
        if (activeAdCallback != null) {
            Log.d(TAG, "AD MANAGER: notifyAdClicked triggered! Notifying active listener.");
            activeAdCallback.onAdClicked();
        }
    }

    private static boolean isAdMobAvailable() {
        try {
            Class.forName("com.google.android.gms.ads.AdLoader");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isTradPlusAvailable() {
        try {
            Class.forName("com.tradplus.ads.open.nativead.TPNative");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasCachedNetworkAd() {
        return (cachedAdMobNativeAd != null) || (cachedTradPlusNativeAd != null);
    }

    /**
     * Preloads ads in background so the next SCREEN_ON can show instantly.
     * Call from SCREEN_OFF, unlock/dismiss, or init — never block the wake UI thread on network.
     */
    public static void preloadAds(Context context, SmartWakeRemoteModel model) {
        if (context == null || model == null || !model.showAd) return;

        Context appContext = context.getApplicationContext();

        if (model.admobNative != null && !model.admobNative.trim().isEmpty() && isAdMobAvailable()) {
            if (cachedAdMobNativeAd == null && !isAdMobLoading) {
                isAdMobLoading = true;
                Log.d(TAG, "AD MANAGER: Preloading fresh AdMob Native Ad in background...");
                AdMobHelper.loadNativeAd(appContext, model.admobNative, new AdMobHelper.AdMobCallback() {
                    @Override
                    public void onSuccess(com.google.android.gms.ads.nativead.NativeAd nativeAd) {
                        if (cachedAdMobNativeAd instanceof com.google.android.gms.ads.nativead.NativeAd) {
                            try {
                                ((com.google.android.gms.ads.nativead.NativeAd) cachedAdMobNativeAd).destroy();
                            } catch (Throwable ignored) {
                            }
                        }
                        cachedAdMobNativeAd = nativeAd;
                        isAdMobLoading = false;
                        Log.d(TAG, "AD MANAGER: Preloaded fresh AdMob Native Ad into memory cache!");
                    }

                    @Override
                    public void onFailure(String reason) {
                        isAdMobLoading = false;
                        Log.w(TAG, "AD MANAGER: Preload AdMob Native Ad failed: " + reason);
                    }

                    @Override
                    public void onAdClicked() {
                        SmartWakeAnalytics.logAdClick(appContext, "admob");
                        notifyAdClicked();
                    }
                });
            }
        }

        if (model.fbNative != null && !model.fbNative.trim().isEmpty() && isTradPlusAvailable()) {
            if (cachedTradPlusNativeAd == null && !isTradPlusLoading) {
                isTradPlusLoading = true;
                Log.d(TAG, "AD MANAGER: Preloading fresh TradPlus/Facebook Native Ad in background...");
                TradPlusHelper.loadNativeAd(appContext, model.fbNative, new TradPlusHelper.TradPlusCallback() {
                    @Override
                    public void onSuccess(com.tradplus.ads.open.nativead.TPNative tpNative) {
                        cachedTradPlusNativeAd = tpNative;
                        isTradPlusLoading = false;
                        Log.d(TAG, "AD MANAGER: Preloaded TradPlus Facebook Native Ad into memory cache!");
                    }

                    @Override
                    public void onFailure(String reason) {
                        isTradPlusLoading = false;
                        Log.w(TAG, "AD MANAGER: Preload TradPlus Facebook Native Ad failed: " + reason);
                    }

                    @Override
                    public void onAdClicked() {
                        SmartWakeAnalytics.logAdClick(appContext, "facebook");
                        notifyAdClicked();
                    }
                });
            }
        }
    }

    /**
     * Instant wake path: show ONLY a preloaded / local-sync ad. Never starts a live network load.
     * Consumes network ad cache so the next wake gets a fresh preloaded unit after unlock preload.
     */
    public static void showCachedAdOnly(Context context, ViewGroup container, SmartWakeRemoteModel model, AdLoadCallback callback) {
        if (container == null || model == null || !model.showAd) {
            if (callback != null) callback.onAdFailedAll();
            return;
        }

        activeAdCallback = callback;

        List<Integer> priorityList = model.adsPriority;
        if (priorityList == null || priorityList.isEmpty()) {
            // No priority config: still try any cached network ad, then custom
            if (tryShowCachedAdMob(context, container, callback)) return;
            if (tryShowCachedTradPlus(context, container, callback)) return;
            if (tryShowCustomInstant(context, container, model, callback)) return;
            Log.d(TAG, "AD MANAGER: Cache miss (no priority). Hiding ad; preload deferred to unlock/SCREEN_OFF.");
            if (callback != null) callback.onAdFailedAll();
            return;
        }

        int screenOnCount = SmartWakeConfig.getScreenOnCount(context);
        int primaryType = priorityList.get(screenOnCount % priorityList.size());
        Log.d(TAG, "AD MANAGER: Wake cache-only. Primary type: " + primaryType);

        if (tryShowByType(context, container, model, primaryType, callback)) {
            return;
        }

        // Fallback: other priority types that are already cached / instant (still no live network)
        if (model.adsFailPriority != null) {
            for (int type : model.adsFailPriority) {
                if (type == primaryType) continue;
                if (tryShowByType(context, container, model, type, callback)) {
                    return;
                }
            }
        }

        // Last resort: any other cached network ad regardless of priority rotation
        if (primaryType != 1 && tryShowCachedAdMob(context, container, callback)) return;
        if (primaryType != 2 && tryShowCachedTradPlus(context, container, callback)) return;

        Log.d(TAG, "AD MANAGER: Cache miss on wake. No live load. Hiding ad.");
        if (callback != null) callback.onAdFailedAll();
    }

    private static boolean tryShowByType(Context context, ViewGroup container, SmartWakeRemoteModel model,
                                         int adType, AdLoadCallback callback) {
        switch (adType) {
            case 1:
                return tryShowCachedAdMob(context, container, callback);
            case 2:
                return tryShowCachedTradPlus(context, container, callback);
            case 3:
                return tryShowCustomInstant(context, container, model, callback);
            default:
                return false;
        }
    }

    private static boolean tryShowCachedAdMob(Context context, ViewGroup container, AdLoadCallback callback) {
        if (!(cachedAdMobNativeAd instanceof com.google.android.gms.ads.nativead.NativeAd) || !isAdMobAvailable()) {
            return false;
        }
        Log.d(TAG, "AD MANAGER: Instant AdMob from memory cache (consumed).");
        com.google.android.gms.ads.nativead.NativeAd nativeAd =
                (com.google.android.gms.ads.nativead.NativeAd) cachedAdMobNativeAd;
        cachedAdMobNativeAd = null;

        View renderedView = AdMobHelper.renderNativeAdView(context, container, nativeAd);
        if (renderedView == null) {
            try {
                nativeAd.destroy();
            } catch (Throwable ignored) {
            }
            return false;
        }

        activeAdType = "admob";
        container.removeAllViews();
        container.addView(renderedView);
        SmartWakeAnalytics.logAdShow(context, "admob");
        if (callback != null) callback.onAdLoaded(renderedView);
        return true;
    }

    private static boolean tryShowCachedTradPlus(Context context, ViewGroup container, AdLoadCallback callback) {
        if (!(cachedTradPlusNativeAd instanceof com.tradplus.ads.open.nativead.TPNative) || !isTradPlusAvailable()) {
            return false;
        }
        Log.d(TAG, "AD MANAGER: Instant TradPlus/Facebook from memory cache (consumed).");
        com.tradplus.ads.open.nativead.TPNative tpNative =
                (com.tradplus.ads.open.nativead.TPNative) cachedTradPlusNativeAd;
        cachedTradPlusNativeAd = null;

        boolean shown = TradPlusHelper.showAd(context, container, tpNative);
        if (!shown) return false;

        activeAdType = "facebook";
        SmartWakeAnalytics.logAdShow(context, "facebook");
        if (callback != null) callback.onAdLoaded(container);
        return true;
    }

    /** Custom native is local JSON — sync inflate, zero network delay on wake. */
    private static boolean tryShowCustomInstant(Context context, ViewGroup container,
                                                SmartWakeRemoteModel model, AdLoadCallback callback) {
        View customView = buildCustomNativeAdView(context, container, model);
        if (customView == null) return false;

        activeAdType = "custom";
        container.removeAllViews();
        container.addView(customView);
        SmartWakeAnalytics.logAdShow(context, "custom");
        if (callback != null) callback.onAdLoaded(customView);
        return true;
    }

    /**
     * @deprecated Wake path must use {@link #showCachedAdOnly}. Kept for any external callers;
     * delegates to cache-only (no live load).
     */
    public static void loadAndDisplayAd(Context context, ViewGroup container, SmartWakeRemoteModel model, AdLoadCallback callback) {
        showCachedAdOnly(context, container, model, callback);
    }

    private static View buildCustomNativeAdView(Context context, ViewGroup container, SmartWakeRemoteModel model) {
        String title = "Special Offer";
        String desc = "Discover amazing features in our app!";
        String cta = "Install Now";
        String link = "https://play.google.com/store";
        String iconUrl = "";

        if (model != null && model.customNativeList != null && !model.customNativeList.isEmpty()) {
            int index = SmartWakeConfig.getCustomAdIndex(context);
            SmartWakeConfig.incrementCustomAdIndex(context);
            SmartWakeRemoteModel.CustomNativeAd adObj = model.customNativeList.get(index % model.customNativeList.size());
            if (adObj != null) {
                if (adObj.title != null && !adObj.title.trim().isEmpty()) title = adObj.title;
                if (adObj.description != null && !adObj.description.trim().isEmpty()) desc = adObj.description;
                if (adObj.cta != null && !adObj.cta.trim().isEmpty()) cta = adObj.cta;
                if (adObj.link != null && !adObj.link.trim().isEmpty()) link = adObj.link;
                if (adObj.icon != null && !adObj.icon.trim().isEmpty()) iconUrl = adObj.icon;
            }
        } else {
            return null;
        }

        try {
            View adView = LayoutInflater.from(context).inflate(R.layout.item_smart_wake_custom_ad, container, false);

            TextView titleTv = adView.findViewById(R.id.smartwake_ad_title);
            TextView descTv = adView.findViewById(R.id.smartwake_ad_desc);
            ImageView iconIv = adView.findViewById(R.id.smartwake_ad_icon);
            TextView ctaBtn = adView.findViewById(R.id.smartwake_ad_cta);

            if (titleTv != null) titleTv.setText(title);
            if (descTv != null) descTv.setText(desc);
            if (ctaBtn != null) ctaBtn.setText(cta);

            if (iconIv != null && !iconUrl.trim().isEmpty()) {
                loadIconAsync(iconIv, iconUrl);
            }

            final String finalLink = link;
            View.OnClickListener clickListener = v -> {
                if (finalLink != null && !finalLink.trim().isEmpty()) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(finalLink));
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_NO_HISTORY
                                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                        context.startActivity(intent);
                    } catch (Exception ignored) {
                    }
                }
                SmartWakeAnalytics.logAdClick(context, "custom");
                notifyAdClicked();
            };

            adView.setOnClickListener(clickListener);
            if (ctaBtn != null) ctaBtn.setOnClickListener(clickListener);

            return adView;
        } catch (Throwable e) {
            Log.e(TAG, "AD MANAGER ERROR building custom ad view: " + e.getMessage());
            return null;
        }
    }

    private static void loadIconAsync(ImageView imageView, String urlString) {
        if (imageView == null || urlString == null || urlString.trim().isEmpty()) return;

        new Thread(() -> {
            try {
                java.net.URL url = new java.net.URL(urlString);
                android.graphics.Bitmap bitmap = android.graphics.BitmapFactory.decodeStream(url.openStream());
                if (bitmap != null) {
                    imageView.post(() -> imageView.setImageBitmap(bitmap));
                }
            } catch (Throwable ignored) {
            }
        }).start();
    }
}

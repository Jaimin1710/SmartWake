package com.sololine.smartwake.ads;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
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
 * Wake path:
 * - AdMob / custom: prefer cache (instant).
 * - Facebook/TradPlus: cache-hit instant; cache-miss → live load on wake.
 */
public class SmartWakeAdManager {

    private static final String TAG = "SmartWake";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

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

    public static String getActiveAdType() {
        return activeAdType != null ? activeAdType : "unknown";
    }

    public static void notifyAdClicked() {
        Runnable unlock = () -> {
            if (activeAdCallback != null) {
                Log.i(TradPlusHelper.TAG, "notifyAdClicked → unlock lockscreen (type=" + activeAdType + ")");
                Log.d(TAG, "AD MANAGER: notifyAdClicked → onAdClicked/unlock");
                activeAdCallback.onAdClicked();
            } else {
                Log.w(TradPlusHelper.TAG, "notifyAdClicked but activeAdCallback=null");
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            unlock.run();
        } else {
            MAIN.post(unlock);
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
            Log.i(TradPlusHelper.TAG, "TradPlus SDK classes FOUND on classpath");
            return true;
        } catch (Throwable t) {
            Log.e(TradPlusHelper.TAG, "TradPlus SDK classes NOT on classpath: " + t.getMessage());
            return false;
        }
    }

    public static boolean hasCachedNetworkAd() {
        return (cachedAdMobNativeAd != null) || (cachedTradPlusNativeAd != null);
    }

    /** True while AdMob/TradPlus preload or live load is in flight. */
    public static boolean isAdsLoading() {
        return isAdMobLoading || isTradPlusLoading;
    }

    public static void preloadAds(Context context, SmartWakeRemoteModel model) {
        if (context == null || model == null || !model.showAd) return;

        Context appContext = context.getApplicationContext();

        if (model.admobNative != null && !model.admobNative.trim().isEmpty() && isAdMobAvailable()) {
            if (cachedAdMobNativeAd == null && !isAdMobLoading) {
                isAdMobLoading = true;
                Log.d(TAG, "AD MANAGER: Preloading fresh AdMob Native Ad in background...");
                AdMobHelper.loadNativeAd(appContext, model.admobNative, model.admobBigNative, new AdMobHelper.AdMobCallback() {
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
                Log.i(TradPlusHelper.TAG, "PRELOAD start placement=" + model.fbNative);
                TradPlusHelper.loadNativeAd(appContext, model.fbNative, new TradPlusHelper.TradPlusCallback() {
                    @Override
                    public void onSuccess(com.tradplus.ads.open.nativead.TPNative tpNative) {
                        cachedTradPlusNativeAd = tpNative;
                        isTradPlusLoading = false;
                        Log.i(TradPlusHelper.TAG, "PRELOAD success — cached for next wake");
                    }

                    @Override
                    public void onFailure(String reason) {
                        isTradPlusLoading = false;
                        Log.e(TradPlusHelper.TAG, "PRELOAD failed: " + reason);
                    }

                    @Override
                    public void onAdClicked() {
                        // Unlock is delayed inside TradPlusHelper (Play Store intent needs time)
                        SmartWakeAnalytics.logAdClick(appContext, "facebook");
                    }
                });
            } else {
                Log.i(TradPlusHelper.TAG, "PRELOAD skip cached=" + (cachedTradPlusNativeAd != null)
                        + " loading=" + isTradPlusLoading);
            }
        } else {
            Log.i(TradPlusHelper.TAG, "PRELOAD skip fbNativeEmpty="
                    + (model.fbNative == null || model.fbNative.trim().isEmpty())
                    + " tradPlusAvailable=" + isTradPlusAvailable());
        }
    }

    /**
     * Wake display: AdMob/custom cache-first; FB/TradPlus cache OR live load on miss.
     */
    public static void showCachedAdOnly(Context context, ViewGroup container, SmartWakeRemoteModel model, AdLoadCallback callback) {
        if (container == null || model == null || !model.showAd) {
            if (callback != null) callback.onAdFailedAll();
            return;
        }

        activeAdCallback = callback;

        List<Integer> priorityList = model.adsPriority;
        if (priorityList == null || priorityList.isEmpty()) {
            if (tryShowCachedAdMob(context, container, model, callback)) return;
            if (tryShowTradPlusCacheOrLive(context, container, model, callback)) return;
            if (tryShowCustomInstant(context, container, model, callback)) return;
            Log.d(TAG, "AD MANAGER: No ad available.");
            if (callback != null) callback.onAdFailedAll();
            return;
        }

        int screenOnCount = SmartWakeConfig.getScreenOnCount(context);
        int primaryType = priorityList.get(screenOnCount % priorityList.size());
        Log.i(TradPlusHelper.TAG, "WAKE show primaryType=" + primaryType
                + " adsPriority=" + priorityList
                + " fbNative=" + model.fbNative
                + " tradPlusAvailable=" + isTradPlusAvailable()
                + " cachedFB=" + (cachedTradPlusNativeAd != null));

        if (tryShowByType(context, container, model, primaryType, callback)) {
            return;
        }

        if (model.adsFailPriority != null) {
            for (int type : model.adsFailPriority) {
                if (type == primaryType) continue;
                if (tryShowByType(context, container, model, type, callback)) {
                    return;
                }
            }
        }

        if (primaryType != 1 && tryShowCachedAdMob(context, container, model, callback)) return;
        if (primaryType != 2 && tryShowTradPlusCacheOrLive(context, container, model, callback)) return;
        if (primaryType != 3 && tryShowCustomInstant(context, container, model, callback)) return;

        Log.d(TAG, "AD MANAGER: All ad attempts failed on wake.");
        if (callback != null) callback.onAdFailedAll();
    }

    private static boolean tryShowByType(Context context, ViewGroup container, SmartWakeRemoteModel model,
                                         int adType, AdLoadCallback callback) {
        switch (adType) {
            case 1:
                return tryShowCachedAdMob(context, container, model, callback);
            case 2:
                return tryShowTradPlusCacheOrLive(context, container, model, callback);
            case 3:
                return tryShowCustomInstant(context, container, model, callback);
            default:
                return false;
        }
    }

    private static boolean tryShowCachedAdMob(Context context, ViewGroup container,
                                              SmartWakeRemoteModel model, AdLoadCallback callback) {
        if (!(cachedAdMobNativeAd instanceof com.google.android.gms.ads.nativead.NativeAd) || !isAdMobAvailable()) {
            return false;
        }
        boolean bigNative = model == null || model.admobBigNative;
        Log.d(TAG, "AD MANAGER: Instant AdMob from cache (consumed). bigNative=" + bigNative);
        com.google.android.gms.ads.nativead.NativeAd nativeAd =
                (com.google.android.gms.ads.nativead.NativeAd) cachedAdMobNativeAd;
        cachedAdMobNativeAd = null;

        View renderedView = AdMobHelper.renderNativeAdView(context, container, nativeAd, bigNative);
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

    /**
     * FB/TradPlus: cache hit → instant show; cache miss → live load then show.
     * @return true if shown OR live-load started (caller should not mark total failure yet)
     */
    private static boolean tryShowTradPlusCacheOrLive(Context context, ViewGroup container,
                                                      SmartWakeRemoteModel model, AdLoadCallback callback) {
        if (!isTradPlusAvailable()) {
            Log.e(TradPlusHelper.TAG, "SKIP: TradPlus not available");
            return false;
        }
        if (model == null || model.fbNative == null || model.fbNative.trim().isEmpty()) {
            Log.e(TradPlusHelper.TAG, "SKIP: fb_native placement empty");
            return false;
        }

        // Prefer cache first (unlock-dialog + lockscreen). Do NOT destroy cache on Activity —
        // that raced with preload and made showdialog fail when show_lockscreen=false.
        if (tryShowCachedTradPlus(context, container, callback)) {
            return true;
        }

        Log.i(TradPlusHelper.TAG, "CACHE MISS → LIVE load placement=" + model.fbNative
                + " alreadyLoading=" + isTradPlusLoading);
        return liveLoadAndShowTradPlus(context, container, model, callback);
    }

    private static boolean tryShowCachedTradPlus(Context context, ViewGroup container, AdLoadCallback callback) {
        Object cached = cachedTradPlusNativeAd;
        if (cached == null || !isTradPlusAvailable()) return false;

        com.tradplus.ads.open.nativead.TPNative tpNative;
        try {
            tpNative = (com.tradplus.ads.open.nativead.TPNative) cached;
        } catch (ClassCastException e) {
            Log.e(TradPlusHelper.TAG, "CACHE cast failed: " + e.getMessage());
            cachedTradPlusNativeAd = null;
            return false;
        }

        if (!TradPlusHelper.isReady(tpNative)) {
            Log.w(TradPlusHelper.TAG, "CACHE not ready → will live load");
            cachedTradPlusNativeAd = null;
            return false;
        }

        cachedTradPlusNativeAd = null;
        Log.i(TradPlusHelper.TAG, "CACHE HIT → show now");

        boolean shown = TradPlusHelper.showAd(context, container, tpNative);
        if (!shown) return false;

        activeAdType = "facebook";
        SmartWakeAnalytics.logAdShow(context, "facebook");
        if (callback != null) callback.onAdLoaded(container);
        return true;
    }

    private static boolean liveLoadAndShowTradPlus(Context context, ViewGroup container,
                                                   SmartWakeRemoteModel model, AdLoadCallback callback) {
        if (isTradPlusLoading) {
            // Preload in flight — wait briefly then use cache / retry (unlock-dialog race)
            Log.w(TradPlusHelper.TAG, "LIVE wait — preload already in flight");
            MAIN.postDelayed(() -> {
                if (container.getWindowToken() == null) return;
                if (tryShowCachedTradPlus(context, container, callback)) return;
                if (!isTradPlusLoading) {
                    liveLoadAndShowTradPlus(context, container, model, callback);
                    return;
                }
                // Still loading — one more wait, then custom/AdMob fallback
                MAIN.postDelayed(() -> {
                    if (container.getWindowToken() == null) return;
                    if (tryShowCachedTradPlus(context, container, callback)) return;
                    if (tryShowCachedAdMob(context, container, model, callback)) return;
                    if (tryShowCustomInstant(context, container, model, callback)) return;
                    if (callback != null) callback.onAdFailedAll();
                }, 1200);
            }, 800);
            return true; // handling async — do not fail caller yet
        }

        // Prefer Activity context so FB click registration works when shown immediately
        isTradPlusLoading = true;
        container.setVisibility(View.VISIBLE);
        Log.i(TradPlusHelper.TAG, "LIVE load start placement=" + model.fbNative);

        TradPlusHelper.loadNativeAd(context, model.fbNative, new TradPlusHelper.TradPlusCallback() {
            @Override
            public void onSuccess(com.tradplus.ads.open.nativead.TPNative tpNative) {
                isTradPlusLoading = false;
                MAIN.post(() -> {
                    if (container.getWindowToken() == null) {
                        cachedTradPlusNativeAd = tpNative;
                        Log.w(TradPlusHelper.TAG, "LIVE loaded but container gone — cached");
                        return;
                    }
                    boolean shown = TradPlusHelper.showAd(context, container, tpNative);
                    if (shown) {
                        activeAdType = "facebook";
                        SmartWakeAnalytics.logAdShow(context, "facebook");
                        if (callback != null) callback.onAdLoaded(container);
                        Log.i(TradPlusHelper.TAG, "LIVE show SUCCESS on wake");
                    } else {
                        cachedTradPlusNativeAd = tpNative;
                        Log.e(TradPlusHelper.TAG, "LIVE loaded but showAd FAILED");
                        if (!tryShowCachedAdMob(context, container, model, callback)
                                && !tryShowCustomInstant(context, container, model, callback)
                                && callback != null) {
                            callback.onAdFailedAll();
                        }
                    }
                });
            }

            @Override
            public void onFailure(String reason) {
                isTradPlusLoading = false;
                Log.e(TradPlusHelper.TAG, "LIVE load FAILED: " + reason);
                MAIN.post(() -> {
                    if (!tryShowCachedAdMob(context, container, model, callback)
                            && !tryShowCustomInstant(context, container, model, callback)
                            && callback != null) {
                        callback.onAdFailedAll();
                    }
                });
            }

            @Override
            public void onAdClicked() {
                // Unlock is delayed inside TradPlusHelper (Play Store intent needs time)
                SmartWakeAnalytics.logAdClick(context, "facebook");
            }
        });

        return true;
    }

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

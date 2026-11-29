package com.sololine.smartwake.ads;

import android.content.Context;
import android.graphics.Rect;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MediaAspectRatio;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.nativead.AdChoicesView;
import com.google.android.gms.ads.nativead.MediaView;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdOptions;
import com.google.android.gms.ads.nativead.NativeAdView;
import com.sololine.smartwake.R;

/**
 * AdMob diagnostics.
 * Filter: adb logcat -s SmartWake_ADMOB
 */
public class AdMobHelper {

    public static final String TAG = "SmartWake_ADMOB";
    private static boolean initialized = false;

    public interface AdMobCallback {
        void onSuccess(NativeAd nativeAd);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String adUnitId, AdMobCallback callback) {
        loadNativeAd(context, adUnitId, true, callback);
    }

    public static void loadNativeAd(Context context, String adUnitId, boolean bigNative, AdMobCallback callback) {
        try {
            if (!initialized) {
                MobileAds.initialize(context.getApplicationContext());
                initialized = true;
            }

            NativeAdOptions.Builder optionsBuilder = new NativeAdOptions.Builder()
                    .setRequestMultipleImages(false)
                    .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT);

            if (bigNative) {
                optionsBuilder.setMediaAspectRatio(MediaAspectRatio.LANDSCAPE);
            } else {
                optionsBuilder.setMediaAspectRatio(MediaAspectRatio.ANY);
            }

            AdLoader adLoader = new AdLoader.Builder(context, adUnitId)
                    .forNativeAd(nativeAd -> {
                        Log.i(TAG, "LOADED bigNative=" + bigNative
                                + " hasMedia=" + (nativeAd.getMediaContent() != null)
                                + " headline=" + nativeAd.getHeadline());
                        if (callback != null) callback.onSuccess(nativeAd);
                    })
                    .withNativeAdOptions(optionsBuilder.build())
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdClicked() {
                            Log.i(TAG, ">>> onAdClicked → unlock");
                            SmartWakeAdManager.notifyAdClicked();
                            if (callback != null) callback.onAdClicked();
                        }

                        @Override
                        public void onAdFailedToLoad(LoadAdError loadAdError) {
                            String err = (loadAdError != null) ? loadAdError.getMessage() : "Unknown error";
                            Log.e(TAG, "onAdFailedToLoad: " + err);
                            if (callback != null) callback.onFailure(err);
                        }
                    })
                    .build();

            adLoader.loadAd(new AdRequest.Builder().build());
            Log.i(TAG, "Requested unit=" + adUnitId + " bigNative=" + bigNative);
        } catch (Throwable t) {
            Log.e(TAG, "load ERROR: " + t.getMessage(), t);
            if (callback != null) callback.onFailure(t.getMessage());
        }
    }

    public static View renderNativeAdView(Context context, ViewGroup container, NativeAd nativeAd) {
        return renderNativeAdView(context, container, nativeAd, true);
    }

    public static View renderNativeAdView(Context context, ViewGroup container, NativeAd nativeAd, boolean bigNative) {
        if (context == null || nativeAd == null) return null;

        try {
            int layoutRes = bigNative
                    ? R.layout.item_smart_wake_admob_native
                    : R.layout.item_smart_wake_admob_small;

            NativeAdView nativeAdView = (NativeAdView) LayoutInflater.from(context)
                    .inflate(layoutRes, container, false);
            nativeAdView.setClipChildren(false);
            nativeAdView.setClipToPadding(false);

            TextView titleTv = nativeAdView.findViewById(R.id.smartwake_ad_title);
            TextView descTv = nativeAdView.findViewById(R.id.smartwake_ad_desc);
            ImageView iconIv = nativeAdView.findViewById(R.id.smartwake_ad_icon);
            TextView ctaBtn = nativeAdView.findViewById(R.id.smartwake_ad_cta);
            AdChoicesView adChoicesView = nativeAdView.findViewById(R.id.smartwake_ad_choices);
            MediaView mediaView = nativeAdView.findViewById(R.id.smartwake_ad_media);

            Log.i(TAG, "RENDER bigNative=" + bigNative
                    + " adChoicesView=" + (adChoicesView != null)
                    + " mediaView=" + (mediaView != null)
                    + " layout=" + (bigNative ? "admob_native" : "admob_small"));

            if (adChoicesView != null) {
                adChoicesView.setVisibility(View.VISIBLE);
                nativeAdView.setAdChoicesView(adChoicesView);
                Log.i(TAG, "setAdChoicesView OK");
            } else {
                Log.e(TAG, "AdChoicesView NULL in layout — (i) cannot show");
            }

            if (bigNative && mediaView != null) {
                if (nativeAd.getMediaContent() != null) {
                    mediaView.setMediaContent(nativeAd.getMediaContent());
                    nativeAdView.setMediaView(mediaView);
                    mediaView.setVisibility(View.VISIBLE);
                } else {
                    mediaView.setVisibility(View.GONE);
                    Log.w(TAG, "No mediaContent on native ad");
                }
            }

            if (titleTv != null && nativeAd.getHeadline() != null) {
                titleTv.setText(nativeAd.getHeadline());
                nativeAdView.setHeadlineView(titleTv);
            }
            if (descTv != null && nativeAd.getBody() != null) {
                descTv.setText(nativeAd.getBody());
                nativeAdView.setBodyView(descTv);
            }
            if (ctaBtn != null && nativeAd.getCallToAction() != null) {
                ctaBtn.setText(nativeAd.getCallToAction());
                nativeAdView.setCallToActionView(ctaBtn);
            }
            if (iconIv != null) {
                if (nativeAd.getIcon() != null && nativeAd.getIcon().getDrawable() != null) {
                    iconIv.setImageDrawable(nativeAd.getIcon().getDrawable());
                    iconIv.setVisibility(View.VISIBLE);
                    nativeAdView.setIconView(iconIv);
                } else if (!bigNative) {
                    iconIv.setVisibility(View.VISIBLE);
                } else {
                    iconIv.setVisibility(View.GONE);
                }
            }

            nativeAdView.setNativeAd(nativeAd);
            Log.i(TAG, "setNativeAd done");

            dumpAdChoices(nativeAdView, adChoicesView, "immediate");
            nativeAdView.post(() -> dumpAdChoices(nativeAdView, adChoicesView, "post"));
            nativeAdView.postDelayed(() -> dumpAdChoices(nativeAdView, adChoicesView, "post500"), 500);

            return nativeAdView;
        } catch (Throwable t) {
            Log.e(TAG, "render ERROR: " + t.getMessage(), t);
            return null;
        }
    }

    private static void dumpAdChoices(NativeAdView nativeAdView, AdChoicesView adChoicesView, String when) {
        try {
            Log.i(TAG, "======== ADCHOICES DUMP @" + when + " ========");
            Log.i(TAG, "nativeAdView " + describe(nativeAdView));
            if (adChoicesView == null) {
                Log.e(TAG, "adChoicesView is NULL");
                return;
            }
            adChoicesView.bringToFront();
            adChoicesView.setVisibility(View.VISIBLE);
            Log.i(TAG, "adChoices " + describe(adChoicesView)
                    + " childCount=" + adChoicesView.getChildCount());
            for (int i = 0; i < adChoicesView.getChildCount(); i++) {
                Log.i(TAG, "  choicesChild[" + i + "] " + describe(adChoicesView.getChildAt(i)));
            }
            // Also scan NativeAdView for any AdChoices-like children SDK may have added
            for (int i = 0; i < nativeAdView.getChildCount(); i++) {
                View c = nativeAdView.getChildAt(i);
                Log.i(TAG, "nativeChild[" + i + "] " + describe(c)
                        + " class=" + c.getClass().getName());
            }
            Log.i(TAG, "======== ADCHOICES END ========");
        } catch (Throwable t) {
            Log.e(TAG, "dumpAdChoices error: " + t.getMessage(), t);
        }
    }

    private static String describe(View v) {
        if (v == null) return "null";
        Rect r = new Rect();
        boolean vis = v.getGlobalVisibleRect(r);
        return v.getClass().getSimpleName()
                + " vis=" + v.getVisibility()
                + " shown=" + v.isShown()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " alpha=" + v.getAlpha()
                + " elev=" + v.getElevation()
                + " globalVisible=" + vis + r.toShortString();
    }
}

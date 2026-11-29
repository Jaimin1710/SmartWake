package com.sololine.smartwake.ads;

import android.content.Context;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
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

public class AdMobHelper {

    private static final String TAG = "SmartWake";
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
                        Log.d(TAG, "ADMOB HELPER: Native Ad loaded. bigNative=" + bigNative
                                + " hasMedia=" + (nativeAd.getMediaContent() != null));
                        if (callback != null) callback.onSuccess(nativeAd);
                    })
                    .withNativeAdOptions(optionsBuilder.build())
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdClicked() {
                            Log.d(TAG, "ADMOB HELPER: onAdClicked → unlock");
                            SmartWakeAdManager.notifyAdClicked();
                            if (callback != null) callback.onAdClicked();
                        }

                        @Override
                        public void onAdFailedToLoad(LoadAdError loadAdError) {
                            String err = (loadAdError != null) ? loadAdError.getMessage() : "Unknown error";
                            Log.w(TAG, "ADMOB HELPER: onAdFailedToLoad - " + err);
                            if (callback != null) callback.onFailure(err);
                        }
                    })
                    .build();

            adLoader.loadAd(new AdRequest.Builder().build());
            Log.d(TAG, "ADMOB HELPER: Requested AdMob native (big=" + bigNative + ") unit=" + adUnitId);
        } catch (Throwable t) {
            Log.e(TAG, "ADMOB HELPER ERROR: " + t.getMessage(), t);
            if (callback != null) callback.onFailure(t.getMessage());
        }
    }

    public static View renderNativeAdView(Context context, ViewGroup container, NativeAd nativeAd) {
        return renderNativeAdView(context, container, nativeAd, true);
    }

    public static View renderNativeAdView(Context context, ViewGroup container, NativeAd nativeAd, boolean bigNative) {
        if (context == null || nativeAd == null) return null;

        try {
            NativeAdView nativeAdView = new NativeAdView(context);
            nativeAdView.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            nativeAdView.setClipChildren(false);
            nativeAdView.setClipToPadding(false);

            int pad = dp(context, 4);
            // Leave room so (i) is not clipped by card corners
            nativeAdView.setPadding(0, pad, pad, 0);

            int layoutRes = bigNative
                    ? R.layout.item_smart_wake_admob_native
                    : R.layout.item_smart_wake_admob_small;

            View adLayout = LayoutInflater.from(context).inflate(layoutRes, nativeAdView, false);
            nativeAdView.addView(adLayout, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            TextView titleTv = adLayout.findViewById(R.id.smartwake_ad_title);
            TextView descTv = adLayout.findViewById(R.id.smartwake_ad_desc);
            ImageView iconIv = adLayout.findViewById(R.id.smartwake_ad_icon);
            TextView ctaBtn = adLayout.findViewById(R.id.smartwake_ad_cta);

            if (bigNative) {
                MediaView mediaView = adLayout.findViewById(R.id.smartwake_ad_media);
                if (mediaView != null) {
                    if (nativeAd.getMediaContent() != null) {
                        mediaView.setMediaContent(nativeAd.getMediaContent());
                        nativeAdView.setMediaView(mediaView);
                        mediaView.setVisibility(View.VISIBLE);
                    } else {
                        mediaView.setVisibility(View.GONE);
                    }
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

            // Explicit AdChoices (i) overlay — top-right, above card (small + big)
            AdChoicesView adChoicesView = new AdChoicesView(context);
            FrameLayout.LayoutParams choicesLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            choicesLp.gravity = Gravity.TOP | Gravity.END;
            int m = dp(context, 2);
            choicesLp.setMargins(m, m, m, m);
            adChoicesView.setMinimumWidth(dp(context, 20));
            adChoicesView.setMinimumHeight(dp(context, 20));
            adChoicesView.setLayoutParams(choicesLp);
            adChoicesView.setVisibility(View.VISIBLE);
            adChoicesView.setElevation(24f);
            adChoicesView.setClickable(true);
            nativeAdView.addView(adChoicesView);
            nativeAdView.setAdChoicesView(adChoicesView);

            nativeAdView.setNativeAd(nativeAd);

            // Keep (i) on top after SDK injects icon drawable
            adChoicesView.bringToFront();
            adChoicesView.setVisibility(View.VISIBLE);
            nativeAdView.post(() -> {
                adChoicesView.bringToFront();
                adChoicesView.setVisibility(View.VISIBLE);
                adChoicesView.requestLayout();
                Log.d(TAG, "ADMOB HELPER: AdChoices (i) placed. bigNative=" + bigNative
                        + " w=" + adChoicesView.getWidth()
                        + " h=" + adChoicesView.getHeight()
                        + " children=" + adChoicesView.getChildCount());
            });

            Log.d(TAG, "ADMOB HELPER: NativeAdView bound. bigNative=" + bigNative);
            return nativeAdView;
        } catch (Throwable t) {
            Log.e(TAG, "ADMOB HELPER ERROR rendering view: " + t.getMessage(), t);
            return null;
        }
    }

    private static int dp(Context context, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics()));
    }
}

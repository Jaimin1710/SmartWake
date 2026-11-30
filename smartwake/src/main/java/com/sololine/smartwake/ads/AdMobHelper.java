package com.sololine.smartwake.ads;

import android.content.Context;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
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

/**
 * After setNativeAd, GMA inserts a full-size FrameLayout on top of NativeAdView.
 * AdChoices inside RelativeLayout ends up under that overlay (invisible (i)).
 * Fix: re-parent AdChoicesView as the LAST direct child of NativeAdView.
 */
public class AdMobHelper {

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

            NativeAdOptions options = new NativeAdOptions.Builder()
                    .setRequestMultipleImages(false)
                    .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                    .setMediaAspectRatio(bigNative ? MediaAspectRatio.LANDSCAPE : MediaAspectRatio.ANY)
                    .build();

            AdLoader adLoader = new AdLoader.Builder(context, adUnitId)
                    .forNativeAd(nativeAd -> {
                        if (callback != null) callback.onSuccess(nativeAd);
                    })
                    .withNativeAdOptions(options)
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdClicked() {
                            SmartWakeAdManager.notifyAdClicked();
                            if (callback != null) callback.onAdClicked();
                        }

                        @Override
                        public void onAdFailedToLoad(LoadAdError loadAdError) {
                            String err = loadAdError != null ? loadAdError.getMessage() : "Unknown";
                            if (callback != null) callback.onFailure(err);
                        }
                    })
                    .build();

            adLoader.loadAd(new AdRequest.Builder().build());
        } catch (Throwable t) {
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

            if (bigNative && mediaView != null) {
                if (nativeAd.getMediaContent() != null) {
                    mediaView.setMediaContent(nativeAd.getMediaContent());
                    nativeAdView.setMediaView(mediaView);
                    mediaView.setVisibility(View.VISIBLE);
                } else {
                    mediaView.setVisibility(View.GONE);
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

            // AdChoices MUST be set BEFORE setNativeAd or childCount stays 0 (no (i) icon)
            if (adChoicesView == null) {
                adChoicesView = new AdChoicesView(context);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                lp.gravity = Gravity.TOP | Gravity.END;
                int margin = dp(context, 4);
                lp.setMargins(margin, margin, margin, margin);
                adChoicesView.setMinimumWidth(dp(context, 20));
                adChoicesView.setMinimumHeight(dp(context, 20));
                nativeAdView.addView(adChoicesView, lp);
            }
            adChoicesView.setVisibility(View.VISIBLE);
            nativeAdView.setAdChoicesView(adChoicesView);

            nativeAdView.setNativeAd(nativeAd);

            // GMA overlay FrameLayout is added on top — keep re-asserting AdChoices as last child
            bringAdChoicesAboveOverlay(nativeAdView);
            dumpAdChoices(nativeAdView, nativeAdView.getAdChoicesView(), "immediate");
            nativeAdView.post(() -> {
                bringAdChoicesAboveOverlay(nativeAdView);
                dumpAdChoices(nativeAdView, nativeAdView.getAdChoicesView(), "post");
            });
            nativeAdView.postDelayed(() -> {
                bringAdChoicesAboveOverlay(nativeAdView);
                dumpAdChoices(nativeAdView, nativeAdView.getAdChoicesView(), "post500");
            }, 500);

            return nativeAdView;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Move AdChoices to last NativeAdView child so it draws above GMA's full-size overlay. */
    private static void bringAdChoicesAboveOverlay(NativeAdView nativeAdView) {
        try {
            AdChoicesView adChoices = nativeAdView.getAdChoicesView();
            if (adChoices == null) adChoices = findAdChoices(nativeAdView);
            if (adChoices == null) return;

            ViewParent parent = adChoices.getParent();
            if (parent instanceof ViewGroup && parent != nativeAdView) {
                ((ViewGroup) parent).removeView(adChoices);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                lp.gravity = Gravity.TOP | Gravity.END;
                adChoices.setLayoutParams(lp);
                nativeAdView.addView(adChoices);
                nativeAdView.setAdChoicesView(adChoices);
            } else if (parent == nativeAdView) {
                int last = nativeAdView.getChildCount() - 1;
                if (last >= 0 && nativeAdView.getChildAt(last) != adChoices) {
                    nativeAdView.removeView(adChoices);
                    nativeAdView.addView(adChoices);
                }
            }

            adChoices.setVisibility(View.VISIBLE);
            adChoices.setElevation(64f);
            adChoices.setTranslationZ(64f);
            adChoices.bringToFront();
            // Overlay must not eat AdChoices taps
            for (int i = 0; i < nativeAdView.getChildCount(); i++) {
                View c = nativeAdView.getChildAt(i);
                if (c != adChoices && c instanceof FrameLayout
                        && c.getClass() == FrameLayout.class) {
                    c.setClickable(false);
                    c.setFocusable(false);
                }
            }
            nativeAdView.invalidate();
        } catch (Throwable t) {
        }
    }

    private static AdChoicesView findAdChoices(View root) {
        if (root instanceof AdChoicesView) return (AdChoicesView) root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                AdChoicesView found = findAdChoices(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void dumpAdChoices(NativeAdView nativeAdView, AdChoicesView adChoicesView, String when) {
        try {
            for (int i = 0; i < nativeAdView.getChildCount(); i++) {
                View c = nativeAdView.getChildAt(i);
                if (c instanceof ViewGroup && c.getClass().getSimpleName().contains("Frame")) {
                    ViewGroup g = (ViewGroup) c;
                    for (int j = 0; j < Math.min(g.getChildCount(), 6); j++) {
                    }
                }
            }
            if (adChoicesView != null) {
                if (adChoicesView.getChildCount() > 0) {
                    for (int i = 0; i < adChoicesView.getChildCount(); i++) {
                    }
                }
            } else {
            }
        } catch (Throwable t) {
        }
    }

    private static int indexInParent(View v) {
        if (!(v.getParent() instanceof ViewGroup)) return -1;
        ViewGroup p = (ViewGroup) v.getParent();
        for (int i = 0; i < p.getChildCount(); i++) {
            if (p.getChildAt(i) == v) return i;
        }
        return -1;
    }

    private static int dp(Context context, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics()));
    }

    private static String describe(View v) {
        if (v == null) return "null";
        Rect r = new Rect();
        boolean vis = v.getGlobalVisibleRect(r);
        return v.getClass().getSimpleName()
                + " vis=" + v.getVisibility()
                + " shown=" + v.isShown()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " elev=" + v.getElevation()
                + " globalVisible=" + vis + r.toShortString();
    }
}

package com.sololine.smartwake.ads;

import android.content.Context;
import android.graphics.Rect;
import android.util.Log;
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
 * Filter: adb logcat -s SmartWake_ADMOB
 *
 * After setNativeAd, GMA inserts a full-size FrameLayout on top of NativeAdView.
 * AdChoices inside RelativeLayout ends up under that overlay (invisible (i)).
 * Fix: re-parent AdChoicesView as the LAST direct child of NativeAdView.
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

            NativeAdOptions options = new NativeAdOptions.Builder()
                    .setRequestMultipleImages(false)
                    .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                    .setMediaAspectRatio(bigNative ? MediaAspectRatio.LANDSCAPE : MediaAspectRatio.ANY)
                    .build();

            AdLoader adLoader = new AdLoader.Builder(context, adUnitId)
                    .forNativeAd(nativeAd -> {
                        Log.i(TAG, "LOADED bigNative=" + bigNative
                                + " hasMedia=" + (nativeAd.getMediaContent() != null));
                        if (callback != null) callback.onSuccess(nativeAd);
                    })
                    .withNativeAdOptions(options)
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdClicked() {
                            Log.i(TAG, ">>> onAdClicked → unlock");
                            SmartWakeAdManager.notifyAdClicked();
                            if (callback != null) callback.onAdClicked();
                        }

                        @Override
                        public void onAdFailedToLoad(LoadAdError loadAdError) {
                            String err = loadAdError != null ? loadAdError.getMessage() : "Unknown";
                            Log.e(TAG, "onAdFailedToLoad: " + err);
                            if (callback != null) callback.onFailure(err);
                        }
                    })
                    .build();

            adLoader.loadAd(new AdRequest.Builder().build());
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
            Log.i(TAG, "setAdChoicesView OK (before setNativeAd)");

            nativeAdView.setNativeAd(nativeAd);
            Log.i(TAG, "setNativeAd done");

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
            Log.e(TAG, "render ERROR: " + t.getMessage(), t);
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
            Log.i(TAG, "AdChoices brought above overlay index=" + indexInParent(adChoices)
                    + " childCount=" + adChoices.getChildCount());
        } catch (Throwable t) {
            Log.e(TAG, "bringAdChoicesAboveOverlay: " + t.getMessage(), t);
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
            Log.i(TAG, "======== ADCHOICES DUMP @" + when + " ========");
            Log.i(TAG, "nativeAdView " + describe(nativeAdView)
                    + " childCount=" + nativeAdView.getChildCount());
            for (int i = 0; i < nativeAdView.getChildCount(); i++) {
                View c = nativeAdView.getChildAt(i);
                Log.i(TAG, " nativeChild[" + i + "] " + describe(c)
                        + " class=" + c.getClass().getName()
                        + (c == adChoicesView ? " <<ADCHOICES" : ""));
                if (c instanceof ViewGroup && c.getClass().getSimpleName().contains("Frame")) {
                    ViewGroup g = (ViewGroup) c;
                    for (int j = 0; j < Math.min(g.getChildCount(), 6); j++) {
                        Log.i(TAG, "   frameChild[" + j + "] " + describe(g.getChildAt(j))
                                + " " + g.getChildAt(j).getClass().getName());
                    }
                }
            }
            if (adChoicesView != null) {
                Log.i(TAG, "adChoices " + describe(adChoicesView)
                        + " childCount=" + adChoicesView.getChildCount()
                        + " index=" + indexInParent(adChoicesView));
                if (adChoicesView.getChildCount() > 0) {
                    for (int i = 0; i < adChoicesView.getChildCount(); i++) {
                        Log.i(TAG, "  choicesChild[" + i + "] " + describe(adChoicesView.getChildAt(i)));
                    }
                }
            } else {
                Log.w(TAG, "adChoices=null");
            }
            Log.i(TAG, "======== ADCHOICES END ========");
        } catch (Throwable t) {
            Log.e(TAG, "dumpAdChoices: " + t.getMessage(), t);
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

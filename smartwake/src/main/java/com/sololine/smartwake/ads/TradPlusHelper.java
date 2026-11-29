package com.sololine.smartwake.ads;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;
import com.tradplus.ads.open.nativead.TPNativeAdRender;

/**
 * Filter: adb logcat -s SmartWake_FB
 *
 * Correct TPNativeAdRender pattern: ONLY override createAdLayoutView() and call
 * setXxxView(..., true) there. Default renderAdView() swaps ImageView→MediaView
 * and registers Facebook clickables. Do NOT setOnClickListener after show — that
 * replaces FB's registerViewForInteraction listeners.
 */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static View sLastFbRoot;
    private static View sLastCta;
    private static View sLastTitle;
    private static View sLastMediaWrap;
    private static View sLastChoices;
    private static View sLastMediaView;
    private static long sLastManualAt;
    private static volatile boolean sSdkClickFired;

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

    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        Log.i(TAG, "showAd START isReady=" + safeIsReady(nativeAd));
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
                    Log.i(TAG, ">>> CLICK callback → unlock");
                    MAIN.post(SmartWakeAdManager::notifyAdClicked);
                }
            }));

            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);
            container.setClickable(false);
            container.setFocusable(false);

            TPNativeAdRender render = createClickableRender(container.getContext());
            nativeAd.showAd(container, render, "");
            Log.i(TAG, "showAd via TPNativeAdRender OK childCount=" + container.getChildCount());

            container.post(() -> dumpFbViews(container));
            container.postDelayed(() -> dumpFbViews(container), 500);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd RENDER EXCEPTION: " + t.getMessage(), t);
            try {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
                Log.i(TAG, "showAd layout-id fallback OK");
                container.post(() -> dumpFbViews(container));
                return true;
            } catch (Throwable t2) {
                Log.e(TAG, "showAd fallback failed: " + t2.getMessage(), t2);
                return false;
            }
        }
    }

    /**
     * Official pattern: set views in createAdLayoutView only; let default renderAdView bind MediaView.
     */
    private static TPNativeAdRender createClickableRender(Context context) {
        final Context inflateCtx = context.getApplicationContext();
        return new TPNativeAdRender() {
            @Override
            public ViewGroup createAdLayoutView() {
                ViewGroup root = (ViewGroup) LayoutInflater.from(inflateCtx)
                        .inflate(R.layout.item_smart_wake_tradplus_native, null);

                ImageView mainImage = root.findViewById(R.id.tp_mopub_native_main_image);
                ImageView icon = root.findViewById(R.id.tp_native_icon_image);
                TextView title = root.findViewById(R.id.tp_native_title);
                TextView body = root.findViewById(R.id.tp_native_text);
                Button cta = root.findViewById(R.id.tp_native_cta_btn);
                FrameLayout choices = root.findViewById(R.id.tp_ad_choices_container);
                ImageView choiceImg = root.findViewById(R.id.tp_native_ad_choice);

                // true = add to clickViews → FB registerViewForInteraction
                if (mainImage != null) setImageView(mainImage, true);
                if (icon != null) setIconView(icon, true);
                if (title != null) setTitleView(title, true);
                if (body != null) setSubTitleView(body, true);
                if (cta != null) setCallToActionView(cta, true);
                if (choices != null) setAdChoicesContainer(choices, false);
                if (choiceImg != null) setAdChoiceView(choiceImg, false);

                Log.i(TAG, "createAdLayoutView clickViews=" + getClickViews().size()
                        + " hasImage=" + (mainImage != null)
                        + " hasCta=" + (cta != null));
                return root;
            }
        };
    }

    public static void logTouchHit(float rawX, float rawY, String actionName) {
        if (sLastFbRoot == null || !sLastFbRoot.isShown()) return;
        logIfHit(sLastCta, "CTA", rawX, rawY, actionName);
        logIfHit(sLastTitle, "TITLE", rawX, rawY, actionName);
        logIfHit(sLastMediaWrap, "MEDIA", rawX, rawY, actionName);
        logIfHit(sLastChoices, "ADCHOICES", rawX, rawY, actionName);
        logIfHit(sLastFbRoot, "AD_ROOT", rawX, rawY, actionName);

        // Soft fallback only when SDK onAdClicked stays silent (do not replace OnClickListener)
        if ("UP".equals(actionName) && sLastCta != null && sLastCta.isShown()) {
            Rect r = new Rect();
            if (sLastCta.getGlobalVisibleRect(r) && r.contains((int) rawX, (int) rawY)) {
                long now = System.currentTimeMillis();
                if (now - sLastManualAt > 800) {
                    sLastManualAt = now;
                    sSdkClickFired = false;
                    MAIN.postDelayed(() -> {
                        if (sSdkClickFired) {
                            Log.i(TAG, "MANUAL_FALLBACK skipped — SDK onAdClicked already fired");
                            return;
                        }
                        Log.i(TAG, "MANUAL_FALLBACK CTA→MediaView.performClick + unlock");
                        View media = sLastMediaView != null ? sLastMediaView : findMediaView(sLastMediaWrap);
                        if (media != null) {
                            boolean ok = media.performClick();
                            Log.i(TAG, "MediaView.performClick=" + ok + " " + media.getClass().getName());
                        }
                        MAIN.post(SmartWakeAdManager::notifyAdClicked);
                    }, 250);
                }
            }
        }
    }

    private static void dumpFbViews(ViewGroup container) {
        try {
            Log.i(TAG, "======== FB VIEW DUMP ========");
            dumpTree(container, 0);
            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) {
                Log.e(TAG, "DUMP: no child");
                return;
            }
            sLastFbRoot = root;
            sLastCta = root.findViewById(R.id.tp_native_cta_btn);
            sLastTitle = root.findViewById(R.id.tp_native_title);
            sLastMediaWrap = root.findViewById(R.id.tp_native_main_image);
            sLastChoices = root.findViewById(R.id.tp_ad_choices_container);
            sLastMediaView = findMediaView(sLastMediaWrap);
            Log.i(TAG, "FIND cta=" + describeView(sLastCta));
            Log.i(TAG, "FIND title=" + describeView(sLastTitle));
            Log.i(TAG, "FIND mediaWrap=" + describeView(sLastMediaWrap));
            Log.i(TAG, "FIND mediaView=" + describeView(sLastMediaView));
            Log.i(TAG, "FIND choices=" + describeView(sLastChoices));
            Log.i(TAG, "======== FB DUMP END ========");
        } catch (Throwable t) {
            Log.e(TAG, "dumpFbViews: " + t.getMessage(), t);
        }
    }

    private static View findMediaView(View mediaWrap) {
        if (mediaWrap == null) return null;
        if (mediaWrap.getClass().getName().contains("MediaView")) return mediaWrap;
        if (mediaWrap instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) mediaWrap;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c.getClass().getName().contains("MediaView")) return c;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                View nested = findMediaView(g.getChildAt(i));
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static Context resolveActivityContext(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return context.getApplicationContext();
    }

    private static void logIfHit(View v, String name, float rawX, float rawY, String actionName) {
        if (v == null || !v.isShown()) return;
        Rect r = new Rect();
        if (!v.getGlobalVisibleRect(r)) return;
        if (r.contains((int) rawX, (int) rawY)) {
            Log.i(TAG, "HIT_" + name + " " + actionName
                    + " raw=(" + (int) rawX + "," + (int) rawY + ")"
                    + " rect=" + r.toShortString()
                    + " clickable=" + v.isClickable());
        }
    }

    private static void dumpTree(View v, int depth) {
        if (v == null || depth > 6) return;
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < depth; i++) pad.append("  ");
        Log.i(TAG, pad + describeView(v));
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpTree(g.getChildAt(i), depth + 1);
        }
    }

    private static String describeView(View v) {
        if (v == null) return "null";
        Rect r = new Rect();
        boolean visible = v.getGlobalVisibleRect(r);
        String idName = "no-id";
        try {
            if (v.getId() != View.NO_ID && v.getResources() != null) {
                idName = v.getResources().getResourceEntryName(v.getId());
            }
        } catch (Exception ignored) {
        }
        ViewParent p = v.getParent();
        return v.getClass().getSimpleName()
                + " id=" + idName
                + " vis=" + v.getVisibility()
                + " clickable=" + v.isClickable()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " globalVisible=" + visible + r.toShortString()
                + " parent=" + (p != null ? p.getClass().getSimpleName() : "null");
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
                sSdkClickFired = true;
                Log.i(TAG, ">>> onAdClicked SDK FIRED source="
                        + (tpAdInfo != null ? tpAdInfo.adSourceName : "?"));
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

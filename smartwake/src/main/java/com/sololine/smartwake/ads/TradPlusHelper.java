package com.sololine.smartwake.ads;

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;

/**
 * FB/TradPlus diagnostics (no OnTouchListener probes — those break FB click registration).
 * Filter: adb logcat -s SmartWake_FB
 */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Last shown FB ad root — Activity logs taps against these hit-rects */
    private static View sLastFbRoot;
    private static View sLastCta;
    private static View sLastTitle;
    private static View sLastMediaWrap;
    private static View sLastChoices;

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

    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        Log.i(TAG, "showAd START isReady=" + safeIsReady(nativeAd)
                + " container=" + describeView(container));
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

            nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
            Log.i(TAG, "showAd 3-arg OK childCount=" + container.getChildCount());

            container.post(() -> dumpFbViews(container));
            container.postDelayed(() -> dumpFbViews(container), 500);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd EXCEPTION: " + t.getMessage(), t);
            try {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native);
                Log.i(TAG, "showAd 2-arg fallback OK");
                container.post(() -> dumpFbViews(container));
                return true;
            } catch (Throwable t2) {
                Log.e(TAG, "showAd fallback failed: " + t2.getMessage(), t2);
                return false;
            }
        }
    }

    private static void dumpFbViews(ViewGroup container) {
        try {
            Log.i(TAG, "======== FB VIEW DUMP ========");
            Log.i(TAG, "container " + describeView(container));
            dumpTree(container, 0);

            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) {
                Log.e(TAG, "DUMP: no child after showAd");
                clearHitTargets();
                return;
            }

            sLastFbRoot = root;
            sLastCta = root.findViewById(R.id.tp_native_cta_btn);
            sLastTitle = root.findViewById(R.id.tp_native_title);
            sLastMediaWrap = root.findViewById(R.id.tp_native_main_image);
            sLastChoices = root.findViewById(R.id.tp_ad_choices_container);

            Log.i(TAG, "FIND cta=" + describeView(sLastCta));
            Log.i(TAG, "FIND title=" + describeView(sLastTitle));
            Log.i(TAG, "FIND mediaWrap=" + describeView(sLastMediaWrap));
            Log.i(TAG, "FIND choices=" + describeView(sLastChoices));
            Log.i(TAG, "FIND body=" + describeView(root.findViewById(R.id.tp_native_text)));
            Log.i(TAG, "FIND icon=" + describeView(root.findViewById(R.id.tp_native_icon_image)));
            Log.i(TAG, "FIND mediaImg=" + describeView(root.findViewById(R.id.tp_mopub_native_main_image)));
            Log.i(TAG, "FIND choiceImg=" + describeView(root.findViewById(R.id.tp_native_ad_choice)));

            if (sLastMediaWrap instanceof ViewGroup) {
                ViewGroup mw = (ViewGroup) sLastMediaWrap;
                Log.i(TAG, "mediaWrap childCount=" + mw.getChildCount());
                for (int i = 0; i < mw.getChildCount(); i++) {
                    Log.i(TAG, "  mediaWrap[" + i + "]=" + describeView(mw.getChildAt(i)));
                }
            }
            Log.i(TAG, "======== FB DUMP END — tap CTA/title/media; watch HIT_* lines ========");
        } catch (Throwable t) {
            Log.e(TAG, "dumpFbViews error: " + t.getMessage(), t);
        }
    }

    /** Called from Activity.dispatchTouchEvent — does not steal clicks */
    public static void logTouchHit(float rawX, float rawY, String actionName) {
        if (sLastFbRoot == null || !sLastFbRoot.isShown()) return;
        logIfHit(sLastCta, "CTA", rawX, rawY, actionName);
        logIfHit(sLastTitle, "TITLE", rawX, rawY, actionName);
        logIfHit(sLastMediaWrap, "MEDIA", rawX, rawY, actionName);
        logIfHit(sLastChoices, "ADCHOICES", rawX, rawY, actionName);
        logIfHit(sLastFbRoot, "AD_ROOT", rawX, rawY, actionName);
    }

    private static void logIfHit(View v, String name, float rawX, float rawY, String actionName) {
        if (v == null || !v.isShown()) return;
        Rect r = new Rect();
        if (!v.getGlobalVisibleRect(r)) return;
        if (r.contains((int) rawX, (int) rawY)) {
            Log.i(TAG, "HIT_" + name + " " + actionName
                    + " raw=(" + (int) rawX + "," + (int) rawY + ")"
                    + " rect=" + r.toShortString()
                    + " clickable=" + v.isClickable()
                    + " class=" + v.getClass().getSimpleName());
        }
    }

    private static void clearHitTargets() {
        sLastFbRoot = null;
        sLastCta = null;
        sLastTitle = null;
        sLastMediaWrap = null;
        sLastChoices = null;
    }

    private static void dumpTree(View v, int depth) {
        if (v == null || depth > 8) return;
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < depth; i++) pad.append("  ");
        Log.i(TAG, pad + describeView(v));
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpTree(g.getChildAt(i), depth + 1);
            }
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
                + " shown=" + v.isShown()
                + " clickable=" + v.isClickable()
                + " enabled=" + v.isEnabled()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " alpha=" + v.getAlpha()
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
                Log.i(TAG, ">>> onAdClicked SDK FIRED source="
                        + (tpAdInfo != null ? tpAdInfo.adSourceName : "?"));
                MAIN.post(SmartWakeAdManager::notifyAdClicked);
                if (callback != null) callback.onAdClicked();
            }

            @Override
            public void onAdImpression(TPAdInfo tpAdInfo) {
                Log.i(TAG, "onAdImpression source="
                        + (tpAdInfo != null ? tpAdInfo.adSourceName : "?"));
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

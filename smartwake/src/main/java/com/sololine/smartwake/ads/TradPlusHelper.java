package com.sololine.smartwake.ads;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.adapter.nativead.TPNativeAdView;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;
import com.tradplus.ads.open.nativead.TPNativeAdRender;

/**
 * Filter: adb logcat -s SmartWake_FB
 *
 * FacebookNativeAd.registerClickView() ONLY calls registerViewForInteraction when
 * findViewWithTag("tp_icon") returns an ImageView in the live tree. If TradPlus
 * replaces the icon view during render, the tag is left on a DETACHED view →
 * clicks never register → CTA unlocks via fallback but Play Store never opens.
 */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final String TAG_ICON = "tp_icon";
    private static final String TAG_ADCHOICES = "tp_adchoices";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Keep Activity alive so FB can start Play Store / browser before unlock. */
    private static final long UNLOCK_AFTER_CLICK_MS = 900;

    private static View sLastFbRoot;
    private static View sLastCta;
    private static View sLastTitle;
    private static View sLastMediaWrap;
    private static View sLastChoices;
    private static View sLastMediaView;
    private static long sLastManualAt;
    private static volatile boolean sSdkClickFired;
    private static volatile boolean sUnlockScheduled;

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
            sSdkClickFired = false;
            sUnlockScheduled = false;

            nativeAd.setAdListener(createListener(nativeAd, new TradPlusCallback() {
                @Override public void onSuccess(TPNative tpNative) { }
                @Override public void onFailure(String reason) { }
                @Override
                public void onAdClicked() {
                    Log.i(TAG, ">>> CLICK callback → delayed unlock");
                    scheduleUnlockAfterClick("listener");
                }
            }));

            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);
            container.setClickable(false);
            container.setFocusable(false);

            // MUST use Activity context so FB startActivity for click destination works
            Context inflateCtx = resolveActivityContext(container.getContext());
            if (!(inflateCtx instanceof Activity)) {
                inflateCtx = resolveActivityContext(context);
            }
            Log.i(TAG, "show inflateCtx=" + inflateCtx.getClass().getSimpleName());

            TPNativeAdRender render = createClickableRender(inflateCtx);
            nativeAd.showAd(container, render, "");
            Log.i(TAG, "showAd via TPNativeAdRender OK childCount=" + container.getChildCount());

            container.post(() -> {
                dumpFbViews(container);
                verifyFbClickRegistration(container);
            });
            container.postDelayed(() -> dumpFbViews(container), 500);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd RENDER EXCEPTION: " + t.getMessage(), t);
            try {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
                Log.i(TAG, "showAd layout-id fallback OK");
                container.post(() -> {
                    dumpFbViews(container);
                    verifyFbClickRegistration(container);
                });
                return true;
            } catch (Throwable t2) {
                Log.e(TAG, "showAd fallback failed: " + t2.getMessage(), t2);
                return false;
            }
        }
    }

    /**
     * createAdLayoutView sets assets; renderAdView tags LIVE tree after MediaView/icon swap
     * so Facebook findViewWithTag("tp_icon") succeeds and registerViewForInteraction runs.
     */
    private static TPNativeAdRender createClickableRender(Context inflateCtx) {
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

                if (icon != null) icon.setTag(TAG_ICON);
                if (choices != null) choices.setTag(TAG_ADCHOICES);

                if (mainImage != null) setImageView(mainImage, true);
                if (icon != null) setIconView(icon, true);
                if (title != null) setTitleView(title, true);
                if (body != null) setSubTitleView(body, true);
                if (cta != null) setCallToActionView(cta, true);
                if (choices != null) setAdChoicesContainer(choices, false);
                if (choiceImg != null) setAdChoiceView(choiceImg, false);

                Log.i(TAG, "createAdLayoutView clickViews=" + getClickViews().size()
                        + " iconTag=" + (icon != null ? icon.getTag() : null));
                return root;
            }

            @Override
            public ViewGroup renderAdView(TPNativeAdView tpNativeAdView) {
                ViewGroup root = super.renderAdView(tpNativeAdView);
                // Re-tag LIVE hierarchy after SDK may have replaced icon/MediaView
                tagFbClickViews(root);
                Log.i(TAG, "renderAdView live tp_icon="
                        + (root.findViewWithTag(TAG_ICON) != null)
                        + " media=" + (tpNativeAdView != null && tpNativeAdView.getMediaView() != null)
                        + " clickViews=" + getClickViews().size());
                return root;
            }
        };
    }

    private static void tagFbClickViews(View root) {
        if (root == null) return;
        View icon = root.findViewById(R.id.tp_native_icon_image);
        if (icon != null) {
            icon.setTag(TAG_ICON);
        } else if (root instanceof ViewGroup) {
            // Fallback: first ImageView under body row
            View body = root.findViewById(R.id.tp_native_body_row);
            if (body instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) body;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c instanceof ImageView) {
                        c.setTag(TAG_ICON);
                        break;
                    }
                }
            }
        }
        View choices = root.findViewById(R.id.tp_ad_choices_container);
        if (choices != null) choices.setTag(TAG_ADCHOICES);
    }

    private static void verifyFbClickRegistration(ViewGroup container) {
        try {
            View tagged = container.findViewWithTag(TAG_ICON);
            Log.i(TAG, "VERIFY tp_icon in tree=" + (tagged != null)
                    + " " + describeView(tagged)
                    + " media=" + describeView(sLastMediaView));
        } catch (Throwable t) {
            Log.e(TAG, "verifyFbClickRegistration: " + t.getMessage(), t);
        }
    }

    public static void logTouchHit(float rawX, float rawY, String actionName) {
        if (sLastFbRoot == null || !sLastFbRoot.isShown()) return;
        logIfHit(sLastCta, "CTA", rawX, rawY, actionName);
        logIfHit(sLastTitle, "TITLE", rawX, rawY, actionName);
        logIfHit(sLastMediaWrap, "MEDIA", rawX, rawY, actionName);
        logIfHit(sLastChoices, "ADCHOICES", rawX, rawY, actionName);
        logIfHit(sLastFbRoot, "AD_ROOT", rawX, rawY, actionName);

        if (!"UP".equals(actionName)) return;

        boolean hitClickableAsset =
                hit(sLastCta, rawX, rawY)
                        || hit(sLastTitle, rawX, rawY)
                        || hit(sLastMediaWrap, rawX, rawY)
                        || hit(findIcon(), rawX, rawY);
        if (!hitClickableAsset) return;

        long now = System.currentTimeMillis();
        if (now - sLastManualAt < 800) return;
        sLastManualAt = now;

        // Give FB SDK a moment to fire onAdClicked from the real touch
        MAIN.postDelayed(() -> {
            if (sSdkClickFired) {
                Log.i(TAG, "SDK click OK — unlock already scheduled");
                return;
            }
            Log.i(TAG, "MANUAL_FALLBACK → synthetic MediaView click then delayed unlock");
            fireSyntheticMediaClick();
            scheduleUnlockAfterClick("manual");
        }, 280);
    }

    private static View findIcon() {
        if (sLastFbRoot == null) return null;
        return sLastFbRoot.findViewById(R.id.tp_native_icon_image);
    }

    private static boolean hit(View v, float rawX, float rawY) {
        if (v == null || !v.isShown()) return false;
        Rect r = new Rect();
        return v.getGlobalVisibleRect(r) && r.contains((int) rawX, (int) rawY);
    }

    /**
     * FB often ignores View.performClick(); needs a real DOWN/UP on MediaView
     * that was passed to registerViewForInteraction.
     */
    private static void fireSyntheticMediaClick() {
        try {
            View media = sLastMediaView != null ? sLastMediaView : findMediaView(sLastMediaWrap);
            if (media == null) {
                Log.w(TAG, "No MediaView for synthetic click");
                return;
            }
            int w = Math.max(media.getWidth(), 1);
            int h = Math.max(media.getHeight(), 1);
            float x = w / 2f;
            float y = h / 2f;
            long t = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0);
            boolean d = media.dispatchTouchEvent(down);
            boolean u = media.dispatchTouchEvent(up);
            down.recycle();
            up.recycle();
            Log.i(TAG, "synthetic MediaView touch down=" + d + " up=" + u
                    + " " + media.getClass().getName());
        } catch (Throwable t) {
            Log.e(TAG, "fireSyntheticMediaClick: " + t.getMessage(), t);
        }
    }

    private static void scheduleUnlockAfterClick(String reason) {
        if (sUnlockScheduled) return;
        sUnlockScheduled = true;
        Log.i(TAG, "schedule unlock in " + UNLOCK_AFTER_CLICK_MS + "ms reason=" + reason);
        MAIN.postDelayed(() -> {
            Log.i(TAG, "delayed unlock fire reason=" + reason + " sdkClick=" + sSdkClickFired);
            SmartWakeAdManager.notifyAdClicked();
        }, UNLOCK_AFTER_CLICK_MS);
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
            tagFbClickViews(root);
            Log.i(TAG, "FIND cta=" + describeView(sLastCta));
            Log.i(TAG, "FIND title=" + describeView(sLastTitle));
            Log.i(TAG, "FIND mediaWrap=" + describeView(sLastMediaWrap));
            Log.i(TAG, "FIND mediaView=" + describeView(sLastMediaView));
            Log.i(TAG, "FIND choices=" + describeView(sLastChoices));
            Log.i(TAG, "FIND tp_icon tag=" + describeView(root.findViewWithTag(TAG_ICON)));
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
        return context != null ? context.getApplicationContext() : null;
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
                + " tag=" + v.getTag()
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
                scheduleUnlockAfterClick("sdk");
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

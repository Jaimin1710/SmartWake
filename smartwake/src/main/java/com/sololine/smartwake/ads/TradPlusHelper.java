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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.sololine.smartwake.R;
import com.tradplus.ads.base.adapter.nativead.TPNativeAdView;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.mgr.nativead.TPCustomNativeAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;
import com.tradplus.ads.open.nativead.TPNativeAdRender;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Filter: adb logcat -s SmartWake_FB
 *
 * Force-binds Facebook NativeAd.registerViewForInteraction via reflection after show.
 * Unlock ONLY on real SDK onAdClicked (same as AdMob) — never fake unlock.
 */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final String TAG_ICON = "tp_icon";
    private static final String TAG_ADCHOICES = "tp_adchoices";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long UNLOCK_AFTER_CLICK_MS = 700;

    private static View sLastFbRoot;
    private static View sLastCta;
    private static View sLastTitle;
    private static View sLastMediaWrap;
    private static View sLastChoices;
    private static View sLastMediaView;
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
            nativeAd.setAdListener(createTpListener(nativeAd, callback));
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
            sUnlockScheduled = false;

            nativeAd.setAdListener(createTpListener(nativeAd, new TradPlusCallback() {
                @Override public void onSuccess(TPNative tpNative) { }
                @Override public void onFailure(String reason) { }
                @Override
                public void onAdClicked() {
                    Log.i(TAG, ">>> TP onAdClicked → delayed unlock");
                    scheduleUnlockAfterClick("tradplus");
                }
            }));

            container.removeAllViews();
            container.setVisibility(ViewGroup.VISIBLE);
            container.setClickable(false);
            container.setFocusable(false);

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
                forceFacebookClickBind(container, nativeAd);
            });
            container.postDelayed(() -> forceFacebookClickBind(container, nativeAd), 400);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "showAd RENDER EXCEPTION: " + t.getMessage(), t);
            try {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
                Log.i(TAG, "showAd layout-id fallback OK");
                container.post(() -> forceFacebookClickBind(container, nativeAd));
                return true;
            } catch (Throwable t2) {
                Log.e(TAG, "showAd fallback failed: " + t2.getMessage(), t2);
                return false;
            }
        }
    }

    /**
     * Direct Facebook SDK bind via reflection (audience-network is runtime-only for this module).
     */
    private static void forceFacebookClickBind(ViewGroup container, TPNative tpNative) {
        try {
            Object fbNative = extractFacebookNativeAd(tpNative);
            if (fbNative == null) {
                Log.e(TAG, "FORCE_BIND FAIL: Facebook NativeAd null");
                return;
            }

            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) {
                Log.e(TAG, "FORCE_BIND FAIL: no ad root");
                return;
            }

            View interactRoot = root;
            if (!root.getClass().getName().contains("NativeAdLayout") && root instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) root;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c.getClass().getName().contains("NativeAdLayout")) {
                        interactRoot = c;
                        break;
                    }
                }
            }

            View mediaView = findViewByClassName(root, "com.facebook.ads.MediaView");
            ImageView icon = null;
            View iconV = root.findViewWithTag(TAG_ICON);
            if (iconV instanceof ImageView) {
                icon = (ImageView) iconV;
            } else {
                View byId = root.findViewById(R.id.tp_native_icon_image);
                if (byId instanceof ImageView) icon = (ImageView) byId;
            }

            TextView cta = root.findViewById(R.id.tp_native_cta_btn);
            TextView title = root.findViewById(R.id.tp_native_title);
            TextView body = root.findViewById(R.id.tp_native_text);

            if (mediaView == null || icon == null) {
                Log.e(TAG, "FORCE_BIND FAIL media=" + (mediaView != null)
                        + " icon=" + (icon != null));
                return;
            }

            List<View> clickViews = new ArrayList<>();
            if (cta != null) {
                cta.setClickable(true);
                clickViews.add(cta);
            }
            if (title != null) clickViews.add(title);
            if (body != null) clickViews.add(body);
            clickViews.add(icon);
            clickViews.add(mediaView);

            Class<?> nativeAdClass = fbNative.getClass();
            // unregisterView()
            try {
                nativeAdClass.getMethod("unregisterView").invoke(fbNative);
            } catch (Throwable ignored) {
            }

            // registerViewForInteraction(View, MediaView, ImageView, List)
            Method register = null;
            for (Method m : nativeAdClass.getMethods()) {
                if (!"registerViewForInteraction".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 4
                        && View.class.isAssignableFrom(p[0])
                        && p[1].getName().contains("MediaView")
                        && ImageView.class.isAssignableFrom(p[2])
                        && List.class.isAssignableFrom(p[3])) {
                    register = m;
                    break;
                }
            }
            if (register == null) {
                Log.e(TAG, "FORCE_BIND FAIL: no matching registerViewForInteraction");
                return;
            }
            register.invoke(fbNative, interactRoot, mediaView, icon, clickViews);

            // setAdListener for click callback
            attachFacebookClickListener(fbNative);

            sLastFbRoot = root;
            sLastCta = cta;
            sLastTitle = title;
            sLastMediaWrap = root.findViewById(R.id.tp_native_main_image);
            sLastMediaView = mediaView;
            sLastChoices = root.findViewById(R.id.tp_ad_choices_container);

            Log.i(TAG, "FORCE_BIND OK root=" + interactRoot.getClass().getSimpleName()
                    + " media=" + mediaView.getClass().getName()
                    + " clickViews=" + clickViews.size()
                    + " cta=" + (cta != null));
        } catch (Throwable t) {
            Log.e(TAG, "FORCE_BIND EXCEPTION: " + t.getMessage(), t);
        }
    }

    private static void attachFacebookClickListener(Object fbNative) {
        try {
            Class<?> listenerClass = Class.forName("com.facebook.ads.NativeAdListener");
            Object listener = Proxy.newProxyInstance(
                    listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("onAdClicked".equals(name)) {
                            Log.i(TAG, ">>> FB NativeAd.onAdClicked → REAL CLICK");
                            scheduleUnlockAfterClick("facebook_sdk");
                        } else if ("onLoggingImpression".equals(name)) {
                            Log.i(TAG, "FB onLoggingImpression");
                        } else if ("onError".equals(name)) {
                            Log.e(TAG, "FB NativeAdListener onError");
                        }
                        return null;
                    });
            // Prefer setAdListener(NativeAdListener) on NativeAd / NativeAdBase
            Method setListener = null;
            for (Method m : fbNative.getClass().getMethods()) {
                if ("setAdListener".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    setListener = m;
                    break;
                }
            }
            if (setListener != null) {
                setListener.invoke(fbNative, listener);
                Log.i(TAG, "FB setAdListener attached");
            }
        } catch (Throwable t) {
            Log.w(TAG, "attachFacebookClickListener: " + t.getMessage());
        }
    }

    private static Object extractFacebookNativeAd(TPNative tpNative) {
        if (tpNative == null) return null;
        try {
            TPCustomNativeAd custom = tpNative.getNativeAd();
            if (custom == null) {
                Log.w(TAG, "extract: getNativeAd() null — ad may not be shown yet");
                return null;
            }
            Object net = custom.getCustomNetworkObj();
            if (net != null && net.getClass().getName().equals("com.facebook.ads.NativeAd")) {
                Log.i(TAG, "extract via getCustomNetworkObj");
                return net;
            }
            TPBaseAd base = custom.getNativeAd();
            if (base != null) {
                Object obj = base.getNetworkObj();
                if (obj != null && obj.getClass().getName().equals("com.facebook.ads.NativeAd")) {
                    Log.i(TAG, "extract via TPBaseAd.getNetworkObj");
                    return obj;
                }
                // MediaView itself is sometimes returned for render-type ads
                Log.w(TAG, "extract networkObj class="
                        + (obj != null ? obj.getClass().getName() : "null"));
            }
        } catch (Throwable t) {
            Log.e(TAG, "extractFacebookNativeAd: " + t.getMessage(), t);
        }
        return null;
    }

    private static View findViewByClassName(View root, String className) {
        if (root == null) return null;
        if (className.equals(root.getClass().getName())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findViewByClassName(g.getChildAt(i), className);
                if (found != null) return found;
            }
        }
        return null;
    }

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
                TextView cta = root.findViewById(R.id.tp_native_cta_btn);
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

                Log.i(TAG, "createAdLayoutView clickViews=" + getClickViews().size());
                return root;
            }

            @Override
            public ViewGroup renderAdView(TPNativeAdView tpNativeAdView) {
                ViewGroup root = super.renderAdView(tpNativeAdView);
                View icon = root.findViewById(R.id.tp_native_icon_image);
                if (icon != null) icon.setTag(TAG_ICON);
                View choices = root.findViewById(R.id.tp_ad_choices_container);
                if (choices != null) choices.setTag(TAG_ADCHOICES);
                return root;
            }
        };
    }

    /** Diagnostic only — never unlocks. */
    public static void logTouchHit(float rawX, float rawY, String actionName) {
        if (sLastFbRoot == null || !sLastFbRoot.isShown()) return;
        logIfHit(sLastCta, "CTA", rawX, rawY, actionName);
        logIfHit(sLastTitle, "TITLE", rawX, rawY, actionName);
        logIfHit(sLastMediaWrap, "MEDIA", rawX, rawY, actionName);
        logIfHit(sLastChoices, "ADCHOICES", rawX, rawY, actionName);
        logIfHit(sLastFbRoot, "AD_ROOT", rawX, rawY, actionName);
    }

    private static void scheduleUnlockAfterClick(String reason) {
        if (sUnlockScheduled) return;
        sUnlockScheduled = true;
        Log.i(TAG, "schedule unlock in " + UNLOCK_AFTER_CLICK_MS + "ms reason=" + reason);
        MAIN.postDelayed(() -> {
            Log.i(TAG, "delayed unlock fire reason=" + reason);
            SmartWakeAdManager.notifyAdClicked();
        }, UNLOCK_AFTER_CLICK_MS);
    }

    private static void dumpFbViews(ViewGroup container) {
        try {
            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) return;
            sLastFbRoot = root;
            sLastCta = root.findViewById(R.id.tp_native_cta_btn);
            sLastTitle = root.findViewById(R.id.tp_native_title);
            sLastMediaWrap = root.findViewById(R.id.tp_native_main_image);
            sLastChoices = root.findViewById(R.id.tp_ad_choices_container);
            sLastMediaView = findViewByClassName(root, "com.facebook.ads.MediaView");
            Log.i(TAG, "DUMP cta=" + describeView(sLastCta)
                    + " media=" + describeView(sLastMediaView)
                    + " icon=" + describeView(root.findViewWithTag(TAG_ICON)));
        } catch (Throwable t) {
            Log.e(TAG, "dumpFbViews: " + t.getMessage(), t);
        }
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
                    + " clickable=" + v.isClickable());
        }
    }

    private static String describeView(View v) {
        if (v == null) return "null";
        Rect r = new Rect();
        boolean visible = v.getGlobalVisibleRect(r);
        return v.getClass().getSimpleName()
                + " tag=" + v.getTag()
                + " clickable=" + v.isClickable()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " vis=" + visible + r.toShortString();
    }

    private static NativeAdListener createTpListener(TPNative nativeAd, TradPlusCallback callback) {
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
                scheduleUnlockAfterClick("tradplus_sdk");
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

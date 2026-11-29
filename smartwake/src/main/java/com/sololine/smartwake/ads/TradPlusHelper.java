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
import android.view.ViewTreeObserver;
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

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Filter: adb logcat -s SmartWake_FB
 *
 * After show, TPNative.getNativeAd() is often null (ad consumed). We keep TPBaseAd
 * from onAdLoaded and force Facebook registerViewForInteraction / registerClickView.
 * Unlock ONLY on real SDK click.
 */
public class TradPlusHelper {

    public static final String TAG = "SmartWake_FB";
    private static final String TAG_ICON = "tp_icon";
    private static final String TAG_ADCHOICES = "tp_adchoices";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long UNLOCK_AFTER_CLICK_MS = 700;

    /** Kept from onAdLoaded — getNativeAd() is null after show. */
    private static final WeakHashMap<TPNative, TPBaseAd> sBaseAds = new WeakHashMap<>();
    private static final WeakHashMap<TPNative, Object> sFbNatives = new WeakHashMap<>();

    private static View sLastFbRoot;
    private static View sLastCta;
    private static View sLastTitle;
    private static View sLastMediaWrap;
    private static View sLastChoices;
    private static View sLastMediaView;
    private static volatile boolean sUnlockScheduled;
    private static TPNative sLastShownTp;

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
        Log.i(TAG, "showAd START isReady=" + safeIsReady(nativeAd)
                + " hasBaseAd=" + (sBaseAds.get(nativeAd) != null)
                + " hasFbNative=" + (sFbNatives.get(nativeAd) != null));
        if (container == null || nativeAd == null) {
            Log.e(TAG, "showAd ABORT null");
            return false;
        }
        try {
            sUnlockScheduled = false;
            sLastShownTp = nativeAd;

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

            // Bind once after layout has real sizes (OnGlobalLayoutListener guarantees w > 0 && h > 0)
            container.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (container.getWidth() > 0 && container.getHeight() > 0) {
                        try {
                            container.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        } catch (Throwable ignored) {
                        }
                        Log.i(TAG, "onGlobalLayout FIRED w=" + container.getWidth() + " h=" + container.getHeight());
                        dumpFbViews(container);
                        forceFacebookClickBind(container, nativeAd);
                    }
                }
            });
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

    private static void forceFacebookClickBind(ViewGroup container, TPNative tpNative) {
        try {
            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) {
                Log.e(TAG, "FORCE_BIND FAIL: no ad root");
                return;
            }

            // Ensure FB-required tags on LIVE tree
            View iconV = root.findViewById(R.id.tp_native_icon_image);
            if (iconV != null) iconV.setTag(TAG_ICON);
            View choices = root.findViewById(R.id.tp_ad_choices_container);
            if (choices != null) choices.setTag(TAG_ADCHOICES);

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
            ImageView icon = (iconV instanceof ImageView) ? (ImageView) iconV : null;
            TextView cta = root.findViewById(R.id.tp_native_cta_btn);
            TextView title = root.findViewById(R.id.tp_native_title);
            TextView body = root.findViewById(R.id.tp_native_text);

            ArrayList<View> clickViews = new ArrayList<>();
            if (cta != null) {
                cta.setClickable(true);
                clickViews.add(cta);
            }
            if (title != null) clickViews.add(title);
            if (body != null) clickViews.add(body);
            if (icon != null) clickViews.add(icon);
            if (mediaView != null) clickViews.add(mediaView);

            TPBaseAd baseAd = sBaseAds.get(tpNative);
            Object fbNative = sFbNatives.get(tpNative);
            if (fbNative == null && baseAd != null) {
                try {
                    Object obj = baseAd.getNetworkObj();
                    if (obj != null && "com.facebook.ads.NativeAd".equals(obj.getClass().getName())) {
                        fbNative = obj;
                        sFbNatives.put(tpNative, fbNative);
                    }
                    Log.i(TAG, "FORCE_BIND baseAd networkObj="
                            + (obj != null ? obj.getClass().getName() : "null"));
                } catch (Throwable t) {
                    Log.w(TAG, "getNetworkObj: " + t.getMessage());
                }
            }

            // CRITICAL: TradPlus registerClickView uses STALE MediaView from load-time
            // TPNativeAdView — must register LIVE tree MediaView or clicks never fire.
            if (baseAd != null && mediaView != null) {
                patchTpNativeAdViewMedia(baseAd, mediaView);
            }

            boolean bound = false;

            // Prefer direct FB SDK bind with LIVE MediaView (the one on screen)
            if (fbNative != null && mediaView != null) {
                bound = invokeFbRegisterViewForInteraction(
                        fbNative, interactRoot, mediaView, icon, clickViews);
            }

            // Fallback: TradPlus helper after patching live MediaView into TPNativeAdView
            if (!bound && baseAd != null) {
                bound = invokeRegisterClickView(baseAd, (ViewGroup) interactRoot, clickViews);
            }

            if (fbNative != null) {
                attachFacebookClickListener(fbNative);
            }

            sLastFbRoot = root;
            sLastCta = cta;
            sLastTitle = title;
            sLastMediaWrap = root.findViewById(R.id.tp_native_main_image);
            sLastMediaView = mediaView;
            sLastChoices = choices;

            if (bound) {
                Log.i(TAG, "FORCE_BIND OK root=" + interactRoot.getClass().getSimpleName()
                        + " clicks=" + clickViews.size()
                        + " hasFbNative=" + (fbNative != null)
                        + " hasBaseAd=" + (baseAd != null));
            } else {
                Log.e(TAG, "FORCE_BIND FAIL bound=false media=" + (mediaView != null)
                        + " icon=" + (icon != null)
                        + " baseAd=" + (baseAd != null)
                        + " fbNative=" + (fbNative != null)
                        + " baseAdClass=" + (baseAd != null ? baseAd.getClass().getName() : "null"));
            }
        } catch (Throwable t) {
            Log.e(TAG, "FORCE_BIND EXCEPTION: " + t.getMessage(), t);
        }
    }

    /** Point FacebookNativeAd's TPNativeAdView at the on-screen MediaView. */
    private static void patchTpNativeAdViewMedia(TPBaseAd baseAd, View liveMedia) {
        try {
            Method getTpView = baseAd.getClass().getMethod("getTPNativeView");
            Object tpView = getTpView.invoke(baseAd);
            if (!(tpView instanceof TPNativeAdView)) return;
            Class<?> c = tpView.getClass();
            while (c != null) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object cur = f.get(tpView);
                        if (cur != null && cur.getClass().getName().contains("MediaView")) {
                            f.set(tpView, liveMedia);
                            Log.i(TAG, "patched TPNativeAdView." + f.getName() + " → live MediaView");
                            return;
                        }
                        // Also set null media fields that are typed as View
                        if (cur == null && View.class.isAssignableFrom(f.getType())
                                && f.getName().toLowerCase().contains("media")) {
                            f.set(tpView, liveMedia);
                            Log.i(TAG, "patched TPNativeAdView." + f.getName() + " (was null)");
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
            }
            // Last resort: try common setter
            try {
                Method set = tpView.getClass().getMethod("setMediaView", View.class);
                set.invoke(tpView, liveMedia);
                Log.i(TAG, "patched via setMediaView");
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "patchTpNativeAdViewMedia: " + t.getMessage());
        }
    }

    private static boolean invokeRegisterClickView(TPBaseAd baseAd, ViewGroup root, ArrayList<View> clicks) {
        try {
            Method m = null;
            for (Method method : baseAd.getClass().getMethods()) {
                if (!"registerClickView".equals(method.getName())) continue;
                Class<?>[] p = method.getParameterTypes();
                if (p.length == 2 && ViewGroup.class.isAssignableFrom(p[0])
                        && List.class.isAssignableFrom(p[1])) {
                    m = method;
                    break;
                }
            }
            if (m == null) {
                Log.w(TAG, "registerClickView method not found on " + baseAd.getClass().getName());
                return false;
            }
            m.invoke(baseAd, root, clicks);
            Log.i(TAG, "FORCE_BIND via registerClickView OK on " + root.getClass().getSimpleName());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "registerClickView invoke: " + t.getMessage(), t);
            return false;
        }
    }

    private static boolean invokeFbRegisterViewForInteraction(
            Object fbNative, View root, View mediaView, ImageView icon, List<View> clicks) {
        try {
            try {
                fbNative.getClass().getMethod("unregisterView").invoke(fbNative);
            } catch (Throwable ignored) {
            }

            Method register = null;
            Object[] argsToPass = null;

            // 1. Try 4-parameter overload: (View, MediaView, ImageView/View, List)
            if (icon != null) {
                for (Method m : fbNative.getClass().getMethods()) {
                    if (!"registerViewForInteraction".equals(m.getName())) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 4
                            && View.class.isAssignableFrom(p[0])
                            && p[1].getName().contains("MediaView")
                            && View.class.isAssignableFrom(p[2])
                            && List.class.isAssignableFrom(p[3])) {
                        register = m;
                        argsToPass = new Object[]{root, mediaView, icon, clicks};
                        break;
                    }
                }
            }

            // 2. Try 3-parameter overload: (View, MediaView, List) -> RECOMMENDED BY FACEBOOK SDK
            if (register == null) {
                for (Method m : fbNative.getClass().getMethods()) {
                    if (!"registerViewForInteraction".equals(m.getName())) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 3
                            && View.class.isAssignableFrom(p[0])
                            && p[1].getName().contains("MediaView")
                            && List.class.isAssignableFrom(p[2])) {
                        register = m;
                        argsToPass = new Object[]{root, mediaView, clicks};
                        break;
                    }
                }
            }

            // 3. Fallback 2-parameter overload: (View, MediaView)
            if (register == null) {
                for (Method m : fbNative.getClass().getMethods()) {
                    if (!"registerViewForInteraction".equals(m.getName())) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 2
                            && View.class.isAssignableFrom(p[0])
                            && p[1].getName().contains("MediaView")) {
                        register = m;
                        argsToPass = new Object[]{root, mediaView};
                        break;
                    }
                }
            }

            if (register == null) {
                Log.e(TAG, "registerViewForInteraction method signature not found on " + fbNative.getClass().getName());
                return false;
            }

            register.invoke(fbNative, argsToPass);
            Log.i(TAG, "FORCE_BIND via registerViewForInteraction OK (method=" + register.getName() + " args=" + argsToPass.length + ")");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "registerViewForInteraction invoke: " + t.getMessage(), t);
            return false;
        }
    }

    private static void attachFacebookClickListener(Object fbNative) {
        try {
            Class<?> listenerClass = Class.forName("com.facebook.ads.NativeAdListener");
            Object listener = Proxy.newProxyInstance(
                    listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onAdClicked".equals(method.getName())) {
                            Log.i(TAG, ">>> FB NativeAd.onAdClicked → REAL CLICK");
                            scheduleUnlockAfterClick("facebook_sdk");
                        } else if ("onLoggingImpression".equals(method.getName())) {
                            Log.i(TAG, "FB onLoggingImpression");
                        } else if ("onError".equals(method.getName())) {
                            Log.e(TAG, "FB NativeAdListener onError args="
                                    + (args != null && args.length > 1 ? String.valueOf(args[1]) : "?"));
                        }
                        return null;
                    });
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

    private static void rememberLoadedAd(TPNative tpNative, TPBaseAd tpBaseAd) {
        if (tpNative == null || tpBaseAd == null) return;
        sBaseAds.put(tpNative, tpBaseAd);
        try {
            Object net = tpBaseAd.getNetworkObj();
            Log.i(TAG, "rememberLoadedAd base=" + tpBaseAd.getClass().getName()
                    + " networkObj=" + (net != null ? net.getClass().getName() : "null"));
            // getNetworkObj() often returns MediaView/View FIRST — pull mFacebookNative field
            Object fb = extractMFacebookNativeField(tpBaseAd);
            if (fb == null && net != null
                    && "com.facebook.ads.NativeAd".equals(net.getClass().getName())) {
                fb = net;
            }
            if (fb != null) {
                sFbNatives.put(tpNative, fb);
                Log.i(TAG, "rememberLoadedAd fbNative STORED " + fb.getClass().getName());
            } else {
                Log.w(TAG, "rememberLoadedAd fbNative NOT found on " + tpBaseAd.getClass().getName());
            }
            try {
                Method getTpView = tpBaseAd.getClass().getMethod("getTPNativeView");
                Object tpView = getTpView.invoke(tpBaseAd);
                if (tpView instanceof TPNativeAdView) {
                    View media = ((TPNativeAdView) tpView).getMediaView();
                    Log.i(TAG, "rememberLoadedAd mediaView="
                            + (media != null ? media.getClass().getName() : "null"));
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "rememberLoadedAd: " + t.getMessage());
        }
    }

    /** FacebookNativeAd.getNetworkObj() prefers View; field holds real NativeAd. */
    private static Object extractMFacebookNativeField(Object baseAd) {
        Class<?> c = baseAd.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField("mFacebookNative");
                f.setAccessible(true);
                Object v = f.get(baseAd);
                if (v != null && "com.facebook.ads.NativeAd".equals(v.getClass().getName())) {
                    return v;
                }
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                Log.w(TAG, "extractMFacebookNativeField: " + t.getMessage());
            }
            c = c.getSuperclass();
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
                Log.i(TAG, "onAdLoaded source=" + source + " ready=" + safeIsReady(nativeAd)
                        + " baseAd=" + (tpBaseAd != null ? tpBaseAd.getClass().getName() : "null"));
                rememberLoadedAd(nativeAd, tpBaseAd);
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

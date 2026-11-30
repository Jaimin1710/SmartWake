package com.sololine.smartwake.ads;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.sololine.smartwake.R;
import com.sololine.smartwake.analytics.SmartWakeAnalytics;
import com.tradplus.ads.base.adapter.nativead.TPNativeAdView;
import com.tradplus.ads.base.bean.TPAdError;
import com.tradplus.ads.base.bean.TPAdInfo;
import com.tradplus.ads.base.bean.TPBaseAd;
import com.tradplus.ads.open.nativead.NativeAdListener;
import com.tradplus.ads.open.nativead.TPNative;
import com.tradplus.ads.open.nativead.TPNativeAdRender;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Facebook/TradPlus native ads on lockscreen.
 * Lockscreen click: if keyguard is locked, FB's Play Store intent fails.
 * We gate touches — dismiss keyguard first, then performClick() so FB opens
 * the destination after unlock. Do NOT setOnClickListener on CTA.
 * Do NOT call NativeAd.unregisterView() (destroys click-through URL).
 */
public class TradPlusHelper {

    private static final String TAG_ICON = "tp_icon";
    private static final String TAG_ADCHOICES = "tp_adchoices";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Keep activity alive so Play Store intent can start after unlock. */
    private static final long UNLOCK_AFTER_CLICK_MS = 2500;

    private static final WeakHashMap<TPNative, TPBaseAd> sBaseAds = new WeakHashMap<>();
    private static final WeakHashMap<TPNative, Object> sFbNatives = new WeakHashMap<>();

    private static volatile boolean sUnlockScheduled;
    private static volatile boolean sBindDone;
    private static volatile boolean sClickReplayInFlight;
    private static Context sShowActivityContext;

    public interface TradPlusCallback {
        void onSuccess(TPNative tpNative);
        void onFailure(String reason);
        void onAdClicked();
    }

    public static void loadNativeAd(Context context, String placementId, TradPlusCallback callback) {
        if (context == null || placementId == null || placementId.trim().isEmpty()) {
            if (callback != null) callback.onFailure("Empty TradPlus placement id");
            return;
        }

        try {
            Context loadCtx = resolveActivityContext(context);
            TPNative nativeAd = new TPNative(loadCtx, placementId.trim());
            nativeAd.setAdListener(createTpListener(nativeAd, callback, loadCtx));
            nativeAd.loadAd();
        } catch (Throwable t) {
            if (callback != null) {
                callback.onFailure(t.getMessage() != null ? t.getMessage() : "TradPlus load crash");
            }
        }
    }

    public static boolean showAd(Context context, ViewGroup container, TPNative nativeAd) {
        if (container == null || nativeAd == null) {
            return false;
        }

        try {
            sUnlockScheduled = false;
            sBindDone = false;
            sClickReplayInFlight = false;
            sShowActivityContext = resolveActivityContext(container.getContext());
            if (!(sShowActivityContext instanceof Activity)) {
                sShowActivityContext = resolveActivityContext(context);
            }

            // Keep click listener alive for unlock after show (load-time listener may be stale)
            nativeAd.setAdListener(createTpListener(nativeAd, new TradPlusCallback() {
                @Override public void onSuccess(TPNative tpNative) { }
                @Override public void onFailure(String reason) { }
                @Override
                public void onAdClicked() {
                    // Unlock is scheduled inside createTpListener.
                }
            }, sShowActivityContext));

            container.removeAllViews();
            container.setVisibility(View.VISIBLE);
            container.setClickable(false);
            container.setFocusable(false);

            Context inflateCtx = sShowActivityContext;

            try {
                TPNativeAdRender render = createClickableRender(inflateCtx);
                nativeAd.showAd(container, render, "");
            } catch (Throwable renderErr) {
                container.removeAllViews();
                nativeAd.showAd(container, R.layout.item_smart_wake_tradplus_native, "");
            }

            // Bind once views have real sizes — FB requires non-zero MediaView
            container.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (container.getWidth() <= 0 || container.getHeight() <= 0) return;
                    try {
                        container.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    } catch (Throwable ignored) {
                    }
                    forceFacebookClickBind(container, nativeAd);
                    installLockscreenClickGate(container);
                }
            });
            container.post(() -> {
                if (container.getWidth() > 0 && container.getHeight() > 0) {
                    forceFacebookClickBind(container, nativeAd);
                    installLockscreenClickGate(container);
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * While keyguard is locked, FB startActivity(Play Store) fails silently.
     * Consume the tap, dismiss keyguard, then performClick() so FB opens the URL unlocked.
     * Never setOnClickListener — that would replace FB's registered click handler.
     */
    private static void installLockscreenClickGate(ViewGroup container) {
        try {
            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) return;

            View[] targets = new View[]{
                    root.findViewById(R.id.tp_native_cta_btn),
                    root.findViewById(R.id.tp_native_title),
                    root.findViewById(R.id.tp_native_text),
                    root.findViewById(R.id.tp_native_icon_image),
                    root.findViewById(R.id.tp_native_main_image),
                    root.findViewById(R.id.tp_mopub_native_main_image)
            };

            View.OnTouchListener gate = (v, event) -> {
                int action = event.getActionMasked();
                if (action != MotionEvent.ACTION_UP) {
                    // Let DOWN through only when unlocked; when locked consume whole gesture
                    return isKeyguardLocked(sShowActivityContext)
                            && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE);
                }

                if (!isKeyguardLocked(sShowActivityContext)) {
                    return false; // unlocked → FB handles click normally
                }

                if (sClickReplayInFlight) {
                    return true;
                }
                sClickReplayInFlight = true;

                Activity activity = null;
                Context ctx = sShowActivityContext;
                if (ctx instanceof Activity) activity = (Activity) ctx;
                else {
                    Context resolved = resolveActivityContext(ctx);
                    if (resolved instanceof Activity) activity = (Activity) resolved;
                }

                final View clickTarget = v;
                if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    KeyguardManager km = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
                    if (km != null) {
                        km.requestDismissKeyguard(activity, new KeyguardManager.KeyguardDismissCallback() {
                            @Override
                            public void onDismissSucceeded() {
                                replayFbClick(clickTarget);
                            }

                            @Override
                            public void onDismissCancelled() {
                                replayFbClick(clickTarget);
                            }

                            @Override
                            public void onDismissError() {
                                replayFbClick(clickTarget);
                            }
                        });
                        return true; // consume — prevent failed locked click
                    }
                }

                // Fallback older APIs / no activity
                dismissKeyguardIfLocked(sShowActivityContext);
                MAIN.postDelayed(() -> replayFbClick(clickTarget), 400);
                return true;
            };

            int gated = 0;
            for (View target : targets) {
                if (target != null) {
                    target.setOnTouchListener(gate);
                    gated++;
                }
            }
            // Also gate FB MediaView if present
            View mediaView = findViewByClassName(root, "com.facebook.ads.MediaView");
            if (mediaView != null) {
                mediaView.setOnTouchListener(gate);
                gated++;
            }
        } catch (Throwable t) {
        }
    }

    private static void replayFbClick(View target) {
        MAIN.post(() -> {
            try {
                if (target == null) return;

                // Temporarily clear gate so synthetic touch reaches FB (not re-gated)
                target.setOnTouchListener(null);

                long downTime = SystemClock.uptimeMillis();
                float x = Math.max(1f, target.getWidth() / 2f);
                float y = Math.max(1f, target.getHeight() / 2f);
                MotionEvent down = MotionEvent.obtain(downTime, downTime,
                        MotionEvent.ACTION_DOWN, x, y, 0);
                MotionEvent up = MotionEvent.obtain(downTime, downTime + 40,
                        MotionEvent.ACTION_UP, x, y, 0);
                target.dispatchTouchEvent(down);
                target.dispatchTouchEvent(up);
                down.recycle();
                up.recycle();

                // Also fire click listeners FB may have registered
                target.performClick();
            } catch (Throwable t) {
            } finally {
                MAIN.postDelayed(() -> sClickReplayInFlight = false, 1500);
            }
        });
    }

    private static boolean isKeyguardLocked(Context context) {
        try {
            Context ctx = context != null ? context : sShowActivityContext;
            if (ctx == null) return false;
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void forceFacebookClickBind(ViewGroup container, TPNative tpNative) {
        if (sBindDone) return;
        try {
            View root = container.getChildCount() > 0 ? container.getChildAt(0) : null;
            if (root == null) {
                return;
            }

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
            View cta = root.findViewById(R.id.tp_native_cta_btn);
            TextView title = root.findViewById(R.id.tp_native_title);
            TextView body = root.findViewById(R.id.tp_native_text);

            ArrayList<View> clickViews = new ArrayList<>();
            if (cta != null) {
                cta.setClickable(true);
                cta.setFocusable(true);
                clickViews.add(cta);
            }
            if (title != null) clickViews.add(title);
            if (body != null) clickViews.add(body);
            if (icon != null) clickViews.add(icon);
            if (mediaView != null) clickViews.add(mediaView);

            TPBaseAd baseAd = sBaseAds.get(tpNative);
            Object fbNative = sFbNatives.get(tpNative);
            if (fbNative == null && baseAd != null) {
                fbNative = extractMFacebookNativeField(baseAd);
                if (fbNative == null) {
                    try {
                        Object obj = baseAd.getNetworkObj();
                        if (obj != null && "com.facebook.ads.NativeAd".equals(obj.getClass().getName())) {
                            fbNative = obj;
                        }
                    } catch (Throwable t) {
                    }
                }
                if (fbNative != null) sFbNatives.put(tpNative, fbNative);
            }

            // TradPlus may keep a stale MediaView from load-time — patch to on-screen one
            if (baseAd != null && mediaView != null) {
                patchTpNativeAdViewMedia(baseAd, mediaView);
            }

            // Prefer TradPlus registerClickView — do NOT unregisterView (kills click-through URL)
            boolean bound = false;
            if (baseAd != null && interactRoot instanceof ViewGroup) {
                bound = invokeRegisterClickView(baseAd, (ViewGroup) interactRoot, clickViews);
            }
            // Soft FB re-bind without unregisterView
            if (!bound && fbNative != null && mediaView != null) {
                invokeFbRegisterViewForInteraction(
                        fbNative, interactRoot, mediaView, icon, clickViews, false);
            }

            sBindDone = true;
        } catch (Throwable t) {
        }
    }

    private static void patchTpNativeAdViewMedia(TPBaseAd baseAd, View liveMedia) {
        try {
            Method getTpView = baseAd.getClass().getMethod("getTPNativeView");
            Object tpView = getTpView.invoke(baseAd);
            if (!(tpView instanceof TPNativeAdView)) return;
            try {
                Method set = tpView.getClass().getMethod("setMediaView", View.class);
                set.invoke(tpView, liveMedia);
                return;
            } catch (Throwable ignored) {
            }
            Class<?> c = tpView.getClass();
            while (c != null) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object cur = f.get(tpView);
                        if (cur != null && cur.getClass().getName().contains("MediaView")) {
                            f.set(tpView, liveMedia);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable t) {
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
                return false;
            }
            m.invoke(baseAd, root, clicks);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean invokeFbRegisterViewForInteraction(
            Object fbNative, View root, View mediaView, ImageView icon, List<View> clicks,
            boolean unregisterFirst) {
        try {
            // unregisterView destroys the click-through URL binding — only use when intentional
            if (unregisterFirst) {
                try {
                    fbNative.getClass().getMethod("unregisterView").invoke(fbNative);
                } catch (Throwable ignored) {
                }
            }

            Method register = null;
            Object[] argsToPass = null;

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
                return false;
            }

            register.invoke(fbNative, argsToPass);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void rememberLoadedAd(TPNative tpNative, TPBaseAd tpBaseAd) {
        if (tpNative == null || tpBaseAd == null) return;
        sBaseAds.put(tpNative, tpBaseAd);
        try {
            Object net = tpBaseAd.getNetworkObj();
            Object fb = extractMFacebookNativeField(tpBaseAd);
            if (fb == null && net != null
                    && "com.facebook.ads.NativeAd".equals(net.getClass().getName())) {
                fb = net;
            }
            if (fb != null) {
                sFbNatives.put(tpNative, fb);
            } else {
            }
        } catch (Throwable t) {
        }
    }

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

                // Second boolean = clickable — required for FB click registration
                if (mainImage != null) setImageView(mainImage, true);
                if (icon != null) setIconView(icon, true);
                if (title != null) setTitleView(title, true);
                if (body != null) setSubTitleView(body, true);
                if (cta != null) setCallToActionView(cta, true);
                if (choices != null) setAdChoicesContainer(choices, false);
                if (choiceImg != null) setAdChoiceView(choiceImg, false);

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

    private static void scheduleUnlockAfterClick(String reason, Context keyguardCtx) {
        if (sUnlockScheduled) return;
        sUnlockScheduled = true;
        // Do NOT dismiss keyguard here — gate already did (or device unlocked).
        // Keep activity alive so FB Play Store intent can complete.
        MAIN.postDelayed(() -> {
            SmartWakeAdManager.notifyAdClicked();
        }, UNLOCK_AFTER_CLICK_MS);
    }

    public static void dismissKeyguardIfLocked(Context context) {
        try {
            Activity activity = null;
            if (context instanceof Activity) {
                activity = (Activity) context;
            } else {
                Context c = resolveActivityContext(context);
                if (c instanceof Activity) activity = (Activity) c;
            }
            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                KeyguardManager km = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked()) {
                    km.requestDismissKeyguard(activity, null);
                }
            }
        } catch (Throwable t) {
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

    private static NativeAdListener createTpListener(TPNative nativeAd, TradPlusCallback callback,
                                                     Context keyguardCtx) {
        return new NativeAdListener() {
            @Override
            public void onAdLoaded(TPAdInfo tpAdInfo, TPBaseAd tpBaseAd) {
                rememberLoadedAd(nativeAd, tpBaseAd);
                if (callback != null) callback.onSuccess(nativeAd);
            }

            @Override
            public void onAdClicked(TPAdInfo tpAdInfo) {
                try {
                    Context analyticsCtx = keyguardCtx != null ? keyguardCtx : sShowActivityContext;
                    if (analyticsCtx != null) {
                        SmartWakeAnalytics.logAdClick(analyticsCtx, "facebook");
                    }
                } catch (Throwable ignored) {
                }
                scheduleUnlockAfterClick("tradplus_sdk", keyguardCtx);
                if (callback != null) callback.onAdClicked();
            }

            @Override
            public void onAdImpression(TPAdInfo tpAdInfo) {
            }

            @Override
            public void onAdLoadFailed(TPAdError tpAdError) {
                int code = tpAdError != null ? tpAdError.getErrorCode() : -1;
                String err = tpAdError != null ? tpAdError.getErrorMsg() : "Load failed";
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

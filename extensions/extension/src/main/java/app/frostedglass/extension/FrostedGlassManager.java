package app.frostedglass.extension;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.VideoView;

import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Applies a universal frosted glass effect to every Activity window and its
 * opaque container surfaces.
 */
public final class FrostedGlassManager {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final long LAYOUT_DEBOUNCE_MS = 120L;

    /**
     * Tracks the last frosted Drawable applied to each View without touching View tags.
     */
    private static final WeakHashMap<View, Drawable> PROCESSED_DRAWABLES = new WeakHashMap<>();

    /**
     * Tracks per-Activity layout watchers so they can be cleanly removed on destroy.
     */
    private static final WeakHashMap<Activity, ActivityGlassWatcher> WATCHERS = new WeakHashMap<>();

    private FrostedGlassManager() {
    }

    public static void install(Application application) {
        if (application == null || !INSTALLED.compareAndSet(false, true)) {
            return;
        }

        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                safeApplyActivity(activity, true);
            }

            @Override
            public void onActivityStarted(Activity activity) {
                safeApplyActivity(activity, false);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                safeApplyActivity(activity, false);
            }

            @Override
            public void onActivityPaused(Activity activity) {
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                try {
                    ActivityGlassWatcher watcher = WATCHERS.remove(activity);
                    if (watcher != null) {
                        watcher.detach();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void safeApplyActivity(Activity activity, boolean attachWatcher) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        try {
            applyWindowGlass(activity);

            Window window = activity.getWindow();
            if (window == null) {
                return;
            }

            View decorView = window.getDecorView();
            if (decorView == null) {
                return;
            }

            if (attachWatcher && !WATCHERS.containsKey(activity)) {
                ActivityGlassWatcher watcher = new ActivityGlassWatcher(activity, decorView);
                WATCHERS.put(activity, watcher);
                watcher.attach();
            }

            if (FrostedGlassConfig.getSurfaceAlpha() < 255) {
                frostViewTree(decorView, activity.getResources().getDisplayMetrics().density);
            }
        } catch (Throwable ignored) {
            // Never interfere with host app stability.
        }
    }

    private static void applyWindowGlass(Activity activity) {
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        int blurRadius = Math.max(0, FrostedGlassConfig.getBlurRadius());
        int glassTint = FrostedGlassConfig.getGlassTintColor();
        boolean showWallpaper = FrostedGlassConfig.isShowWallpaper();

        // Allow SurfaceFlinger to composite wallpaper / behind-window content on Android 11+.
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                activity.setTranslucent(true);
            } catch (Throwable ignored) {
            }
        }

        window.setFormat(PixelFormat.TRANSLUCENT);

        if (showWallpaper) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        }

        window.setBackgroundDrawable(new ColorDrawable(glassTint));

        // Edge-to-edge transparent system bars for a seamless frosted sheet.
        try {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        } catch (Throwable ignored) {
        }

        // Native real-time frosted glass blur on Android 12+ (API 31+).
        if (Build.VERSION.SDK_INT >= 31 && blurRadius > 0) {
            try {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                window.setBackgroundBlurRadius(blurRadius);

                WindowManager.LayoutParams lp = window.getAttributes();
                if (lp != null) {
                    lp.setBlurBehindRadius(blurRadius);
                    window.setAttributes(lp);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void frostViewTree(View decorView, float density) {
        int surfaceAlpha = clampAlpha(FrostedGlassConfig.getSurfaceAlpha());
        if (surfaceAlpha >= 255) {
            return;
        }

        // Keep DecorView itself transparent so the Window's blurred tint shows through.
        Drawable decorBg = decorView.getBackground();
        if (decorBg instanceof ColorDrawable && Color.alpha(((ColorDrawable) decorBg).getColor()) > 0) {
            ColorDrawable transparent = new ColorDrawable(Color.TRANSPARENT);
            decorView.setBackground(transparent);
            PROCESSED_DRAWABLES.put(decorView, transparent);
        }

        View contentRoot = decorView.findViewById(android.R.id.content);
        View startNode = contentRoot != null ? contentRoot : decorView;
        int minWidthPx = (int) (48f * density);
        int minHeightPx = (int) (32f * density);

        traverseAndFrost(startNode, 0, surfaceAlpha, minWidthPx, minHeightPx);
    }

    private static void traverseAndFrost(
            View view,
            int depth,
            int surfaceAlpha,
            int minWidthPx,
            int minHeightPx
    ) {
        if (view == null || view.getVisibility() == View.GONE) {
            return;
        }

        // Never modify media, camera, video, or web content views.
        if (view instanceof ImageView
                || view instanceof SurfaceView
                || view instanceof TextureView
                || view instanceof WebView
                || view instanceof VideoView) {
            return;
        }

        if (view instanceof ViewGroup) {
            int width = view.getWidth();
            int height = view.getHeight();
            boolean isLargeEnough = (width == 0 && height == 0)
                    || (width >= minWidthPx && height >= minHeightPx);

            if (isLargeEnough) {
                // Top-level root containers get slightly lower alpha so nested layers don't stack opaque.
                int targetAlpha = depth <= 2 ? (surfaceAlpha * 3) / 4 : surfaceAlpha;
                frostContainerBackground(view, targetAlpha);
            }

            ViewGroup group = (ViewGroup) view;
            int childCount = group.getChildCount();
            for (int i = 0; i < childCount; i++) {
                traverseAndFrost(group.getChildAt(i), depth + 1, surfaceAlpha, minWidthPx, minHeightPx);
            }
        }
    }

    private static void frostContainerBackground(View view, int targetAlpha) {
        Drawable bg = view.getBackground();
        if (bg == null) {
            return;
        }

        Drawable lastProcessed = PROCESSED_DRAWABLES.get(view);
        if (lastProcessed == bg) {
            return;
        }

        if (bg instanceof ColorDrawable) {
            int color = ((ColorDrawable) bg).getColor();
            int currentAlpha = Color.alpha(color);
            if (currentAlpha > targetAlpha) {
                int frostedColor = (targetAlpha << 24) | (color & 0x00FFFFFF);
                ColorDrawable frosted = new ColorDrawable(frostedColor);
                view.setBackground(frosted);
                PROCESSED_DRAWABLES.put(view, frosted);
            }
            return;
        }

        if (bg instanceof GradientDrawable) {
            if (bg.getAlpha() > targetAlpha) {
                Drawable mutated = bg.mutate();
                mutated.setAlpha(targetAlpha);
                PROCESSED_DRAWABLES.put(view, mutated);
            }
            return;
        }

        // Safely support MaterialShapeDrawable without compile-time Material Components dependency.
        String className = bg.getClass().getName();
        if (className.endsWith("MaterialShapeDrawable") && bg.getAlpha() > targetAlpha) {
            Drawable mutated = bg.mutate();
            mutated.setAlpha(targetAlpha);
            PROCESSED_DRAWABLES.put(view, mutated);
        }
    }

    private static int clampAlpha(int alpha) {
        if (alpha < 0) return 0;
        if (alpha > 255) return 255;
        return alpha;
    }

    private static final class ActivityGlassWatcher implements ViewTreeObserver.OnGlobalLayoutListener {
        private final Activity activity;
        private final View decorView;
        private boolean scheduled = false;

        private final Runnable applyRunnable = new Runnable() {
            @Override
            public void run() {
                scheduled = false;
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                try {
                    frostViewTree(decorView, activity.getResources().getDisplayMetrics().density);
                } catch (Throwable ignored) {
                }
            }
        };

        ActivityGlassWatcher(Activity activity, View decorView) {
            this.activity = activity;
            this.decorView = decorView;
        }

        void attach() {
            ViewTreeObserver observer = decorView.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.addOnGlobalLayoutListener(this);
            }
        }

        void detach() {
            decorView.removeCallbacks(applyRunnable);
            ViewTreeObserver observer = decorView.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(this);
            }
        }

        @Override
        public void onGlobalLayout() {
            if (!scheduled) {
                scheduled = true;
                decorView.postDelayed(applyRunnable, LAYOUT_DEBOUNCE_MS);
            }
        }
    }
}

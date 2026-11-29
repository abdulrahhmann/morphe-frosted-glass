package app.frostedglass.extension;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Loads the Lock Screen wallpaper (or a user-picked wallpaper image) and blurs it ONCE
 * into a lightweight downsampled Bitmap using fast O(n) StackBlur.
 *
 * This delivers smooth, iOS-style frosted glass with near-zero GPU/battery overhead
 * and never disappears on tab switches or software-canvas draws.
 */
final class FrostedGlassWallpaper {

    private static final String CUSTOM_WALLPAPER_FILE = "frosted_glass_wallpaper.jpg";
    private static final int MAX_DECODE_DIM = 360;

    private static Bitmap cachedSource;
    private static Bitmap cachedBlurred;
    private static int cachedBlurRadius = -1;
    private static int cachedTintColor = 0;
    private static boolean triedSystemLockWallpaper = false;

    private FrostedGlassWallpaper() {
    }

    static void invalidateCache() {
        cachedSource = null;
        cachedBlurred = null;
        cachedBlurRadius = -1;
        triedSystemLockWallpaper = false;
    }

    static boolean hasCustomWallpaper(Context context) {
        return getCustomWallpaperFile(context).exists();
    }

    static boolean saveCustomWallpaper(Context context, Uri uri) {
        if (context == null || uri == null) {
            return false;
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return false;
            }
            Bitmap decoded = decodeSampledStream(in);
            if (decoded == null) {
                return false;
            }
            File outFile = getCustomWallpaperFile(context);
            try (FileOutputStream out = new FileOutputStream(outFile)) {
                decoded.compress(Bitmap.CompressFormat.JPEG, 92, out);
            }
            invalidateCache();
            cachedSource = decoded;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void clearCustomWallpaper(Context context) {
        try {
            File f = getCustomWallpaperFile(context);
            if (f.exists()) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
        invalidateCache();
    }

    /**
     * Returns a ready-to-draw blurred + tinted BitmapDrawable of the lock screen wallpaper
     * (or custom picked image), or null if neither is accessible.
     */
    static Drawable getBlurredBackdropDrawable(Context context, int blurRadiusPx, int tintColor) {
        Bitmap source = loadSourceBitmap(context);
        if (source == null || source.isRecycled()) {
            return null;
        }

        // Map 0..160 px user slider to 0..32 StackBlur radius on our downsampled (~360px) bitmap.
        int scaledRadius = Math.max(0, Math.min(40, Math.round(blurRadiusPx * 0.25f)));

        if (cachedBlurred != null
                && !cachedBlurred.isRecycled()
                && cachedBlurRadius == scaledRadius
                && cachedTintColor == tintColor) {
            return new BitmapDrawable(context.getResources(), cachedBlurred);
        }

        Bitmap working = source.copy(Bitmap.Config.ARGB_8888, true);
        if (working == null) {
            return null;
        }

        if (scaledRadius > 0) {
            stackBlur(working, scaledRadius);
        }

        // Apply the subtle glass tint directly onto the cached bitmap (zero extra overdraw!).
        if (Color.alpha(tintColor) > 0) {
            Canvas canvas = new Canvas(working);
            Paint paint = new Paint();
            paint.setColor(tintColor);
            canvas.drawRect(new Rect(0, 0, working.getWidth(), working.getHeight()), paint);
        }

        cachedBlurred = working;
        cachedBlurRadius = scaledRadius;
        cachedTintColor = tintColor;
        return new BitmapDrawable(context.getResources(), working);
    }

    private static Bitmap loadSourceBitmap(Context context) {
        if (cachedSource != null && !cachedSource.isRecycled()) {
            return cachedSource;
        }

        // 1. Prefer user-picked wallpaper saved in app-private storage (zero permissions needed).
        File customFile = getCustomWallpaperFile(context);
        if (customFile.exists()) {
            try {
                Bitmap bmp = decodeSampledFile(customFile);
                if (bmp != null) {
                    cachedSource = bmp;
                    return bmp;
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Try reading Android's Lock Screen wallpaper directly (WallpaperManager.FLAG_LOCK).
        if (!triedSystemLockWallpaper) {
            triedSystemLockWallpaper = true;
            Bitmap lockBmp = tryReadSystemWallpaper(context, WallpaperManager.FLAG_LOCK);
            if (lockBmp == null) {
                // If user uses the same wallpaper for Home & Lock, FLAG_LOCK returns null; try FLAG_SYSTEM.
                lockBmp = tryReadSystemWallpaper(context, WallpaperManager.FLAG_SYSTEM);
            }
            if (lockBmp != null) {
                cachedSource = lockBmp;
                return lockBmp;
            }
        }

        return null;
    }

    private static Bitmap tryReadSystemWallpaper(Context context, int which) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return null;
        }
        ParcelFileDescriptor pfd = null;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(context.getApplicationContext());
            pfd = wm.getWallpaperFile(which);
            if (pfd == null) {
                return null;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bounds);

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opts);
        } catch (Throwable ignored) {
            // Android 13+ may throw SecurityException without storage permission;
            // user can pick their lockscreen wallpaper directly in Frosted Glass Controls.
            return null;
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Bitmap decodeSampledFile(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    private static Bitmap decodeSampledStream(InputStream in) {
        Bitmap full = BitmapFactory.decodeStream(in);
        if (full == null) {
            return null;
        }
        int w = full.getWidth();
        int h = full.getHeight();
        int max = Math.max(w, h);
        if (max <= MAX_DECODE_DIM) {
            return full;
        }
        float scale = MAX_DECODE_DIM / (float) max;
        int newW = Math.max(1, Math.round(w * scale));
        int newH = Math.max(1, Math.round(h * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(full, newW, newH, true);
        if (scaled != full) {
            full.recycle();
        }
        return scaled;
    }

    private static int computeSampleSize(int width, int height) {
        int max = Math.max(width, height);
        int sample = 1;
        while (max / (sample * 2) >= MAX_DECODE_DIM) {
            sample *= 2;
        }
        return sample;
    }

    private static File getCustomWallpaperFile(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), CUSTOM_WALLPAPER_FILE);
    }

    /**
     * Fast in-place O(width * height) StackBlur (Mario Klingemann algorithm).
     * Blurs a 360px bitmap in ~3-5ms on any Android CPU with smooth Gaussian-like quality.
     */
    private static void stackBlur(Bitmap bitmap, int radius) {
        if (radius < 1) {
            return;
        }
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int[] pix = new int[w * h];
        bitmap.getPixels(pix, 0, w, 0, 0, w, h);

        int wm = w - 1;
        int hm = h - 1;
        int wh = w * h;
        int div = radius + radius + 1;

        int[] r = new int[wh];
        int[] g = new int[wh];
        int[] b = new int[wh];
        int rsum, gsum, bsum, x, y, i, p, yp, yi, yw;
        int[] vmin = new int[Math.max(w, h)];

        int divsum = (div + 1) >> 1;
        divsum *= divsum;
        int[] dv = new int[256 * divsum];
        for (i = 0; i < 256 * divsum; i++) {
            dv[i] = (i / divsum);
        }

        yw = yi = 0;
        int[][] stack = new int[div][3];
        int stackpointer;
        int stackstart;
        int[] sir;
        int rbs;
        int r1 = radius + 1;
        int routsum, goutsum, boutsum;
        int rinsum, ginsum, binsum;

        for (y = 0; y < h; y++) {
            rinsum = ginsum = binsum = routsum = goutsum = boutsum = rsum = gsum = bsum = 0;
            for (i = -radius; i <= radius; i++) {
                p = pix[yi + Math.min(wm, Math.max(i, 0))];
                sir = stack[i + radius];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);
                rbs = r1 - Math.abs(i);
                rsum += sir[0] * rbs;
                gsum += sir[1] * rbs;
                bsum += sir[2] * rbs;
                if (i > 0) {
                    rinsum += sir[0];
                    ginsum += sir[1];
                    binsum += sir[2];
                } else {
                    routsum += sir[0];
                    goutsum += sir[1];
                    boutsum += sir[2];
                }
            }
            stackpointer = radius;
            for (x = 0; x < w; x++) {
                r[yi] = dv[rsum];
                g[yi] = dv[gsum];
                b[yi] = dv[bsum];

                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;

                stackstart = stackpointer - radius + div;
                sir = stack[stackstart % div];

                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];

                if (y == 0) {
                    vmin[x] = Math.min(x + radius + 1, wm);
                }
                p = pix[yw + vmin[x]];

                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);

                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];

                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer % div];

                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];

                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];

                yi++;
            }
            yw += w;
        }

        for (x = 0; x < w; x++) {
            rinsum = ginsum = binsum = routsum = goutsum = boutsum = rsum = gsum = bsum = 0;
            yp = -radius * w;
            for (i = -radius; i <= radius; i++) {
                yi = Math.max(0, yp) + x;
                sir = stack[i + radius];
                sir[0] = r[yi];
                sir[1] = g[yi];
                sir[2] = b[yi];
                rbs = r1 - Math.abs(i);
                rsum += r[yi] * rbs;
                gsum += g[yi] * rbs;
                bsum += b[yi] * rbs;
                if (i > 0) {
                    rinsum += sir[0];
                    ginsum += sir[1];
                    binsum += sir[2];
                } else {
                    routsum += sir[0];
                    goutsum += sir[1];
                    boutsum += sir[2];
                }
                if (i < hm) {
                    yp += w;
                }
            }
            yi = x;
            stackpointer = radius;
            for (y = 0; y < h; y++) {
                pix[yi] = (0xff000000) | (dv[rsum] << 16) | (dv[gsum] << 8) | dv[bsum];

                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;

                stackstart = stackpointer - radius + div;
                sir = stack[stackstart % div];

                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];

                if (x == 0) {
                    vmin[y] = Math.min(y + r1, hm) * w;
                }
                p = x + vmin[y];

                sir[0] = r[p];
                sir[1] = g[p];
                sir[2] = b[p];

                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];

                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer];

                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];

                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];

                yi += w;
            }
        }

        bitmap.setPixels(pix, 0, w, 0, 0, w, h);
    }
}

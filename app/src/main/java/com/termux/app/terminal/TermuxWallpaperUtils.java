package com.termux.app.terminal;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Utility functions for the terminal wallpaper stored in {@code ~/.termux/background/}.
 *
 * The selected image is copied unchanged to {@code background.<ext>}. Two center-cropped
 * orientation variants are generated next to it, {@code background_portrait.<ext>} and
 * {@code background_landscape.<ext>}. When the source format cannot be written back (for example
 * GIF or HEIC), the orientation variants are written as PNG while the original keeps its extension.
 */
public final class TermuxWallpaperUtils {

    private static final String LOG_TAG = "TermuxWallpaperUtils";

    private static final String TEMP_FILE_NAME = "background.tmp";
    private static final int COPY_BUFFER_SIZE = 8192;
    private static final int JPEG_QUALITY = 95;

    private TermuxWallpaperUtils() {
    }

    public static File getBackgroundDir() {
        return TermuxConstants.TERMUX_BACKGROUND_DIR;
    }

    public static File getCacheDir() {
        return TermuxConstants.TERMUX_BACKGROUND_CACHE_DIR;
    }

    public static boolean ensureBackgroundDir() {
        File dir = getBackgroundDir();
        if (dir.isDirectory()) return true;
        return dir.mkdirs();
    }

    /** Returns whether any wallpaper file is stored. */
    public static boolean hasWallpaper() {
        return findBaseFile() != null || findPortraitFile() != null || findLandscapeFile() != null;
    }

    /** Returns the wallpaper file for the given orientation, falling back to the base file. */
    @Nullable
    public static File getWallpaperFile(boolean portrait) {
        File file = portrait ? findPortraitFile() : findLandscapeFile();
        if (file == null) file = findBaseFile();
        return file;
    }

    @Nullable
    public static File getBaseFile() {
        return findBaseFile();
    }

    @Nullable
    private static File findBaseFile() {
        return findFile(TermuxConstants.TERMUX_BACKGROUND_FILE_NAME_PREFIX);
    }

    @Nullable
    private static File findPortraitFile() {
        return findFile(TermuxConstants.TERMUX_BACKGROUND_PORTRAIT_FILE_NAME_PREFIX);
    }

    @Nullable
    private static File findLandscapeFile() {
        return findFile(TermuxConstants.TERMUX_BACKGROUND_LANDSCAPE_FILE_NAME_PREFIX);
    }

    @Nullable
    private static File findFile(String prefix) {
        File dir = getBackgroundDir();
        File[] files = dir.listFiles();
        if (files == null) return null;

        File found = null;
        for (File file : files) {
            if (!file.isFile()) continue;
            String name = file.getName();
            if (name.equals(TEMP_FILE_NAME)) continue;
            if (!name.startsWith(prefix + ".")) continue;
            // Make sure "background" does not match "background_portrait" or
            // "background_landscape" and the orientation prefixes do not match each other.
            if (prefix.equals(TermuxConstants.TERMUX_BACKGROUND_FILE_NAME_PREFIX)
                && (name.startsWith(TermuxConstants.TERMUX_BACKGROUND_PORTRAIT_FILE_NAME_PREFIX + ".")
                || name.startsWith(TermuxConstants.TERMUX_BACKGROUND_LANDSCAPE_FILE_NAME_PREFIX + ".")))
                continue;
            if (found == null || file.lastModified() > found.lastModified()) found = file;
        }
        return found;
    }

    /**
     * Copy an image selected through the Storage Access Framework into the background directory and
     * generate the portrait and landscape variants. Old wallpaper files of any extension are
     * removed first so that a new selection always replaces manually swapped files.
     *
     * @return {@code true} if the wallpaper was written, otherwise {@code false}.
     */
    public static synchronized boolean setWallpaperFromUri(Context context, Uri uri) {
        if (context == null || uri == null) return false;
        if (!ensureBackgroundDir()) {
            Logger.logError(LOG_TAG, "Failed to create background directory \"" + getBackgroundDir().getAbsolutePath() + "\"");
            return false;
        }

        File tempFile = new File(getBackgroundDir(), TEMP_FILE_NAME);
        try {
            try (InputStream inputStream = context.getContentResolver().openInputStream(uri);
                 OutputStream outputStream = new FileOutputStream(tempFile)) {
                if (inputStream == null) return false;

                byte[] buffer = new byte[COPY_BUFFER_SIZE];
                int read;
                while ((read = inputStream.read(buffer)) != -1) {
                    outputStream.write(buffer, 0, read);
                }
                outputStream.flush();
            }

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(tempFile.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                Logger.logError(LOG_TAG, "Selected wallpaper image is invalid");
                tempFile.delete();
                return false;
            }

            String extension = getSourceExtension(context, uri);
            String baseName = TermuxConstants.TERMUX_BACKGROUND_FILE_NAME_PREFIX + "." + extension;
            String portraitExtension = isRewritableExtension(extension) ? extension : "png";
            String landscapeExtension = portraitExtension;

            Point portraitSize = getScreenSize(context, true);
            Point landscapeSize = getScreenSize(context, false);
            int maxDimension = Math.max(portraitSize.x, landscapeSize.x);
            Bitmap source = decodeSource(tempFile, maxDimension);
            if (source == null) {
                Logger.logError(LOG_TAG, "Failed to decode selected wallpaper image");
                tempFile.delete();
                return false;
            }

            Bitmap portrait = createOrientationBitmap(source, portraitSize.x, portraitSize.y);
            Bitmap landscape = createOrientationBitmap(source, landscapeSize.x, landscapeSize.y);

            try {
                if (portrait == null || landscape == null) {
                    Logger.logError(LOG_TAG, "Failed to generate wallpaper orientation variants");
                    return false;
                }

                deleteWallpaperFiles(false);
                clearCache();

                File baseFile = new File(getBackgroundDir(), baseName);
                if (!tempFile.renameTo(baseFile)) {
                    Logger.logError(LOG_TAG, "Failed to move wallpaper to \"" + baseFile.getAbsolutePath() + "\"");
                    tempFile.delete();
                    return false;
                }

                File portraitFile = new File(getBackgroundDir(),
                    TermuxConstants.TERMUX_BACKGROUND_PORTRAIT_FILE_NAME_PREFIX + "." + portraitExtension);
                File landscapeFile = new File(getBackgroundDir(),
                    TermuxConstants.TERMUX_BACKGROUND_LANDSCAPE_FILE_NAME_PREFIX + "." + landscapeExtension);

                if (!writeBitmap(portrait, portraitFile, portraitExtension)) {
                    Logger.logError(LOG_TAG, "Failed to write portrait wallpaper variant");
                    return false;
                }
                if (!writeBitmap(landscape, landscapeFile, landscapeExtension)) {
                    Logger.logError(LOG_TAG, "Failed to write landscape wallpaper variant");
                    return false;
                }

                return true;
            } finally {
                if (!source.isRecycled()) source.recycle();
                if (portrait != null && !portrait.isRecycled() && portrait != source) portrait.recycle();
                if (landscape != null && !landscape.isRecycled() && landscape != source) landscape.recycle();
            }
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to set wallpaper", e);
            tempFile.delete();
            return false;
        }
    }

    /** Delete all wallpaper files and the processed bitmap cache. */
    public static synchronized boolean removeWallpaper() {
        boolean success = deleteWallpaperFiles(true);
        clearCache();
        return success;
    }

    /** Delete every wallpaper file regardless of its extension. */
    private static boolean deleteWallpaperFiles(boolean deleteTemp) {
        File dir = getBackgroundDir();
        File[] files = dir.listFiles();
        boolean success = true;

        if (files != null) {
            for (File file : files) {
                if (!file.isFile()) continue;
                String name = file.getName();
                if (name.equals(TEMP_FILE_NAME)) {
                    if (deleteTemp && !file.delete()) success = false;
                    continue;
                }
                if (name.startsWith(TermuxConstants.TERMUX_BACKGROUND_FILE_NAME_PREFIX + ".") ||
                    name.startsWith(TermuxConstants.TERMUX_BACKGROUND_PORTRAIT_FILE_NAME_PREFIX + ".") ||
                    name.startsWith(TermuxConstants.TERMUX_BACKGROUND_LANDSCAPE_FILE_NAME_PREFIX + ".")) {
                    if (!file.delete()) success = false;
                }
            }
        }

        return success;
    }

    /** Delete the processed bitmap cache. */
    public static void clearCache() {
        File cacheDir = getCacheDir();
        File[] files = cacheDir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isFile()) file.delete();
        }
    }

    /**
     * Center-crop a wallpaper bitmap into a fixed frame and fill the source and destination rects.
     * Both the wallpaper view and the window drawable share this math so they cannot drift apart.
     *
     * @return {@code false} if the bitmap or the frame cannot be drawn.
     */
    public static boolean computeCropRects(@Nullable Bitmap bitmap, int frameWidth, int frameHeight,
                                           Rect sourceRect, Rect destinationRect) {
        if (bitmap == null || bitmap.isRecycled()) return false;

        int bitmapWidth = bitmap.getWidth();
        int bitmapHeight = bitmap.getHeight();
        if (frameWidth <= 0 || frameHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0)
            return false;

        if ((float) bitmapWidth / bitmapHeight > (float) frameWidth / frameHeight) {
            int cropWidth = Math.min(bitmapWidth,
                Math.max(1, Math.round(bitmapHeight * ((float) frameWidth / frameHeight))));
            int left = (bitmapWidth - cropWidth) / 2;
            sourceRect.set(left, 0, left + cropWidth, bitmapHeight);
        } else {
            int cropHeight = Math.min(bitmapHeight,
                Math.max(1, Math.round(bitmapWidth * ((float) frameHeight / frameWidth))));
            int top = (bitmapHeight - cropHeight) / 2;
            sourceRect.set(0, top, bitmapWidth, top + cropHeight);
        }
        destinationRect.set(0, 0, frameWidth, frameHeight);
        return true;
    }

    /** Returns the screen size ignoring the soft keyboard, in the requested orientation. */
    public static Point getScreenSize(Context context, boolean portrait) {
        Point size = new Point();
        WindowManager windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Rect bounds = windowManager.getMaximumWindowMetrics().getBounds();
                size.set(bounds.width(), bounds.height());
            } else {
                windowManager.getDefaultDisplay().getRealSize(size);
            }
        }

        if (size.x <= 0 || size.y <= 0) {
            size.set(context.getResources().getDisplayMetrics().widthPixels,
                context.getResources().getDisplayMetrics().heightPixels);
        }

        if (portrait && size.x > size.y) {
            int width = size.x;
            size.x = size.y;
            size.y = width;
        } else if (!portrait && size.x < size.y) {
            int width = size.x;
            size.x = size.y;
            size.y = width;
        }

        return size;
    }

    @Nullable
    private static Bitmap decodeSource(File file, int maxTargetDimension) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            if (bounds.outWidth > 0 && bounds.outHeight > 0 && maxTargetDimension > 0) {
                int sampleSize = 1;
                while (bounds.outWidth / (sampleSize * 2) >= maxTargetDimension ||
                    bounds.outHeight / (sampleSize * 2) >= maxTargetDimension) {
                    sampleSize *= 2;
                }
                options.inSampleSize = sampleSize;
            }

            return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        } catch (Exception | OutOfMemoryError e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to decode wallpaper source", e);
        }
        return null;
    }

    @Nullable
    private static Bitmap createOrientationBitmap(Bitmap source, int targetWidth, int targetHeight) {
        if (targetWidth <= 0 || targetHeight <= 0) return null;

        try {
            final int sourceWidth = source.getWidth();
            final int sourceHeight = source.getHeight();
            final float targetAspect = (float) targetWidth / targetHeight;
            final float sourceAspect = (float) sourceWidth / sourceHeight;

            final int cropWidth;
            final int cropHeight;
            if (sourceAspect > targetAspect) {
                cropHeight = sourceHeight;
                cropWidth = Math.round(sourceHeight * targetAspect);
            } else {
                cropWidth = sourceWidth;
                cropHeight = Math.round(sourceWidth / targetAspect);
            }

            final int cropLeft = (sourceWidth - cropWidth) / 2;
            final int cropTop = (sourceHeight - cropHeight) / 2;

            // Do not upscale beyond the screen. Only scale down when the crop is larger.
            final float scale = Math.min(1f, Math.min((float) targetWidth / cropWidth,
                (float) targetHeight / cropHeight));
            final int outputWidth = Math.max(1, Math.round(cropWidth * scale));
            final int outputHeight = Math.max(1, Math.round(cropHeight * scale));

            Bitmap output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            Rect sourceRect = new Rect(cropLeft, cropTop, cropLeft + cropWidth, cropTop + cropHeight);
            Rect destRect = new Rect(0, 0, outputWidth, outputHeight);
            canvas.drawBitmap(source, sourceRect, destRect, paint);
            return output;
        } catch (Exception | OutOfMemoryError e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to crop wallpaper", e);
            return null;
        }
    }

    private static boolean writeBitmap(Bitmap bitmap, File file, String extension) {
        Bitmap.CompressFormat format;
        if ("png".equals(extension)) {
            format = Bitmap.CompressFormat.PNG;
        } else if ("webp".equals(extension)) {
            format = Bitmap.CompressFormat.WEBP;
        } else {
            format = Bitmap.CompressFormat.JPEG;
        }

        try (OutputStream outputStream = new FileOutputStream(file)) {
            if (!bitmap.compress(format, JPEG_QUALITY, outputStream)) return false;
            outputStream.flush();
            return true;
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to write wallpaper file \"" + file.getAbsolutePath() + "\"", e);
            file.delete();
            return false;
        }
    }

    private static boolean isRewritableExtension(String extension) {
        return "png".equals(extension) || "jpg".equals(extension) || "jpeg".equals(extension)
            || "webp".equals(extension);
    }

    private static String getSourceExtension(Context context, Uri uri) {
        String name = null;
        try (android.database.Cursor cursor = context.getContentResolver().query(uri,
            new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) name = cursor.getString(index);
            }
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to query wallpaper display name", e);
        }

        if (name != null) {
            int dot = name.lastIndexOf('.');
            if (dot >= 0 && dot < name.length() - 1) {
                String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (extension.matches("[a-z0-9]{1,8}")) return extension;
            }
        }

        String mimeType = context.getContentResolver().getType(uri);
        if (mimeType != null) {
            switch (mimeType) {
                case "image/png":
                    return "png";
                case "image/jpeg":
                    return "jpg";
                case "image/webp":
                    return "webp";
                case "image/gif":
                    return "gif";
                case "image/heic":
                case "image/heif":
                    return "heic";
                default:
                    break;
            }
        }

        return "png";
    }

}

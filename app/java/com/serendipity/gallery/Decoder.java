package com.serendipity.gallery;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.Size;

import java.io.InputStream;

/**
 * 统一解码入口。按"最快且最兼容"的顺序依次尝试:
 *
 *   API 29+  系统缩略图 ContentResolver.loadThumbnail(带 EXIF 旋转 + 磁盘缓存,网格首选)
 *   API 28+  ImageDecoder(支持 HEIF/AVIF/WebP/GIF,自动按目标尺寸采样,不会 OOM)
 *   API 24+  BitmapFactory + ExifInterface 手动旋转(兜底)
 *
 * 动图(GIF / 动态 WebP)在 API 28+ 用系统 AnimatedImageDrawable 播放,不需要第三方库。
 * 解不出来的格式(TIFF / PSD / RAW 等)返回 null,由界面显示"暂不支持",绝不崩。
 */
public final class Decoder {

    private Decoder() {
    }

    public static boolean isAnimated(String mime) {
        return "image/gif".equals(mime) || "image/webp".equals(mime);
    }

    /** 平台解码器基本解不出来的格式(RAW / TIFF / PSD / SVG 等) */
    public static boolean likelyUnsupported(String mime) {
        if (mime == null || mime.isEmpty()) {
            return false;
        }
        String m = mime.toLowerCase();
        if (m.contains("tiff") || m.contains("photoshop") || m.contains("svg")
                || m.contains("raw") || m.contains("dng") || m.contains("-raf")
                || m.contains("nrw") || m.contains("rw2") || m.contains("pef")
                || m.contains("srw") || m.contains("arw") || m.contains("cr2")
                || m.contains("nef") || m.contains("orf")) {
            return true;
        }
        return false;
    }

    /** 判断这个 mime 是否有机会解出来 */
    public static boolean isLikelySupported(String mime) {
        if (mime == null || mime.isEmpty()) {
            return true;
        }
        String m = mime.toLowerCase();
        return m.startsWith("image/");
    }

    /** 用来显示"暂不支持"时给出的友好名称 */
    public static String formatLabel(String mime) {
        if (mime == null || mime.isEmpty()) {
            return "未知格式";
        }
        String m = mime.toLowerCase();
        if (m.contains("tiff")) {
            return "TIFF";
        }
        if (m.contains("x-adobe-dng") || m.contains("raw")) {
            return "RAW";
        }
        if (m.contains("photoshop") || m.contains("psd")) {
            return "PSD";
        }
        if (m.contains("svg")) {
            return "SVG";
        }
        int i = m.indexOf('/');
        return (i > 0 ? m.substring(i + 1) : m).toUpperCase();
    }

    // ------------------------------------------------------------------ 视频封面

    /**
     * 视频的第一帧封面。优先用系统缩略图(Q+ 的 loadThumbnail),
     * 老系统退到 MediaStore.Video.Thumbnails。都拿不到就返回 null(格子显示占位)。
     */
    public static Bitmap videoThumb(Context c, Uri uri, int tw, int th) {
        ContentResolver cr = c.getContentResolver();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Bitmap b = cr.loadThumbnail(uri, new Size(Math.max(1, tw), Math.max(1, th)), null);
                if (b != null) {
                    return b;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            long id = android.content.ContentUris.parseId(uri);
            Bitmap b = android.provider.MediaStore.Video.Thumbnails.getThumbnail(
                    cr, id, android.provider.MediaStore.Video.Thumbnails.MINI_KIND, null);
            if (b != null) {
                return b;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ 静态图

    /**
     * 看图用:**直接按原图解码**,不碰系统缩略图缓存
     * (loadThumbnail 给的是几百像素的小图,放大后一片糊,这就是之前"点开还是缩略图"的原因)。
     *
     * 只有像素数超过 maxPixels 时才整体降一档,纯粹为了不 OOM,不做任何插值/锐化。
     */
    public static Bitmap viewImage(Context c, ImageItem it, long maxPixels) {
        if (it == null) {
            return null;
        }
        ContentResolver cr = c.getContentResolver();
        if (it.mime != null && it.mime.startsWith("video/")) {
            int side = (int) Math.max(256, Math.sqrt((double) maxPixels));
            return videoThumb(c, it.uri(), side, side);
        }
        if (isAnimated(it.mime)) {
            return null;   // 动图走 animatedDrawable
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(cr, it.uri());
                final long cap = Math.max(1L, maxPixels);
                Bitmap b = ImageDecoder.decodeBitmap(src,
                        new ImageDecoder.OnHeaderDecodedListener() {
                            @Override
                            public void onHeaderDecoded(ImageDecoder d, ImageDecoder.ImageInfo info,
                                                        ImageDecoder.Source source) {
                                int w = info.getSize().getWidth();
                                int h = info.getSize().getHeight();
                                long px = (long) w * h;
                                if (px > cap) {
                                    float k = (float) Math.sqrt((double) cap / (double) px);
                                    d.setTargetSize(Math.max(1, Math.round(w * k)),
                                            Math.max(1, Math.round(h * k)));
                                }
                                d.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
                            }
                        });
                if (b != null) {
                    return b;   // ImageDecoder 自己处理了 EXIF 方向
                }
            } catch (Throwable ignored) {
            }
        }
        Bitmap b = decodeByPixels(cr, it.uri(), maxPixels);
        return b == null ? null : applyExif(cr, it.uri(), b);
    }

    public static Bitmap image(Context c, long id, int tw, int th) {
        return image(c, ImageStore.uriOf(id), null, tw, th, false);
    }

    public static Bitmap image(Context c, ImageItem it, int tw, int th) {
        return image(c, it.uri(), it.mime, tw, th, false);
    }

    /** @param software true 时强制软件位图(裁剪/编辑要用,硬件位图不能读像素) */
    public static Bitmap image(Context c, Uri uri, String mime, int tw, int th, boolean software) {
        ContentResolver cr = c.getContentResolver();
        tw = Math.max(1, tw);
        th = Math.max(1, th);

        // 0) 视频:取一帧封面(系统视频缩略图,不解析视频流)
        if (mime != null && mime.startsWith("video/")) {
            return videoThumb(c, uri, tw, th);
        }

        // 1) 系统缩略图:网格场景最快(Q+)
        //
        // 但高像素照片(4800 万那种)系统可能直接把**内嵌的小缩略图**返回给你(160~320px),
        // 拿它去铺 340px 的格子就是一张糊图 —— 这就是"分辨率越高反而越糊"的原因。
        // 这里加一道判断:返回的图明显小于要求的长边,就扔掉,走下面的真实解码。
        if (Build.VERSION.SDK_INT >= 29 && !software && !isAnimated(mime)) {
            try {
                Bitmap b = cr.loadThumbnail(uri, new Size(tw, th), null);
                if (b != null) {
                    int want = Math.max(tw, th);
                    int got = Math.max(b.getWidth(), b.getHeight());
                    if (got * 10 >= want * 8) {     // 至少达到要求的 80%
                        return b;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 1b) Android 7/8:系统缩略图(小尺寸直接命中系统缓存,比解原图快得多)
        if (Build.VERSION.SDK_INT < 28 && !software && tw <= 640 && !isAnimated(mime)) {
            try {
                long id = android.content.ContentUris.parseId(uri);
                Bitmap b = android.provider.MediaStore.Images.Thumbnails.getThumbnail(
                        cr, id, android.provider.MediaStore.Images.Thumbnails.MINI_KIND, null);
                if (b != null) {
                    return b;
                }
            } catch (Throwable ignored) {
            }
        }

        // 2) ImageDecoder:格式支持最广(P+),支持 HEIF/AVIF/动图首帧,自动采样
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(cr, uri);
                final int fw = tw, fh = th;
                final boolean sw = software;
                return ImageDecoder.decodeBitmap(src, new ImageDecoder.OnHeaderDecodedListener() {
                    @Override
                    public void onHeaderDecoded(ImageDecoder decoder, ImageDecoder.ImageInfo info,
                                                ImageDecoder.Source source) {
                        int w = info.getSize().getWidth();
                        int h = info.getSize().getHeight();
                        if (w > 0 && h > 0) {
                            float s = Math.min((float) fw / w, (float) fh / h);
                            if (s < 1f) {
                                decoder.setTargetSize(Math.max(1, (int) (w * s)),
                                        Math.max(1, (int) (h * s)));
                            }
                        }
                        if (sw) {
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        }
                        decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
                        decoder.setMutableRequired(false);
                    }
                });
            } catch (Throwable ignored) {
            }
        }

        // 3) 系统缩略图兜底(例如 HEIF 在 P 之前的设备)
        if (Build.VERSION.SDK_INT >= 29 && !software) {
            try {
                Bitmap b = cr.loadThumbnail(uri, new Size(tw, th), null);
                if (b != null) {
                    return b;
                }
            } catch (Throwable ignored) {
            }
        }

        // 4) BitmapFactory + 手动 EXIF 旋转
        Bitmap b = decodeByFactory(cr, uri, tw, th);
        if (b == null) {
            return null;
        }
        return applyExif(cr, uri, b);
    }

    /** 兜底走 BitmapFactory:只按像素总数决定要不要降档,不按目标宽高 */
    private static Bitmap decodeByPixels(ContentResolver cr, Uri uri, long maxPixels) {
        InputStream in = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            in = cr.openInputStream(uri);
            BitmapFactory.decodeStream(in, null, o);
            close(in);
            if (o.outWidth <= 0 || o.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            while ((double) o.outWidth / sample * (o.outHeight / (double) sample) > maxPixels) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            in = cr.openInputStream(uri);
            return BitmapFactory.decodeStream(in, null, o2);
        } catch (Throwable t) {
            return null;
        } finally {
            close(in);
        }
    }

    private static Bitmap decodeByFactory(ContentResolver cr, Uri uri, int tw, int th) {
        InputStream in = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            in = cr.openInputStream(uri);
            BitmapFactory.decodeStream(in, null, o);
            close(in);
            if (o.outWidth <= 0 || o.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            while (o.outWidth / (sample * 2) >= tw && o.outHeight / (sample * 2) >= th) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            in = cr.openInputStream(uri);
            return BitmapFactory.decodeStream(in, null, o2);
        } catch (Throwable t) {
            return null;
        } finally {
            close(in);
        }
    }

    private static Bitmap applyExif(ContentResolver cr, Uri uri, Bitmap src) {
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            ExifInterface exif = new ExifInterface(in);
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            Matrix m = new Matrix();
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    m.postRotate(90);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    m.postRotate(180);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    m.postRotate(270);
                    break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                    m.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                    m.postScale(1, -1);
                    break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    m.postRotate(90);
                    m.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    m.postRotate(270);
                    m.postScale(-1, 1);
                    break;
                default:
                    return src;
            }
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) {
                src.recycle();
            }
            return out;
        } catch (Throwable t) {
            return src;
        } finally {
            close(in);
        }
    }

    private static void close(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 动图

    /** GIF / 动态 WebP:返回可播放的 Drawable,不支持时返回 null */
    public static Drawable animatedDrawable(Context c, ImageItem it, int tw, int th) {
        if (Build.VERSION.SDK_INT < 28 || it == null || !isAnimated(it.mime)) {
            return null;
        }
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(c.getContentResolver(), it.uri());
            Drawable d = ImageDecoder.decodeDrawable(src, new ImageDecoder.OnHeaderDecodedListener() {
                @Override
                public void onHeaderDecoded(ImageDecoder decoder, ImageDecoder.ImageInfo info,
                                            ImageDecoder.Source source) {
                    decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
                }
            });
            if (d instanceof AnimatedImageDrawable) {
                AnimatedImageDrawable a = (AnimatedImageDrawable) d;
                a.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                return a;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}

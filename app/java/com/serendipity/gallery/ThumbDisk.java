package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.StatFs;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Comparator;

/**
 * 缩略图的**磁盘**缓存 —— 相册再大,第二次打开也是"零解码"。
 *
 * 几条规矩:
 *  1. 只写进 `cacheDir/thumbs`,**绝不碰相册目录**(免得被媒体库当成新照片扫出来)。
 *  2. 文件名就是 `i12345_360x360.w`:媒体 id + 尺寸档,天然唯一,不用算哈希。
 *  3. 平时**不限制**大小(用户存储很大,缓存越大滑得越顺),只有在
 *     **空闲空间低于 5GB** 时才自动删掉最旧的一半。手动清理永远可用。
 *  4. 淘汰按"最后修改时间",而且读一次会顺手 touch 一下(7 天以上才 touch 一次,
 *     避免每帧都写文件属性),所以常看的照片不会被误删。
 */
public final class ThumbDisk {

    private static final String DIR = "thumbs";
    /** 空闲空间低于这个值才开始自动腾地方 */
    private static final long LOW_SPACE = 5L * 1024 * 1024 * 1024;
    private static final long TOUCH_AFTER = 7L * 24 * 3600 * 1000;

    private static boolean pruned;

    private ThumbDisk() {
    }

    static File dir(Context c) {
        File d = new File(c.getCacheDir(), DIR);
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    static File file(Context c, String key) {
        return new File(dir(c), key.replace('@', '_') + ".w");
    }

    /** 读缓存;读不出来(损坏)顺手删掉,让它重新生成 */
    static Bitmap read(File f) {
        if (f == null || !f.isFile() || f.length() <= 0) {
            return null;
        }
        Bitmap b = null;
        try {
            b = BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Throwable ignored) {
        }
        if (b == null) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
            return null;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - f.lastModified() > TOUCH_AFTER) {
                f.setLastModified(now);
            }
        } catch (Throwable ignored) {
        }
        return b;
    }

    static void write(File f, Bitmap b) {
        if (f == null || b == null) {
            return;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f);
            Bitmap.CompressFormat fmt;
            if (b.hasAlpha()) {
                fmt = Bitmap.CompressFormat.PNG;
            } else if (Build.VERSION.SDK_INT >= 30) {
                fmt = Bitmap.CompressFormat.WEBP_LOSSY;
            } else {
                fmt = Bitmap.CompressFormat.WEBP;
            }
            b.compress(fmt, 88, out);
        } catch (Throwable ignored) {
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 用量 / 清理

    public static long size(Context c) {
        long n = 0;
        File[] fs = dir(c).listFiles();
        if (fs != null) {
            for (File f : fs) {
                n += f.length();
            }
        }
        return n;
    }

    public static void clear(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 每次启动最多跑一次的后台维护:只在空间紧张时才动手 */
    static void pruneOnce(final Context c) {
        synchronized (ThumbDisk.class) {
            if (pruned) {
                return;
            }
            pruned = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = dir(c);
                    File[] fs = dir.listFiles();
                    if (fs == null || fs.length == 0) {
                        return;
                    }
                    long free = new StatFs(dir.getAbsolutePath()).getAvailableBytes();
                    if (free > LOW_SPACE) {
                        return;      // 空间够,一个字节都不动
                    }
                    Arrays.sort(fs, new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
                    long total = 0;
                    for (File f : fs) {
                        total += f.length();
                    }
                    long target = total / 2;
                    long freed = 0;
                    for (File f : fs) {
                        if (freed >= target) {
                            break;
                        }
                        long n = f.length();
                        if (f.delete()) {
                            freed += n;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "serendipity-thumb-prune");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
}

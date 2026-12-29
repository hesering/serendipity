package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 缩略图加载器。
 *
 * 三条规则决定了"相册再多也不卡":
 *  1. 请求走"后进先出"的优先队列 —— 用户手指当前所在的那几行永远最先出图,
 *     快速滑动时不会再去解码已经划过去的图片。
 *  2. 结果带请求标签,View 被复用/回收后旧结果直接丢弃,不会错位也不会浪费绘制。
 *  3. 内存 LRU 缓存按 maxMemory/6 控制,再叠一层**自己的磁盘缓存**(ThumbDisk),
 *     来回切换相册、甚至杀掉进程重开,都是零解码。
 */
public class ThumbLoader {

    private static ThumbLoader sInstance;

    public static synchronized ThumbLoader get(Context c) {
        if (sInstance == null) {
            sInstance = new ThumbLoader(c.getApplicationContext());
        }
        return sInstance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache;
    private final ThreadPoolExecutor pool;
    private final AtomicLong seq = new AtomicLong();

    private ThumbLoader(Context c) {
        app = c;
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        int cacheKb = Math.max(16 * 1024, maxKb / 6);
        cache = new LruCache<String, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };

        PriorityBlockingQueue<Runnable> queue = new PriorityBlockingQueue<Runnable>();
        int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
        pool = new ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS, queue,
                new ThreadFactory() {
                    private int n = 0;

                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "serendipity-thumb-" + (n++));
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        t.setDaemon(true);
                        return t;
                    }
                });
        pool.allowCoreThreadTimeOut(true);
        ThumbDisk.pruneOnce(app);   // 空间紧张时才腾地方,平时不动
    }

    public Bitmap peek(ImageItem item, int w, int h) {
        return cache.get(key(item, w, h));
    }

    /** 缓存键带上 i/v 前缀 —— 图片和视频的 MediaStore id 会重复,不能只用 id */
    private static String key(ImageItem item, int w, int h) {
        return item.key() + "@" + w + "x" + h;
    }

    public void clearMemory() {
        cache.evictAll();
    }

    /**
     * 给 ImageView 加载缩略图。view 上会挂一个请求标签,复用时旧请求自动作废。
     */
    public void load(final RoundedThumbView view, final ImageItem item, final int w, final int h) {
        if (item == null || w <= 0 || h <= 0) {
            view.setImage(null);
            return;
        }
        final String k = key(item, w, h);
        Bitmap hit = cache.get(k);
        if (hit != null && !hit.isRecycled()) {
            view.setTag(null);
            view.setImage(hit);
            return;
        }
        view.setImage(null);
        final Req req = new Req(item, w, h, view, seq.incrementAndGet());
        view.setTag(req);
        try {
            pool.execute(req);
        } catch (Throwable ignored) {
        }
    }

    /** 真实请求:order 越大越优先 —— 最新发起的(屏幕上正在看的)排最前 */
    private final class Req extends Task {
        final ImageItem item;
        final int w, h;
        final RoundedThumbView view;

        Req(ImageItem item, int w, int h, RoundedThumbView view, long order) {
            super(order);
            this.item = item;
            this.w = w;
            this.h = h;
            this.view = view;
        }

        @Override
        public void run() {
            if (view.getTag() != this) {
                return;
            }
            final Bitmap bmp;
            try {
                bmp = decode(item, w, h);
            } catch (Throwable t) {
                return;   // 某一张图解码炸了,不能让整个 App 退出
            }
            if (bmp == null) {
                if (Decoder.likelyUnsupported(item.mime)) {
                    final String label = Decoder.formatLabel(item.mime);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (view.getTag() == Req.this) {
                                view.setPlaceholderText(label);
                            }
                        }
                    });
                }
                return;
            }
            cache.put(key(item, w, h), bmp);
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (view.getTag() == Req.this) {
                        view.setTag(null);
                        view.setImage(bmp);
                    }
                }
            });
        }
    }

    private Bitmap decode(ImageItem item, int w, int h) {
        File f = ThumbDisk.file(app, key(item, w, h));
        Bitmap cached = ThumbDisk.read(f);
        if (cached != null) {
            return cached;          // 磁盘命中:一次文件读,不解码
        }
        Bitmap b = Decoder.image(app, item, w, h);
        if (b != null) {
            ThumbDisk.write(f, b);
        }
        return b;
    }

    /** 磁盘缓存占用(存储与缓存页要用) */
    public long diskSize() {
        return ThumbDisk.size(app);
    }

    /** 清掉磁盘缓存(内存里那份也一起清,免得数字变了画面没变) */
    public void clearDisk() {
        ThumbDisk.clear(app);
        cache.evictAll();
    }

    /** 所有任务的共同部分:只比 order,order 越大越靠前 */
    private abstract class Task implements Runnable, Comparable<Task> {
        final long order;

        Task(long order) {
            this.order = order;
        }

        @Override
        public int compareTo(Task o) {
            return o.order < order ? -1 : (o.order > order ? 1 : 0);
        }
    }


}

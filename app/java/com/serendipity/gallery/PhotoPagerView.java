package com.serendipity.gallery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.view.animation.DecelerateInterpolator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 大图左右翻页容器。
 *
 * 只创建 3 个 ZoomImageView(前/当前/后)并在翻页后"轮换复用",
 * 无论相册里有 500 张还是 5 万张,内存里永远只有 3 张大图,
 * 也不会出现 ViewPager 那种一次性建 N 页的卡顿。
 */
public class PhotoPagerView extends FrameLayout {

    public interface Source {
        int count();

        ImageItem itemAt(int i);
    }

    public interface OnPageChange {
        void onPageChanged(int index, int count);
    }

    private ZoomImageView prev, cur, next;
    private Source source;
    private int index = 0;
    private int pageW = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private long generation = 0;

    private final int slop;
    /** 左右各留这么多像素给系统的返回手势,不要抢 */
    private final int edgeZone;
    private float downX, downY;
    private boolean dragging;
    private boolean fromEdge;
    private VelocityTracker velocity;
    private ValueAnimator anim;
    /** 预载的"再下一张/上一张"(低一档分辨率)。只留 2 张,滑过去先出画面再补清晰 */
    private final java.util.LinkedHashMap<String, Bitmap> ahead =
            new java.util.LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> e) {
                    return size() > 2;
                }
            };
    private OnPageChange onPageChange;

    public PhotoPagerView(Context c) {
        super(c);
        setBackgroundColor(0xFF000000);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        edgeZone = Math.max(slop * 3, (int) (24 * c.getResources().getDisplayMetrics().density));
        prev = new ZoomImageView(c);
        cur = new ZoomImageView(c);
        next = new ZoomImageView(c);
        addView(prev, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(cur, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(next, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        ZoomImageView.TapListener tap = new ZoomImageView.TapListener() {
            @Override
            public void onTap() {
                if (tapListener != null) {
                    tapListener.onTap();
                }
            }
        };
        prev.setTapListener(tap);
        cur.setTapListener(tap);
        next.setTapListener(tap);
    }

    private ZoomImageView.TapListener tapListener;

    public void setTapListener(ZoomImageView.TapListener l) {
        tapListener = l;
    }

    public void setOnPageChange(OnPageChange l) {
        onPageChange = l;
    }

    public int getIndex() {
        return index;
    }

    /** 供外部(比如视频页)直接翻下一页 */
    public void goNext() {
        if (source != null && index < source.count() - 1) {
            goTo(index + 1, -1f);
        }
    }

    public void goPrev() {
        if (index > 0) {
            goTo(index - 1, 1f);
        }
    }

    public ImageItem current() {
        if (source == null || index < 0 || index >= source.count()) {
            return null;
        }
        return source.itemAt(index);
    }

    public void setSource(Source s, int startIndex) {
        source = s;
        index = Math.max(0, Math.min(startIndex, s == null ? 0 : Math.max(0, s.count() - 1)));
        generation++;
        bind();
    }

    private void bind() {
        setSlot(prev, index - 1);
        setSlot(cur, index, true);
        setSlot(next, index + 1);
        prefetchAhead();
        layoutSlots(0);
        if (onPageChange != null) {
            try {
                onPageChange.onPageChanged(index, source == null ? 0 : source.count());
            } catch (Throwable ignored) {
            }
        }
    }

    private void setSlot(ZoomImageView v, int i) {
        setSlot(v, i, false);
    }

    /**
     * @param full true 表示这是当前页,直接按**原图**解码;前后两页只做小图预读,
     *             省内存也省时间,等翻过去了再补原图(见 ensureFull)。
     */
    private void setSlot(ZoomImageView v, int i, boolean full) {
        if (source == null || i < 0 || i >= source.count()) {
            v.setTag(null);
            v.setImage(null);
            v.setVisibility(INVISIBLE);
            return;
        }
        v.setVisibility(VISIBLE);
        final String key = source.itemAt(i).key();
        if (key.equals(v.getTag())) {
            return; // 已经是对应的图,不做任何重新解码 —— 翻页零闪烁
        }
        v.setTag(key);
        v.setImage(null);
        loadInto(v, key, i, full);
    }

    /**
     * 当前页(原图)的像素上限。
     *
     * 1200 万像素 = 4000x3000,这是绝大多数手机照片的原生尺寸,1:1 解出来就是原图;
     * 再往上(4800 万那种)一张 ARGB_8888 就要 100MB+,会把内存撑爆 —— 所以封在 12.5MP。
     * 12.5MP 在手机屏幕上放大到 500% 也远远够看,不是"缩略图"那种糊。
     */
    private static final long FULL_PIXELS = 12500L * 1000;
    /** 前后两页预读用的像素上限 */
    private static final long PREVIEW_PIXELS = 3L * 1000 * 1000;
    /** 当前页已经按原图解出来的那张的 key */
    private String fullKey;
    /** 正在解原图的 key,避免同一张重复解 */
    private String pendingFull;

    /** 当前页如果是"预读小图",悄悄换成原图(位置缩放都不变,看不出来) */
    private void ensureFull(final ZoomImageView v) {
        if (source == null || index < 0 || index >= source.count()) {
            return;
        }
        final String key = source.itemAt(index).key();
        if (key.equals(fullKey) || key.equals(pendingFull)) {
            return;
        }
        pendingFull = key;
        final ImageItem item = source.itemAt(index);
        final long gen = generation;
        exec.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap b;
                try {
                    b = Decoder.viewImage(getContext(), item, FULL_PIXELS);
                } catch (Throwable t) {
                    return;
                }
                if (b == null) {
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation || !key.equals(v.getTag())) {
                            return;
                        }
                        fullKey = key;
                        pendingFull = null;
                        v.upgradeTo(b);
                    }
                });
            }
        });
    }

    private void loadInto(final ZoomImageView v, final String key, final int i, final boolean full) {
        final ImageItem item = source.itemAt(i);
        final long gen = generation;
        // 预载过的先顶上:第一帧立刻有画面
        Bitmap quick;
        synchronized (ahead) {
            quick = ahead.get(key);
        }
        if (quick != null && !quick.isRecycled()) {
            final Bitmap q = quick;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != generation || !key.equals(v.getTag())) {
                        return;
                    }
                    v.setImage(q);
                }
            });
            if (!full) {
                return;          // 不是当前页,预览级就够了
            }
        }
        final int w = getWidth() > 0 ? getWidth() : 1080;
        final int h = getHeight() > 0 ? getHeight() : 1920;
        if (full) {
            fullKey = key;
        }
        exec.execute(new Runnable() {
            @Override
            public void run() {
                // 动图优先(GIF / 动态 WebP),其余按静态图解码
                final Drawable animated;
                final Bitmap b;
                try {
                    animated = Decoder.animatedDrawable(getContext(), item, w, h);
                    // 看图就按原图解,不走系统缩略图缓存(那个只有几百像素,放大了全是糊的)
                    b = animated == null
                            ? Decoder.viewImage(getContext(), item, full ? FULL_PIXELS : PREVIEW_PIXELS)
                            : null;
                } catch (Throwable t) {
                    return;   // 解码失败:保持占位,不要让进程挂掉
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation || !key.equals(v.getTag())) {
                            return;
                        }
                        if (animated != null) {
                            v.setAnimatedImage(animated);
                        } else if (b != null) {
                            v.setImage(b);
                        } else {
                            v.setEmpty("暂不支持 " + Decoder.formatLabel(item.mime));
                        }
                    }
                });
            }
        });
    }

    /**
     * 预载"再下一张 / 再上一张"(index ± 2)。
     *
     * 已经有的前/后两张是独立的 ZoomImageView;这里额外往一张小表里塞两张低分辨率的,
     * 这样连划两下的时候第一帧立刻就有东西,不会先黑一下再蹦出来。
     * 分辨率只有预览的一半(约 1.5MP),所以两张也就 10MB 出头。
     */
    private void prefetchAhead() {
        if (source == null || exec == null) {
            return;
        }
        final int total = source.count();
        for (int d = -2; d <= 2; d += 4) {
            final int i = index + d;
            if (i < 0 || i >= total) {
                continue;
            }
            final ImageItem it = source.itemAt(i);
            if (it == null || it.isVideo) {
                continue;
            }
            final String k = it.key();
            synchronized (ahead) {
                if (ahead.containsKey(k)) {
                    continue;
                }
            }
            try {
                exec.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Bitmap b = Decoder.viewImage(getContext(), it, PREVIEW_PIXELS / 2);
                            if (b != null) {
                                synchronized (ahead) {
                                    ahead.put(k, b);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private void layoutSlots(float offset) {
        cur.setTranslationX(offset);
        prev.setTranslationX(offset - pageW);
        next.setTranslationX(offset + pageW);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        pageW = Math.max(1, w);
        layoutSlots(0);
        if (ow <= 0) {
            return;   // 首次布局,setSource() 已经绑过了
        }
        // 只有"宽度"真的变了(旋转 / 分屏)才按新尺寸重新解码。
        // 隐藏状态栏会让高度变几十像素,这种变化不该触发重新绑定 ——
        // 否则每次自动隐藏界面都会重新 bind 一次,顺带把正在播放的视频打断。
        if (Math.abs(w - ow) <= 2) {
            return;
        }
        generation++;
        cur.setTag(null);
        prev.setTag(null);
        next.setTag(null);
        bind();
    }

    private void goTo(int newIndex, float fromOffset) {
        final int target = newIndex;
        final float to = fromOffset > 0 ? pageW : -pageW;
        if (anim != null) {
            anim.cancel();
        }
        anim = ValueAnimator.ofFloat(fromOffset, to);
        anim.setDuration(200);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                layoutSlots((Float) a.getAnimatedValue());
            }
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean canceled;

            @Override
            public void onAnimationCancel(android.animation.Animator a) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                if (canceled) {
                    return;
                }
                commit(target);
            }
        });
        anim.start();
    }

    private void commit(int target) {
        index = target;
        if (onPageChange != null) {
            onPageChange.onPageChanged(index, source == null ? 0 : source.count());
        }
        // 轮换 View:翻进屏幕的那张图已经落在某个大图 View 里了,
        // 交换引用后它就是新的 cur,于是松开手指的一瞬间不需要任何重新解码。
        ZoomImageView a = prev;
        prev = cur;
        cur = next;
        next = a;
        setSlot(prev, index - 1);
        setSlot(next, index + 1);
        layoutSlots(0);
        cur.resetZoom();
        // 翻进来的这一页之前只是小图预读,现在补上原图(原位替换,看不出变化)
        ensureFull(cur);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                dragging = false;
                fromEdge = downX < edgeZone || downX > getWidth() - edgeZone;
                stopAnim();
                if (velocity != null) {
                    velocity.recycle();
                }
                velocity = VelocityTracker.obtain();
                velocity.addMovement(e);
                return false;
            case MotionEvent.ACTION_MOVE:
                if (cur.isZoomed()) {
                    return false;
                }
                if (fromEdge) {
                    return false;   // 从边缘起手的滑动交给系统(返回手势)
                }
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    dragging = true;
                    if (velocity != null) {
                        velocity.addMovement(e);
                    }
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (velocity == null) {
            velocity = VelocityTracker.obtain();
        }
        velocity.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                stopAnim();
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (fromEdge) {
                    return false;
                }
                float off = e.getX() - downX;
                int n = source == null ? 0 : source.count();
                boolean canPrev = index > 0;
                boolean canNext = index < n - 1;
                if ((off > 0 && !canPrev) || (off < 0 && !canNext)) {
                    off *= 0.35f; // 到头了给一点阻尼感
                }
                layoutSlots(off);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                velocity.computeCurrentVelocity(1000);
                float vx = velocity.getXVelocity();
                float off = e.getX() - downX;
                int n = source == null ? 0 : source.count();
                if (off < -pageW / 3f || (off < -slop && vx < -600 && index < n - 1)) {
                    if (index < n - 1) {
                        goTo(index + 1, off);
                        return true;
                    }
                } else if (off > pageW / 3f || (off > slop && vx > 600 && index > 0)) {
                    if (index > 0) {
                        goTo(index - 1, off);
                        return true;
                    }
                }
                settleBack(off);
                return true;
            }
            default:
                return true;
        }
    }

    private void settleBack(float off) {
        if (anim != null) {
            anim.cancel();
        }
        anim = ValueAnimator.ofFloat(off, 0f);
        anim.setDuration(180);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                layoutSlots((Float) a.getAnimatedValue());
            }
        });
        anim.start();
    }

    private void stopAnim() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }
}

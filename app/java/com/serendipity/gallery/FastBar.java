package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

/**
 * 相册里的快速滚动条。
 *
 * 默认**不出现** —— 只有"快速滑动"(每秒划过两屏以上)时才淡入,
 * 手指停下 0.9 秒后自己淡出。拖动条子的上下可以直接跳到任何位置,
 * 旁边跟着显示当前月份。
 *
 * 两条纪律(否则就是给 Fossify 那种卡顿添砖加瓦):
 *  1. onDraw 里**不分配对象** —— 画笔、矩形都是字段,文字只在月份变了才重新取
 *  2. 隐藏时是 INVISIBLE,不参与命中测试,绝不会挡住缩略图的点击
 */
public class FastBar extends View {

    public interface Host {
        int count();

        int firstVisible();

        void jumpTo(int position);
    }

    private static final int HIDE_AFTER_MS = 900;
    private static final int FADE_IN_MS = 120;
    private static final int FADE_OUT_MS = 180;
    /** 判定"快速滑动":每秒划过的项数 > max(6, 一屏可见数 * 2) */
    private static final float FAST_MULTIPLIER = 2f;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final Host host;
    private final float density;
    private final int trackW;
    private final int touchW;
    private final int padV;
    private final int minThumb;
    private final int radius;

    private boolean shown;
    private boolean dragging;
    private int lastVisible = 1;
    private int lastPos = -1;

    /** 测速用的窗口 */
    private long winStart;
    private int winFirst;

    private final Runnable hideTask = new Runnable() {
        @Override
        public void run() {
            if (!dragging) {
                hideNow();
            }
        }
    };

    public FastBar(Context c, Host h) {
        super(c);
        host = h;
        density = c.getResources().getDisplayMetrics().density;
        trackW = Math.max(2, Math.round(3 * density));
        touchW = Math.round(34 * density);
        padV = Math.round(18 * density);
        minThumb = Math.round(40 * density);
        radius = Math.round(4 * density);

        trackPaint.setColor(0x38FFFFFF);
        thumbPaint.setColor(Ui.ACCENT);

        setVisibility(INVISIBLE);
        setAlpha(0f);
        setWillNotDraw(false);
    }

    // ------------------------------------------------------------------ 外部调用

    /** 网格滚了一下。自己判断"算不算快",快就露脸 */
    public void onGridScrolled(int first, int visible, int total) {
        if (visible > 0) {
            lastVisible = visible;
        }
        long now = SystemClock.uptimeMillis();
        if (winStart == 0) {
            winStart = now;
            winFirst = first;
        }
        long dt = now - winStart;
        if (dt >= 180) {
            float speed = Math.abs(first - winFirst) * 1000f / dt;   // 每秒划过几项
            float threshold = Math.max(6f, visible * FAST_MULTIPLIER);
            if (speed > threshold) {
                showNow();
            } else if (shown && !dragging) {
                scheduleHide();
            }
            winStart = now;
            winFirst = first;
        }
        if (shown) {
            invalidate();
        }
    }

    /** 手指开始滑(还没到"快"的程度)时把计时窗口清掉,免得用旧数据误判 */
    public void onScrollStateIdle() {
        winStart = 0;
    }

    // ------------------------------------------------------------------ 显示 / 隐藏

    private void showNow() {
        removeCallbacks(hideTask);
        if (!shown) {
            shown = true;
            setVisibility(VISIBLE);
            animate().cancel();
            setAlpha(0f);
            animate().alpha(1f).setDuration(FADE_IN_MS).start();
        }
        postDelayed(hideTask, HIDE_AFTER_MS);
        invalidate();
    }

    private void scheduleHide() {
        removeCallbacks(hideTask);
        postDelayed(hideTask, HIDE_AFTER_MS);
    }

    private void hideNow() {
        if (!shown || dragging) {
            return;
        }
        shown = false;
        animate().cancel();
        animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (!shown) {
                    setVisibility(INVISIBLE);
                }
            }
        }).start();
    }

    // ------------------------------------------------------------------ 触摸

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (host == null) {
            return false;
        }
        // 只有右侧那一条(touchW)算数,左边留给缩略图
        if (e.getX() < getWidth() - touchW) {
            return false;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                removeCallbacks(hideTask);
                if (!shown) {
                    showNow();
                }
                jumpToY(e.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                jumpToY(e.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                scheduleHide();
                return true;
            default:
                return true;
        }
    }

    private void jumpToY(float y) {
        int total = host.count();
        if (total <= 1) {
            return;
        }
        float top = padV;
        float bottom = getHeight() - padV;
        float trackH = Math.max(1f, bottom - top);
        float frac = (y - top) / trackH;
        if (frac < 0f) {
            frac = 0f;
        }
        if (frac > 1f) {
            frac = 1f;
        }
        int pos = Math.round(frac * (total - 1));
        if (pos != lastPos) {
            lastPos = pos;
            host.jumpTo(pos);
            invalidate();
        }
    }

    // ------------------------------------------------------------------ 画

    @Override
    protected void onDraw(Canvas canvas) {
        int total = host.count();
        if (total <= 0) {
            return;
        }
        int first = host.firstVisible();
        if (first < 0) {
            first = 0;
        }
        float top = padV;
        float bottom = getHeight() - padV;
        float trackH = bottom - top;
        if (trackH <= 0) {
            return;
        }
        float x2 = getWidth() - Math.round(6 * density);
        float x1 = x2 - trackW;

        // 轨道
        rect.set(x1, top, x2, bottom);
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint);

        // 滑块长度按"一屏能显示的比例",位置按当前第一项
        float thumbH = trackH * Math.min(1f, (float) lastVisible / (float) Math.max(1, total));
        if (thumbH < minThumb) {
            thumbH = Math.min(minThumb, trackH);
        }
        float frac = total <= 1 ? 0f : (float) first / (float) (total - 1);
        float thumbTop = top + (trackH - thumbH) * frac;
        if (thumbTop < top) {
            thumbTop = top;
        }
        if (thumbTop + thumbH > bottom) {
            thumbTop = bottom - thumbH;
        }
        rect.set(x1 - Math.round(1 * density), thumbTop, x2 + Math.round(1 * density), thumbTop + thumbH);
        canvas.drawRoundRect(rect, radius, radius, thumbPaint);

    }
}

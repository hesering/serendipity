package com.serendipity.gallery;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

/**
 * 单张大图查看控件。
 *  - 双击放大/还原、双指缩放、放大后拖动、越界回弹
 *  - 支持 GIF / 动态 WebP(走系统 AnimatedImageDrawable,自动播放)
 *  - 解不出来的格式显示"暂不支持",不崩
 */
public class ZoomImageView extends View {

    public interface TapListener {
        void onTap();
    }

    private Bitmap bmp;
    private Drawable anim;          // 动图
    private String emptyText;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();

    private float s = 1f;
    private float s0 = 1f;
    private float tx = 0f, ty = 0f;
    /** 最大放大倍数(相对"适应屏幕"的基准):5x = 500% */
    private final float maxZoom = 5f;

    private final ScaleGestureDetector scaleDet;
    /** 单击判定:移动小于 slop 且时间够短,而且整个过程只有一根手指 */
    private int slopPx = 16;
    private float downX, downY;
    private boolean multiTouch;
    private long downAt;
    private TapListener tapListener;

    private ValueAnimator animator;
    private float lastX, lastY;

    public ZoomImageView(Context c) {
        super(c);
        setBackgroundColor(0xFF000000);
        textPaint.setColor(0xFF6A6A76);
        textPaint.setTextSize(Ui.dpf(c, 14));
        textPaint.setTextAlign(Paint.Align.CENTER);

        scaleDet = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                stopAnim();
                return hasImage();
            }

            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (!hasImage() || s <= 0) {
                    return false;
                }
                float ns = Math.max(s0, Math.min(s0 * maxZoom, s * detector.getScaleFactor()));
                float fx = detector.getFocusX(), fy = detector.getFocusY();
                tx = fx - (fx - tx) * (ns / s);
                ty = fy - (fy - ty) * (ns / s);
                s = ns;
                clamp();
                invalidate();
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector detector) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
        });

        slopPx = ViewConfiguration.get(c).getScaledTouchSlop();
    }

    public void setTapListener(TapListener l) {
        tapListener = l;
    }

    private boolean hasImage() {
        return (bmp != null && !bmp.isRecycled()) || anim != null;
    }

    private int imgW() {
        if (bmp != null) {
            return bmp.getWidth();
        }
        return anim == null ? 0 : Math.max(1, anim.getIntrinsicWidth());
    }

    private int imgH() {
        if (bmp != null) {
            return bmp.getHeight();
        }
        return anim == null ? 0 : Math.max(1, anim.getIntrinsicHeight());
    }

    /** 把当前图换成同一张的高清版,缩放倍数和位置保持不动(不会"跳一下") */
    public void upgradeTo(Bitmap b) {
        if (b == null || bmp == null || b == bmp || getWidth() == 0 || getHeight() == 0) {
            return;
        }
        int vw = getWidth(), vh = getHeight();
        float fx = 0.5f, fy = 0.5f, ratio = 1f;
        if (s > 0 && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
            // 屏幕中心现在落在图片的哪个相对位置
            fx = ((vw / 2f) - tx) / (s * bmp.getWidth());
            fy = ((vh / 2f) - ty) / (s * bmp.getHeight());
            ratio = s0 > 0 ? s / s0 : 1f;
        }
        bmp = b;
        computeFit();
        s = Math.max(s0, Math.min(s0 * maxZoom, s0 * ratio));
        tx = vw / 2f - fx * bmp.getWidth() * s;
        ty = vh / 2f - fy * bmp.getHeight() * s;
        clamp();
        invalidate();
    }

    public void setImage(Bitmap b) {
        stopAnimDrawable();
        clearDrawable();
        emptyText = null;
        bmp = b;
        computeFit();
        invalidate();
    }

    /** 动图 */
    public void setAnimatedImage(Drawable d) {
        stopAnimDrawable();
        bmp = null;
        emptyText = null;
        anim = d;
        if (d != null) {
            d.setCallback(this);
            if (d instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) d).start();
            }
        }
        computeFit();
        invalidate();
    }

    public void setEmpty(String text) {
        stopAnimDrawable();
        bmp = null;
        clearDrawable();
        emptyText = text;
        computeFit();
        invalidate();
    }

    public boolean isZoomed() {
        return s > s0 * 1.02f;
    }

    public void resetZoom() {
        computeFit();
        invalidate();
    }

    private void clearDrawable() {
        if (anim != null) {
            anim.setCallback(null);
            anim = null;
        }
    }

    private void stopAnimDrawable() {
        if (anim instanceof AnimatedImageDrawable) {
            try {
                ((AnimatedImageDrawable) anim).stop();
            } catch (Throwable ignored) {
            }
        }
    }

    private void computeFit() {
        int vw = getWidth(), vh = getHeight();
        int iw = imgW(), ih = imgH();
        if (iw <= 0 || ih <= 0 || vw == 0 || vh == 0) {
            s = 1f;
            s0 = 1f;
            tx = 0;
            ty = 0;
            return;
        }
        s0 = Math.min((float) vw / iw, (float) vh / ih);
        s = s0;
        tx = (vw - iw * s) / 2f;
        ty = (vh - ih * s) / 2f;
    }

    private void clamp() {
        int iw = imgW(), ih = imgH();
        if (iw <= 0 || ih <= 0) {
            return;
        }
        float vw = getWidth(), vh = getHeight();
        float bw = iw * s, bh = ih * s;
        if (bw <= vw) {
            tx = (vw - bw) / 2f;
        } else {
            tx = Math.min(0f, Math.max(vw - bw, tx));
        }
        if (bh <= vh) {
            ty = (vh - bh) / 2f;
        } else {
            ty = Math.min(0f, Math.max(vh - bh, ty));
        }
    }

    private void animateTo(final float targetScale, float focusX, float focusY) {
        stopAnim();
        final float startS = s, startTx = tx, startTy = ty;
        final float endTx = focusX - (focusX - tx) * (targetScale / s);
        final float endTy = focusY - (focusY - ty) * (targetScale / s);

        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                float f = (Float) a.getAnimatedValue();
                s = startS + (targetScale - startS) * f;
                tx = startTx + (endTx - startTx) * f;
                ty = startTy + (endTy - startTy) * f;
                clamp();
                invalidate();
            }
        });
        animator.start();
    }

    private void stopAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        computeFit();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (anim instanceof AnimatedImageDrawable) {
            ((AnimatedImageDrawable) anim).start();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimDrawable();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF000000);
        int iw = imgW(), ih = imgH();
        if (iw > 0 && ih > 0) {
            dst.set(tx, ty, tx + iw * s, ty + ih * s);
            if (bmp != null && !bmp.isRecycled()) {
                canvas.drawBitmap(bmp, null, dst, paint);
            } else if (anim != null) {
                anim.setBounds((int) dst.left, (int) dst.top, (int) dst.right, (int) dst.bottom);
                anim.draw(canvas);
            }
            return;
        }
        if (emptyText != null) {
            canvas.drawText(emptyText, getWidth() / 2f, getHeight() / 2f, textPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            stopAnim();
            lastX = e.getX();
            lastY = e.getY();
            downX = e.getX();
            downY = e.getY();
            downAt = System.currentTimeMillis();
            multiTouch = false;
        }
        scaleDet.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN:
                multiTouch = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDet.isInProgress()) {
                    if (s > s0 * 1.01f && hasImage()) {
                        tx += e.getX() - lastX;
                        ty += e.getY() - lastY;
                        clamp();
                        invalidate();
                    }
                    lastX = e.getX();
                    lastY = e.getY();
                }
                break;
            case MotionEvent.ACTION_UP:
                // 单击:立刻响应(以前走 GestureDetector 的 onSingleTapConfirmed,
                // 要等双击超时 ~300ms 才触发,现在没有双击了,不用再等)
                if (!multiTouch && hasImage()
                        && Math.abs(e.getX() - downX) < slopPx
                        && Math.abs(e.getY() - downY) < slopPx
                        && System.currentTimeMillis() - downAt < 500) {
                    if (tapListener != null) {
                        tapListener.onTap();
                    }
                }
                if (hasImage() && s <= s0 * 1.01f && s != s0) {
                    animateTo(s0, getWidth() / 2f, getHeight() / 2f);
                }
                lastX = e.getX();
                lastY = e.getY();
                break;
            case MotionEvent.ACTION_CANCEL:
                lastX = e.getX();
                lastY = e.getY();
                break;
            default:
                break;
        }
        return true;
    }
}

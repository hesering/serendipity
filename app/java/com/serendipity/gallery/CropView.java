package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** 裁剪框:拖动四角缩放、拖动内部整体平移,支持固定比例 */
public class CropView extends View {

    private static final int NONE = 0, TL = 1, TR = 2, BR = 3, BL = 4, MOVE = 5;

    private Bitmap bmp;
    private final RectF imgDst = new RectF();
    private final RectF crop = new RectF();
    private final RectF startCrop = new RectF();
    private final Rect clip = new Rect();

    private float aspect = 0f;   // 0 = 自由
    private int handle = NONE;
    private float downX, downY;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public CropView(Context c) {
        super(c);
        setBackgroundColor(0xFF000000);
        dim.setColor(0xA6000000);
        border.setColor(0xFFFFFFFF);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Ui.dpf(c, 1.2f));
        grid.setColor(0x40FFFFFF);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(Ui.dpf(c, 0.8f));
        handlePaint.setColor(0xFFFFFFFF);
        handlePaint.setStyle(Paint.Style.STROKE);
        handlePaint.setStrokeWidth(Ui.dpf(c, 3f));
        handlePaint.setStrokeCap(Paint.Cap.SQUARE);
    }

    public void setBitmap(Bitmap b) {
        bmp = b;
        requestLayout();
        layoutImage();
        resetCrop();
        invalidate();
    }

    public void setAspect(float a) {
        aspect = a;
        if (bmp != null) {
            resetCrop();
            invalidate();
        }
    }

    public Bitmap bitmap() {
        return bmp;
    }

    private void layoutImage() {
        imgDst.setEmpty();
        if (bmp == null) {
            return;
        }
        int vw = getWidth(), vh = getHeight();
        if (vw == 0 || vh == 0) {
            return;
        }
        float s = Math.min((float) vw / bmp.getWidth(), (float) vh / bmp.getHeight());
        float w = bmp.getWidth() * s, h = bmp.getHeight() * s;
        float l = (vw - w) / 2f, t = (vh - h) / 2f;
        imgDst.set(l, t, l + w, t + h);
    }

    private void resetCrop() {
        if (imgDst.isEmpty()) {
            crop.setEmpty();
            return;
        }
        float inset = Ui.dpf(getContext(), 16);
        RectF base = new RectF(imgDst);
        base.inset(inset, inset);
        if (aspect > 0) {
            float w = base.width(), h = base.height();
            if (w / h > aspect) {
                w = h * aspect;
            } else {
                h = w / aspect;
            }
            float cx = base.centerX(), cy = base.centerY();
            crop.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        } else {
            crop.set(base);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layoutImage();
        resetCrop();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bmp == null || imgDst.isEmpty()) {
            return;
        }
        canvas.drawBitmap(bmp, null, imgDst, bmpPaint);

        // 裁掉的部分压暗
        canvas.drawRect(imgDst.left, imgDst.top, imgDst.right, crop.top, dim);
        canvas.drawRect(imgDst.left, crop.bottom, imgDst.right, imgDst.bottom, dim);
        canvas.drawRect(imgDst.left, crop.top, crop.left, crop.bottom, dim);
        canvas.drawRect(crop.right, crop.top, imgDst.right, crop.bottom, dim);

        float t = Ui.dpf(getContext(), 18);
        float o = Ui.dpf(getContext(), 1);
        canvas.drawRect(crop.left + o, crop.top + o, crop.right - o, crop.bottom - o, border);

        // 三分线
        float w3 = crop.width() / 3f, h3 = crop.height() / 3f;
        canvas.drawLine(crop.left + w3, crop.top, crop.left + w3, crop.bottom, grid);
        canvas.drawLine(crop.left + w3 * 2, crop.top, crop.left + w3 * 2, crop.bottom, grid);
        canvas.drawLine(crop.left, crop.top + h3, crop.right, crop.top + h3, grid);
        canvas.drawLine(crop.left, crop.top + h3 * 2, crop.right, crop.top + h3 * 2, grid);

        // 四角把手
        canvas.drawLine(crop.left, crop.top, crop.left + t, crop.top, handlePaint);
        canvas.drawLine(crop.left, crop.top, crop.left, crop.top + t, handlePaint);
        canvas.drawLine(crop.right, crop.top, crop.right - t, crop.top, handlePaint);
        canvas.drawLine(crop.right, crop.top, crop.right, crop.top + t, handlePaint);
        canvas.drawLine(crop.left, crop.bottom, crop.left + t, crop.bottom, handlePaint);
        canvas.drawLine(crop.left, crop.bottom, crop.left, crop.bottom - t, handlePaint);
        canvas.drawLine(crop.right, crop.bottom, crop.right - t, crop.bottom, handlePaint);
        canvas.drawLine(crop.right, crop.bottom, crop.right, crop.bottom - t, handlePaint);
    }

    private int hitTest(float x, float y) {
        float grab = Ui.dpf(getContext(), 34);
        if (dist(x, y, crop.left, crop.top) < grab) {
            return TL;
        }
        if (dist(x, y, crop.right, crop.top) < grab) {
            return TR;
        }
        if (dist(x, y, crop.right, crop.bottom) < grab) {
            return BR;
        }
        if (dist(x, y, crop.left, crop.bottom) < grab) {
            return BL;
        }
        if (crop.contains(x, y)) {
            return MOVE;
        }
        return NONE;
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2, dy = y1 - y2;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (bmp == null) {
            return false;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                handle = hitTest(e.getX(), e.getY());
                downX = e.getX();
                downY = e.getY();
                startCrop.set(crop);
                return handle != NONE;
            case MotionEvent.ACTION_MOVE: {
                if (handle == NONE) {
                    return false;
                }
                float dx = e.getX() - downX, dy = e.getY() - downY;
                apply(dx, dy);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handle = NONE;
                return true;
            default:
                return true;
        }
    }

    private void apply(float dx, float dy) {
        float min = Ui.dpf(getContext(), 60);
        RectF r = new RectF(startCrop);
        if (handle == MOVE) {
            r.offset(dx, dy);
            float ox = 0, oy = 0;
            if (r.left < imgDst.left) {
                ox = imgDst.left - r.left;
            } else if (r.right > imgDst.right) {
                ox = imgDst.right - r.right;
            }
            if (r.top < imgDst.top) {
                oy = imgDst.top - r.top;
            } else if (r.bottom > imgDst.bottom) {
                oy = imgDst.bottom - r.bottom;
            }
            r.offset(ox, oy);
            crop.set(r);
            return;
        }

        if (handle == TL || handle == BL) {
            r.left = Math.min(startCrop.left + dx, startCrop.right - min);
        }
        if (handle == TR || handle == BR) {
            r.right = Math.max(startCrop.right + dx, startCrop.left + min);
        }
        if (handle == TL || handle == TR) {
            r.top = Math.min(startCrop.top + dy, startCrop.bottom - min);
        }
        if (handle == BL || handle == BR) {
            r.bottom = Math.max(startCrop.bottom + dy, startCrop.top + min);
        }
        r.left = Math.max(r.left, imgDst.left);
        r.right = Math.min(r.right, imgDst.right);
        r.top = Math.max(r.top, imgDst.top);
        r.bottom = Math.min(r.bottom, imgDst.bottom);

        if (aspect > 0) {
            float w = r.width();
            float h = w / aspect;
            if (h > imgDst.height()) {
                h = imgDst.height();
                w = h * aspect;
            }
            switch (handle) {
                case TL:
                    r.left = r.right - w;
                    r.top = r.bottom - h;
                    break;
                case TR:
                    r.right = r.left + w;
                    r.top = r.bottom - h;
                    break;
                case BR:
                    r.right = r.left + w;
                    r.bottom = r.top + h;
                    break;
                case BL:
                    r.left = r.right - w;
                    r.bottom = r.top + h;
                    break;
                default:
                    break;
            }
            if (r.left < imgDst.left) {
                r.offset(imgDst.left - r.left, 0);
            }
            if (r.right > imgDst.right) {
                r.offset(imgDst.right - r.right, 0);
            }
            if (r.top < imgDst.top) {
                r.offset(0, imgDst.top - r.top);
            }
            if (r.bottom > imgDst.bottom) {
                r.offset(0, imgDst.bottom - r.bottom);
            }
        }
        crop.set(r);
    }

    /** 输出对应原图上的像素矩形 */
    public Rect cropInBitmap() {
        if (bmp == null || imgDst.isEmpty() || crop.isEmpty()) {
            return null;
        }
        float s = (float) bmp.getWidth() / imgDst.width();
        int l = Math.round((crop.left - imgDst.left) * s);
        int t = Math.round((crop.top - imgDst.top) * s);
        int r = Math.round((crop.right - imgDst.left) * s);
        int b = Math.round((crop.bottom - imgDst.top) * s);
        l = Math.max(0, Math.min(l, bmp.getWidth() - 1));
        t = Math.max(0, Math.min(t, bmp.getHeight() - 1));
        r = Math.max(l + 1, Math.min(r, bmp.getWidth()));
        b = Math.max(t + 1, Math.min(b, bmp.getHeight()));
        return new Rect(l, t, r, b);
    }
}

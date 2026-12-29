package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.widget.ImageView;

/** 圆角缩略图。占位底色 + 居中裁剪,避免加载时闪烁 */
public class RoundedThumbView extends ImageView {

    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float radius;
    private String label;

    public RoundedThumbView(Context c, float radiusDp) {
        super(c);
        setScaleType(ScaleType.CENTER_CROP);
        setRadiusDp(radiusDp);
    }

    /** 暂不支持的格式:格子里直接写格式名(如 RAW / TIFF) */
    public void setPlaceholderText(String text) {
        label = text;
        labelPaint.setColor(0xFF6A6A76);
        labelPaint.setTextSize(Ui.dpf(getContext(), 10.5f));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        invalidate();
    }

    /** 语义化别名:setImage(null) 就是回到占位底色 */
    public void setImage(android.graphics.Bitmap b) {
        setImageBitmap(b);
        if (b != null && label != null) {
            label = null;
        }
    }

    public void setRadiusDp(float dp) {
        this.radius = Ui.dpf(getContext(), dp);
        setBackground(Ui.round(Ui.PLACEHOLDER, radius));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (radius > 0 && getWidth() > 0) {
            rect.set(0, 0, getWidth(), getHeight());
            path.reset();
            path.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(path);
            super.onDraw(canvas);
            if (getDrawable() == null && label != null) {
                canvas.drawText(label, getWidth() / 2f, getHeight() / 2f
                        + labelPaint.getTextSize() / 3f, labelPaint);
            }
            canvas.restore();
        } else {
            super.onDraw(canvas);
        }
    }
}

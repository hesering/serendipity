package com.serendipity.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.TextView;

/** 网格里的一个格子:缩略图 + 多选徽标 + 水波纹反馈 */
public class GridCellView extends FrameLayout {

    public final RoundedThumbView thumb;
    private final CheckBadge badge;
    private final View dim;
    private final TextView videoTag;
    private final View hiOverlay;
    private android.animation.ObjectAnimator hiAnim;

    public GridCellView(Context c, int sizePx) {
        super(c);
        setLayoutParams(new AbsListView.LayoutParams(sizePx, sizePx));
        float r = Ui.dpf(c, 6);

        thumb = new RoundedThumbView(c, 6);
        addView(thumb, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        dim = new View(c);
        dim.setBackground(Ui.round(0x59000000, r));
        dim.setVisibility(GONE);
        addView(dim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        badge = new CheckBadge(c);
        LayoutParams blp = new LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22));
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.topMargin = Ui.dp(c, 5);
        blp.rightMargin = Ui.dp(c, 5);
        badge.setVisibility(GONE);
        addView(badge, blp);

        // 视频角标:左下角小药丸 "▶ 1:23"
        videoTag = Ui.text(c, 9.5f, 0xFFFFFFFF, true);
        videoTag.setGravity(Gravity.CENTER);
        videoTag.setPadding(Ui.dp(c, 5), Ui.dp(c, 1), Ui.dp(c, 5), Ui.dp(c, 1));
        videoTag.setBackground(Ui.round(0x99000000, Ui.dpf(c, 4)));
        videoTag.setVisibility(GONE);
        LayoutParams vlp = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        vlp.gravity = Gravity.BOTTOM | Gravity.START;
        vlp.leftMargin = Ui.dp(c, 4);
        vlp.bottomMargin = Ui.dp(c, 4);
        addView(videoTag, vlp);

        setForeground(Ui.rippleRound(0x33FFFFFF, r));

        // 从别处跳过来时,给要定位的那张套一圈亮边并呼吸几下
        android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
        ring.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        ring.setCornerRadius(r);
        ring.setColor(0x00000000);
        ring.setStroke(Math.max(2, Ui.dp(c, 2.5f)), Ui.ACCENT);
        hiOverlay = new View(c);
        hiOverlay.setBackground(ring);
        hiOverlay.setVisibility(GONE);
        addView(hiOverlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    /** 亮边高亮:定位到某张时用 —— 呼吸三下,然后一直亮着,直到用户碰屏幕 */
    public void setHighlight(boolean on) {
        if (hiAnim != null) {
            hiAnim.cancel();
            hiAnim = null;
        }
        hiOverlay.setAlpha(1f);
        if (!on) {
            if (hiOverlay.getVisibility() != GONE) {
                hiOverlay.setVisibility(GONE);
            }
            return;
        }
        if (hiOverlay.getVisibility() != VISIBLE) {
            hiOverlay.setVisibility(VISIBLE);
        }
        hiAnim = android.animation.ObjectAnimator.ofFloat(hiOverlay, "alpha", 1f, 0.3f, 1f);
        hiAnim.setDuration(700);
        hiAnim.setRepeatCount(3);
        hiAnim.start();
    }

    /** 视频的话显示播放角标 + 时长;图片就把角标藏起来(复用时不会残留) */
    public void setVideo(boolean isVideo, long durationMs) {
        if (!isVideo) {
            if (videoTag.getVisibility() != GONE) {
                videoTag.setVisibility(GONE);
            }
            return;
        }
        String d = ImageStore.formatDuration(durationMs);
        videoTag.setText(d.isEmpty() ? "▶" : "▶ " + d);
        if (videoTag.getVisibility() != VISIBLE) {
            videoTag.setVisibility(VISIBLE);
        }
    }

    private boolean lastSelecting, lastSelected;

    public void setState(boolean selecting, boolean selected) {
        if (selecting == lastSelecting && selected == lastSelected) {
            return;   // 状态没变就别重启动画,滚动时才不会掉帧
        }
        lastSelecting = selecting;
        lastSelected = selected;
        badge.setVisibility(selecting ? VISIBLE : GONE);
        badge.setChecked(selected);
        dim.setVisibility(selected ? VISIBLE : GONE);
        thumb.animate().scaleX(selected ? 0.92f : 1f).scaleY(selected ? 0.92f : 1f)
                .setDuration(120).start();
    }

    /** 右上角的勾选徽标 */
    static class CheckBadge extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private boolean checked;

        CheckBadge(Context c) {
            super(c);
            fill.setColor(Ui.ACCENT);
            halo.setColor(0x4D000000);
            ring.setColor(0xCCFFFFFF);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dpf(c, 1.6f));
            tick.setColor(0xFF09121F);
            tick.setStyle(Paint.Style.STROKE);
            tick.setStrokeWidth(Ui.dpf(c, 2));
            tick.setStrokeCap(Paint.Cap.ROUND);
            tick.setStrokeJoin(Paint.Join.ROUND);
        }

        void setChecked(boolean b) {
            checked = b;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - Ui.dpf(getContext(), 1);
            if (checked) {
                canvas.drawCircle(cx, cy, r, fill);
                path.reset();
                path.moveTo(cx - r * 0.42f, cy + r * 0.02f);
                path.lineTo(cx - r * 0.10f, cy + r * 0.34f);
                path.lineTo(cx + r * 0.44f, cy - r * 0.30f);
                canvas.drawPath(path, tick);
            } else {
                canvas.drawCircle(cx, cy, r, halo);
                canvas.drawCircle(cx, cy, r, ring);
            }
        }
    }
}

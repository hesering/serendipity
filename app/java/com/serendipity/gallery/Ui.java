package com.serendipity.gallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

/** 配色、尺寸、圆角/水波纹等视觉工具 */
public final class Ui {

    public static final int BG = 0xFF0B0B0D;
    public static final int SURFACE = 0xFF16161A;
    public static final int SURFACE2 = 0xFF212127;
    public static final int TEXT = 0xFFF2F2F5;
    public static final int SUB = 0xFF9A9AA5;
    public static final int ACCENT = 0xFF4C9AFF;
    public static final int ACCENT_DIM = 0x334C9AFF;
    public static final int PLACEHOLDER = 0xFF1B1B20;
    public static final int DANGER = 0xFFFF5A5F;

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    public static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable stroke(int fill, int strokeColor, float radiusPx, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        d.setStroke(strokePx, strokeColor);
        return d;
    }

    public static GradientDrawable oval(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    /** 图片上的底部渐变遮罩,保证白字可读 */
    public static GradientDrawable scrim() {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xE6000000, 0x66000000, 0x00000000});
    }

    public static GradientDrawable topScrim() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xC0000000, 0x40000000, 0x00000000});
    }

    /** 圆角卡片 + 水波纹反馈(纯系统 API,不需要 Material 库) */
    public static Drawable rippleCard(int contentColor, float radiusPx, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                round(contentColor, radiusPx), round(0xFFFFFFFF, radiusPx));
    }

    public static Drawable rippleRound(int rippleColor, float radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), null, round(0xFFFFFFFF, radiusPx));
    }

    public static Drawable rippleCircle(int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), null, oval(0xFFFFFFFF));
    }

    public static TextView text(Context c, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return t;
    }

    /** 小号全大写标签的观感:加一点字间距 */
    public static TextView label(Context c, float sp, int color) {
        TextView t = text(c, sp, color, true);
        t.setLetterSpacing(0.08f);
        return t;
    }

    public static void fadeInUp(final View v, int delayMs) {
        v.setAlpha(0f);
        v.setTranslationY(dpf(v.getContext(), 12));
        v.animate().alpha(1f).translationY(0f).setStartDelay(delayMs).setDuration(260).start();
    }

    /**
     * 玻璃质感:半透明渐变 + 1px 高光描边 + 圆角。
     * OriginOS 7 的"动态透彩材质"是系统私有的,第三方拿不到;
     * 能做到最接近的就是「半透明 + 描边 + 窗口模糊(API 31+)」这套。
     */
    public static Drawable glass(int topColor, int bottomColor, float radiusPx) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topColor, bottomColor});
        g.setCornerRadius(radiusPx);
        g.setStroke(Math.max(1, Math.round(hairline)), 0x33FFFFFF);
        return g;
    }

    /** 1px 描边(按屏幕密度四舍五入,避免某些密度下被抹掉) */
    private static float hairline = 1f;

    /** 不再给窗口加背景模糊 —— 要的是卡片本身半透明,背景保持清晰 */
    public static void blurBehind(android.view.Window w) {
        // 故意留空:调用方仍会调用,但不做任何事(背景保持清晰)
        if (w == null) {
            return;
        }
    }
}

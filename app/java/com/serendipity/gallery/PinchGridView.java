package com.serendipity.gallery;

import android.content.Context;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.GridView;

/**
 * 支持"双指捏合改变每行张数"的网格。
 *
 * 手指外滑(spread)→ 每行张数 +1(缩略图变小)
 * 手指聚拢(pinch)→ 每行张数 -1(缩略图变大)
 *
 * 单指拖动、点击、长按完全不受影响:只有第二根手指按下时才会接管手势,
 * 接管前会给 GridView 发一个 ACTION_CANCEL,避免它卡在"正在滚动"的状态。
 */
public class PinchGridView extends GridView {

    public interface OnPinchStep {
        /** @param direction +1 = 每行张数 +1; -1 = 每行张数 -1 */
        void onPinchStep(int direction);
    }

    /** 每累计放大/缩小到这个倍数,就跳一档 */
    private static final float STEP_UP = 1.35f;
    private static final float STEP_DOWN = 0.74f;

    private final ScaleGestureDetector scaleDetector;
    private OnPinchStep listener;
    private boolean pinching;
    private float accumulated = 1f;

    public PinchGridView(Context c) {
        this(c, null);
    }

    public PinchGridView(Context c, AttributeSet a) {
        super(c, a);
        scaleDetector = new ScaleGestureDetector(c,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float f = detector.getScaleFactor();
                        if (f <= 0f) {
                            return true;
                        }
                        accumulated *= f;
                        if (accumulated >= STEP_UP) {
                            accumulated /= STEP_UP;
                            fire(1);
                        } else if (accumulated <= STEP_DOWN) {
                            accumulated /= STEP_DOWN;
                            fire(-1);
                        }
                        return true;
                    }
                });
        scaleDetector.setQuickScaleEnabled(false);
    }

    public void setOnPinchStep(OnPinchStep l) {
        listener = l;
    }

    private void fire(int direction) {
        if (listener != null) {
            listener.onPinchStep(direction);
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();

        if (ev.getPointerCount() >= 2) {
            if (!pinching) {
                pinching = true;
                accumulated = 1f;
                // 让 GridView 结束它以为还在进行的那次单指拖动
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            scaleDetector.onTouchEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pinching = false;
            }
            return true;
        }

        if (pinching) {
            // 捏合过程中抬起一根手指后剩下的那些事件,直接吞掉,避免误触发滚动/点击
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pinching = false;
            }
            return true;
        }

        return super.dispatchTouchEvent(ev);
    }
}

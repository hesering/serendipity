package com.serendipity.gallery;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

/**
 * 编辑:裁剪 + 改分辨率(另存为新文件,不动原图)。
 * 需求很轻:能转、能按比例裁、能缩到指定宽度,就够了。
 */
public class EditActivity extends Activity {

    private static final int MAX_EDIT_PX = 2560;

    private ImageItem src;
    private Bitmap source;
    private CropView cropView;
    private TextView aspectBtn, sizeBtn, saveBtn;
    private boolean saving = false;

    private int aspectIdx = 0;
    private final float[] aspects = {0f, 1f, 4f / 3f, 3f / 4f, 16f / 9f};
    private final String[] aspectNames = {"自由", "1:1", "4:3", "3:4", "16:9"};

    private int sizeIdx = 0;
    private final int[] widths = {0, 2048, 1440, 1080, 720};
    private final String[] sizeNames = {"原尺寸", "2048", "1440", "1080", "720"};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ImageStore store = ImageStore.get(this);
        long bucket = getIntent().getLongExtra("bucket", ImageStore.ALL_ID);
        int index = getIntent().getIntExtra("index", 0);
        ArrayList<ImageItem> list = store.imagesOf(bucket);
        if (index < 0 || index >= list.size()) {
            finish();
            return;
        }
        src = list.get(index);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildTopBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        cropView = new CropView(this);
        stage.addView(cropView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final View loading = Ui.text(this, 13, Ui.SUB, false);
        ((TextView) loading).setText("正在准备图片…");
        ((TextView) loading).setGravity(Gravity.CENTER);
        stage.addView(loading, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildBottomBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = Decoder.image(EditActivity.this, src.uri(), src.mime,
                        MAX_EDIT_PX, MAX_EDIT_PX, true);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        loading.setVisibility(View.GONE);
                        if (bmp == null) {
                            Toast.makeText(EditActivity.this,
                                    "这个格式暂时无法编辑(" + Decoder.formatLabel(src.mime) + ")",
                                    Toast.LENGTH_LONG).show();
                            finish();
                            return;
                        }
                        source = bmp;
                        cropView.setBitmap(bmp);
                    }
                });
            }
        }, "serendipity-edit-load").start();
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                Ui.dp(this, 14), Ui.dp(this, 10));

        TextView cancel = Ui.text(this, 14, Ui.SUB, true);
        cancel.setText("取消");
        cancel.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(cancel);

        TextView title = Ui.text(this, 16, Ui.TEXT, true);
        title.setText("编辑");
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(title, tlp);

        saveBtn = Ui.text(this, 14, Ui.ACCENT, true);
        saveBtn.setText("完成");
        saveBtn.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
        bar.addView(saveBtn);
        return bar;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12),
                Ui.dp(this, 14));
        bar.setBackgroundColor(Ui.BG);

        bar.addView(tool("旋转", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rotate();
            }
        }), new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1f));

        aspectBtn = tool("比例 · 自由", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                aspectIdx = (aspectIdx + 1) % aspects.length;
                aspectBtn.setText("比例 · " + aspectNames[aspectIdx]);
                cropView.setAspect(aspects[aspectIdx]);
            }
        });
        bar.addView(aspectBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1f));

        sizeBtn = tool("宽度 · 原尺寸", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sizeIdx = (sizeIdx + 1) % widths.length;
                sizeBtn.setText("宽度 · " + sizeNames[sizeIdx]);
            }
        });
        bar.addView(sizeBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1f));

        return bar;
    }

    private int navigationBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private TextView tool(String label, View.OnClickListener l) {
        TextView t = Ui.text(this, 13, Ui.TEXT, false);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 14)));
        t.setOnClickListener(l);
        return t;
    }

    private void rotate() {
        if (source == null) {
            return;
        }
        try {
            Matrix m = new Matrix();
            m.postRotate(90);
            Bitmap rotated = Bitmap.createBitmap(source, 0, 0,
                    source.getWidth(), source.getHeight(), m, true);
            if (rotated != source) {
                source.recycle();
            }
            source = rotated;
            cropView.setBitmap(source);
        } catch (Throwable t) {
            Toast.makeText(this, "旋转失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void save() {
        if (source == null || saving) {
            return;
        }
        Rect r = cropView.cropInBitmap();
        if (r == null) {
            return;
        }
        saving = true;
        saveBtn.setText("保存中…");
        try {
            Bitmap cropped = Bitmap.createBitmap(source, r.left, r.top, r.width(), r.height());
            int targetW = widths[sizeIdx];
            if (targetW > 0 && cropped.getWidth() > targetW) {
                float s = (float) targetW / cropped.getWidth();
                Bitmap scaled = Bitmap.createScaledBitmap(cropped, targetW,
                        Math.max(1, Math.round(cropped.getHeight() * s)), true);
                if (scaled != cropped) {
                    cropped.recycle();
                }
                cropped = scaled;
            }
            final Bitmap out = cropped;
            MediaOps.saveCopy(this, out, src, "_edit", new MediaOps.Done() {
                @Override
                public void done(int success, int failed) {
                    if (success > 0) {
                        ImageStore.get(EditActivity.this).invalidate();
                        setResult(RESULT_OK);
                        Toast.makeText(EditActivity.this, "已另存为新图片", Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        saving = false;
                        saveBtn.setText("完成");
                        Toast.makeText(EditActivity.this, "保存失败", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } catch (OutOfMemoryError e) {
            saving = false;
            saveBtn.setText("完成");
            Toast.makeText(this, "内存不足,试试先把宽度调小一点", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            saving = false;
            saveBtn.setText("完成");
            Toast.makeText(this, "保存失败", Toast.LENGTH_SHORT).show();
        }
    }
}

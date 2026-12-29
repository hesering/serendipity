package com.serendipity.gallery;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 视频粗剪。
 *
 * 内核就是 {@link AbClip}:把选中的时间段用 MediaExtractor + MediaMuxer **搬样本**出去,
 * 不重新编码 —— 所以:秒级完成、画质零损失、不发热。
 *
 * 精度的真相(界面里也会说):
 *   - 终点:精确到**一帧**(30fps 下约 33ms)
 *   - 起点:只能退到**最近的关键帧**(常见 1 秒一个),所以可能比你要的早一点
 *
 * 导出成新文件进相册,原片一个字节都不动。
 */
public class VideoTrimActivity extends Activity {

    private Uri uri;
    private String name = "";
    private String relPath = "";
    private long durationMs = 0;

    private FrameLayout stage;
    private TextureView texture;
    private CropOverlay overlay;
    private int videoW, videoH;
    private Surface surface;
    private MediaPlayer player;
    private boolean prepared;
    private TrimBar bar;
    private TextView startLbl, endLbl, lenLbl, previewBtn, exportBtn, busyLabel;
    private View busy;
    private boolean exporting;
    private volatile boolean backgroundExport;
    private boolean previewing;
    private long scrubMs = -1;
    private long lastScrubAt;
    /** 导出到哪个相册(MediaStore 的 RELATIVE_PATH),默认 = 原视频所在相册 */
    private String outRel = "";
    private TextView outLabel;
    private long aMs, bMs;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!previewing || player == null) {
                return;
            }
            try {
                int pos = player.getCurrentPosition();
                if (bMs > aMs && pos >= bMs) {
                    player.seekTo((int) aMs);
                    if (!player.isPlaying()) {
                        player.start();
                    }
                    pos = (int) aMs;
                }
                if (bar != null) {
                    bar.setPlay(pos);
                }
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 90);
        }
    };

    private static final int REQ_TREE = 4401;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            uri = Uri.parse(getIntent().getStringExtra("uri"));
            name = nz(getIntent().getStringExtra("name"));
            relPath = nz(getIntent().getStringExtra("rel"));
            outRel = relPath;
            durationMs = getIntent().getLongExtra("dur", 0);
        } catch (Throwable t) {
            finish();
            return;
        }
        if (uri == null) {
            finish();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildTitleBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 54)));

        // 预览区
        stage = new FrameLayout(this);
        stage.setBackgroundColor(0xFF000000);
        stage.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                layoutStage();
            }
        });
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                try {
                    if (surface != null) {
                        surface.release();
                    }
                    surface = new Surface(st);
                    if (player != null) {
                        player.setSurface(surface);
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                try {
                    if (player != null) {
                        player.setSurface(null);
                    }
                } catch (Throwable ignored) {
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
        stage.addView(texture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new CropOverlay(this);
        overlay.setVisibility(View.GONE);
        stage.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 时间轴
        bar = new TrimBar(this);
        bar.setOnChange(new TrimBar.OnChange() {
            @Override
            public void onChanged(long a, long b, int which, boolean done) {
                aMs = a;
                bMs = b;
                updateLabels();
                if (!done) {
                    // 拖动中:停住画面,直接跳到正在拖的那一头 ——
                    // 这样你选到哪一帧就能看到哪一帧是什么样。
                    if (previewing) {
                        pausePreview();
                    }
                    long t = which == 2 ? b : a;
                    scrubMs = t;
                    long now = System.currentTimeMillis();
                    if (now - lastScrubAt > 90) {   // 别把 seek 请求打爆
                        lastScrubAt = now;
                        seekTo(t);
                    }
                    return;
                }
                // 松手:从 A 点开始循环预览 —— 选好的区间是什么效果,立刻就能看到
                scrubMs = -1;
                seekTo(a);
                startPreview();
            }
        });
        bar.setOnSeek(new TrimBar.OnSeek() {
            @Override
            public void onSeek(long ms) {
                seekTo(ms);
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 72));
        blp.topMargin = Ui.dp(this, 4);
        root.addView(bar, blp);

        // 时间文字
        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 10));
        startLbl = Ui.text(this, 12, Ui.ACCENT, true);
        endLbl = Ui.text(this, 12, Ui.ACCENT, true);
        lenLbl = Ui.text(this, 12, Ui.SUB, false);
        times.addView(startLbl, new LinearLayout.LayoutParams(0, -2, 1f));
        endLbl.setGravity(Gravity.CENTER);
        times.addView(endLbl, new LinearLayout.LayoutParams(0, -2, 1f));
        lenLbl.setGravity(Gravity.END);
        times.addView(lenLbl, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(times);

        // 导出位置
        LinearLayout outRow = new LinearLayout(this);
        outRow.setOrientation(LinearLayout.HORIZONTAL);
        outRow.setGravity(Gravity.CENTER_VERTICAL);
        outRow.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 10));

        outLabel = Ui.text(this, 11.5f, Ui.SUB, false);
        outRow.addView(outLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pick = Ui.text(this, 11.5f, Ui.ACCENT, true);
        pick.setText("改位置");
        pick.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        pick.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 14)));
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFolder();
            }
        });
        outRow.addView(pick);
        root.addView(outRow);
        updateOutLabel();

        // 提示
        TextView hint = Ui.text(this, 11, Ui.SUB, false);
        hint.setText("拖四个角可以裁剪画面。不裁剪 = 只搬样本,秒级完成、画质零损失;"
                + "一裁剪就必须重新编码(慢一些,画质会重新压缩一次)。"
                + "起点会对齐到最近的关键帧,导出后我会告诉你差多少。原片不动。");
        hint.setLineSpacing(Ui.dpf(this, 3), 1f);
        hint.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 10));
        root.addView(hint);

        // 按钮
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 20));

        previewBtn = pill("▶ 预览", 0x33FFFFFF);
        previewBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePreview();
            }
        });
        row.addView(previewBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f));

        TextView resetCrop = pill("重置裁剪", 0x33FFFFFF);
        resetCrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (overlay != null) {
                    overlay.reset();
                    setCropMode(true);
                }
            }
        });
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f);
        rclp.leftMargin = Ui.dp(this, 10);
        row.addView(resetCrop, rclp);

        exportBtn = pill("导出剪辑", 0xFF4C9AFF);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doExport();
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1.4f);
        elp.leftMargin = Ui.dp(this, 12);
        row.addView(exportBtn, elp);
        root.addView(row);

        setContentView(root);

        busy = buildBusy();
        ((FrameLayout) getWindow().getDecorView().findViewById(android.R.id.content)).addView(
                busy, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        busy.setVisibility(View.GONE);

        preparePlayer();
    }

    /** 让预览和裁剪层都按视频比例居中摆放(letterbox),这样裁剪框坐标就等于画面坐标 */
    private void layoutStage() {
        if (stage == null || texture == null || overlay == null) {
            return;
        }
        int sw = stage.getWidth(), sh = stage.getHeight();
        if (sw <= 0 || sh <= 0) {
            return;
        }
        int w = sw, h = sh;
        if (videoW > 0 && videoH > 0) {
            float va = videoW / (float) videoH;
            float sa = sw / (float) sh;
            if (va > sa) {
                h = Math.round(sw / va);
            } else {
                w = Math.round(sh * va);
            }
        }
        FrameLayout.LayoutParams lp =
                new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
        texture.setLayoutParams(lp);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    private void setCropMode(boolean on) {
        if (overlay == null) {
            return;
        }
        overlay.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private View buildTitleBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 14), 0);

        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_back);
        back.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        back.setBackground(Ui.rippleCircle(0x33FFFFFF));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));

        TextView title = Ui.text(this, 16, Ui.TEXT, true);
        title.setText("剪辑视频");
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 8);
        bar.addView(title, tlp);
        return bar;
    }

    private TextView pill(String label, int bg) {
        TextView t = Ui.text(this, 14, 0xFFFFFFFF, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.rippleRound(bg, Ui.dpf(this, 23)));
        return t;
    }

    private View buildBusy() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xD9000000);
        // 不再"点哪都取消"—— 太容易误触。改成两个明确的按钮。
        f.setClickable(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        busyLabel = Ui.text(this, 14, 0xFFFFFFFF, true);
        busyLabel.setText("正在导出…");
        busyLabel.setGravity(Gravity.CENTER);
        col.addView(busyLabel);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        TextView cancel = Ui.text(this, 14, 0xFFFFFFFF, true);
        cancel.setText("取消");
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(Ui.dp(this, 26), Ui.dp(this, 12), Ui.dp(this, 26), Ui.dp(this, 12));
        cancel.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 23)));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VideoCrop.cancelled = true;
                if (busyLabel != null) {
                    busyLabel.setText("正在取消…");
                }
            }
        });
        row.addView(cancel);

        TextView bg = Ui.text(this, 14, 0xFFFFFFFF, true);
        bg.setText("后台导出");
        bg.setGravity(Gravity.CENTER);
        bg.setPadding(Ui.dp(this, 26), Ui.dp(this, 12), Ui.dp(this, 26), Ui.dp(this, 12));
        bg.setBackground(Ui.rippleRound(0xFF4C9AFF, Ui.dpf(this, 23)));
        bg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 关掉这个界面,导出在后台继续;做完会弹提示,网格也会自己刷新
                backgroundExport = true;
                Toast.makeText(VideoTrimActivity.this,
                        "已在后台导出,完成后会提示", Toast.LENGTH_SHORT).show();
                finish();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = Ui.dp(this, 14);
        row.addView(bg, blp);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.CENTER_HORIZONTAL;
        rlp.topMargin = Ui.dp(this, 18);
        col.addView(row, rlp);

        f.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return f;
    }

    private void updateOutLabel() {
        if (outLabel == null) {
            return;
        }
        String rel = outRel;
        if (rel == null || rel.isEmpty()) {
            rel = relPath;
        }
        if (rel != null && !rel.isEmpty()) {
            outLabel.setText("导出到  " + rel);
        } else {
            outLabel.setText("导出到  Movies/Serendipity");
        }
    }

    /** 选导出目录(系统目录选择器) */
    private void pickFolder() {
        if (exporting) {
            return;
        }
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开目录选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_TREE && res == RESULT_OK && data != null && data.getData() != null) {
            String rel = MediaOps.relativePathOfTree(data.getData());
            if (rel == null) {
                Toast.makeText(this, "目前只支持内部存储的文件夹", Toast.LENGTH_LONG).show();
                return;
            }
            outRel = rel;
            updateOutLabel();
        }
    }

    // ---------------------------------------------------------------- 播放器

    private void preparePlayer() {
        try {
            player = new MediaPlayer();
            try {
                player.setAudioAttributes(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
            } catch (Throwable ignored) {
            }
            if (surface != null) {
                player.setSurface(surface);
            }
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    prepared = true;
                    try {
                        videoW = mp.getVideoWidth();
                        videoH = mp.getVideoHeight();
                    } catch (Throwable ignored) {
                    }
                    overlay.setVisibility(View.VISIBLE);
                    layoutStage();
                    int dur = mp.getDuration();
                    if (dur > 0) {
                        durationMs = dur;
                    }
                    if (durationMs <= 0) {
                        durationMs = 1000;
                    }
                    aMs = 0;
                    bMs = durationMs;
                    bar.setRange(durationMs, aMs, bMs);
                    updateLabels();
                    // 进来就直接出画面:以前 prepare 完只设了时长、没有 start(),
                    // 所以预览区一直是黑的,要手动点"预览"才有画面。
                    startPreview();
                }
            });
            player.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mp, int w, int h) {
                    if (w > 0 && h > 0) {
                        videoW = w;
                        videoH = h;
                        layoutStage();
                    }
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    Toast.makeText(VideoTrimActivity.this, "这个视频放不了,没法剪",
                            Toast.LENGTH_LONG).show();
                    return true;
                }
            });
            player.setDataSource(this, uri);
            player.prepareAsync();
        } catch (Throwable t) {
            Toast.makeText(this, "打开视频失败:" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void seekTo(long ms) {
        try {
            if (player != null && prepared) {
                int t = (int) Math.max(0, Math.min(durationMs, ms));
                if (Build.VERSION.SDK_INT >= 26) {
                    player.seekTo(t, MediaPlayer.SEEK_CLOSEST);   // 落到最近的一帧
                } else {
                    player.seekTo(t);
                }
                if (bar != null) {
                    bar.setPlay(t);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void togglePreview() {
        if (player == null || !prepared) {
            return;
        }
        if (previewing) {
            pausePreview();
        } else {
            startPreview();
        }
    }

    /** 从 A 点开始播,并在 A-B 之间循环 —— 这就是"实时预览裁剪效果" */
    private void startPreview() {
        if (player == null || !prepared) {
            return;
        }
        try {
            previewing = true;
            if (previewBtn != null) {
                previewBtn.setText("❚❚ 暂停");
            }
            player.seekTo((int) aMs);
            player.start();
            handler.removeCallbacks(tick);
            handler.post(tick);
        } catch (Throwable ignored) {
        }
    }

    private void pausePreview() {
        previewing = false;
        handler.removeCallbacks(tick);
        try {
            if (player != null && player.isPlaying()) {
                player.pause();
            }
        } catch (Throwable ignored) {
        }
        if (previewBtn != null) {
            previewBtn.setText("▶ 预览");
        }
    }

    private void updateLabels() {
        if (startLbl == null) {
            return;
        }
        startLbl.setText("起 " + fmt(aMs));
        endLbl.setText("止 " + fmt(bMs));
        lenLbl.setText("时长 " + fmt(Math.max(0, bMs - aMs)));
    }

    static String fmt(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long total = ms;
        long m = total / 60000;
        long s = (total % 60000) / 1000;
        long milli = total % 1000;
        return String.format(Locale.US, "%d:%02d.%03d", m, s, milli);
    }

    // ---------------------------------------------------------------- 导出

    private void doExport() {
        if (exporting || player == null || !prepared) {
            return;
        }
        if (bMs - aMs < 200) {
            Toast.makeText(this, "选的太短了,至少 0.2 秒", Toast.LENGTH_SHORT).show();
            return;
        }
        exporting = true;
        pausePreview();          // 转码要独占解码器,先把预览停掉
        busy.setVisibility(View.VISIBLE);
        if (busyLabel != null) {
            busyLabel.setText(overlay != null && !overlay.isFull()
                    ? "正在裁剪重新编码… 0%(点一下取消)" : "正在导出…");
        }
        exportBtn.setText("导出中…");
        final long aUs = aMs * 1000L;
        final long bUs = bMs * 1000L;
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                File tmp = new File(getCacheDir(), "trim_out.mp4");
                final long[] actual = new long[]{aUs};
                final boolean cropped = overlay != null && !overlay.isFull();
                VideoCrop.cancelled = false;
                final float cl = overlay == null ? 0f : overlay.left();
                final float ct = overlay == null ? 0f : overlay.top();
                final float cr = overlay == null ? 1f : overlay.right();
                final float cbo = overlay == null ? 1f : overlay.bottom();
                boolean ok;
                if (cropped) {
                    // 裁剪必须重新编码:解码 → GL 裁 → 编码,慢一些
                    ok = VideoCrop.transcode(appCtx, uri, aUs, bUs,
                            cl, ct, cr, cbo, actual, tmp, new VideoCrop.Cb() {
                                @Override
                                public void onProgress(final float pct) {
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (busyLabel != null) {
                                                busyLabel.setText("正在裁剪重新编码… "
                                                        + Math.round(pct * 100) + "%");
                                            }
                                        }
                                    });
                                }
                            });
                } else {
                    ok = AbClip.write(appCtx, uri, aUs, bUs, tmp, actual);
                }
                Uri saved = null;
                String err = null;
                if (ok) {
                    try {
                        saved = saveToGallery(tmp);
                    } catch (Throwable t) {
                        err = String.valueOf(t);
                    }
                } else {
                    err = "切不出来";
                }
                try {
                    tmp.delete();
                } catch (Throwable ignored) {
                }
                final boolean okAll = ok && saved != null;
                final long actualMs = actual[0] / 1000L;
                final String ferr = err;
                final boolean cancelled = VideoCrop.cancelled;
                if (backgroundExport) {
                    if (okAll) {
                        try {
                            ImageStore.get(appCtx).invalidate();
                        } catch (Throwable ignored) {
                        }
                    }
                    ExportBus.notifyDone(okAll);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx,
                                    okAll ? "剪辑已导出" : (cancelled ? "已取消导出" : "导出失败"),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        exporting = false;
                        busy.setVisibility(View.GONE);
                        exportBtn.setText("导出剪辑");
                        startPreview();
                        if (!okAll) {
                            Toast.makeText(VideoTrimActivity.this,
                                    cancelled ? "已取消"
                                            : "导出失败" + (ferr == null ? "" : ":" + ferr),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        ImageStore.get(VideoTrimActivity.this).invalidate();
                        long lead = aMs - actualMs;
                        Toast.makeText(VideoTrimActivity.this,
                                lead > 60
                                        ? "已导出(起点实际是 " + fmt(actualMs) + ",比你要的早 " + lead + "ms)"
                                        : "已导出剪辑片段",
                                Toast.LENGTH_LONG).show();
                        setResult(RESULT_OK);
                        finish();
                    }
                });
            }
        }, "video-trim").start();
    }

    /** 写到相册:和原视频同一个相册目录,命名为「原名_剪辑.mp4」 */
    private Uri saveToGallery(File tmp) throws Exception {
        ContentResolver r = getContentResolver();
        String base = name.isEmpty() ? "video.mp4" : name;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        Uri dst = insertVideo(r, stem + "_剪辑.mp4");
        if (dst == null) {
            // 同名冲突:加个时间戳再来
            String ts = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
            dst = insertVideo(r, stem + "_剪辑_" + ts + ".mp4");
        }
        if (dst == null) {
            throw new Exception("相册里建不了文件");
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(tmp);
            out = r.openOutputStream(dst);
            if (out == null) {
                r.delete(dst, null, null);
                throw new Exception("写不进去");
            }
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } catch (Throwable t) {
            try {
                r.delete(dst, null, null);
            } catch (Throwable ignored) {
            }
            throw new Exception(t);
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(dst, done, null, null);
        }
        return dst;
    }

    private Uri insertVideo(ContentResolver r, String displayName) {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= 29) {
            String rel = outRel;
            if (rel == null || rel.isEmpty()) {
                rel = relPath;
            }
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    rel == null || rel.isEmpty() ? "Movies/Serendipity" : rel);
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        try {
            return r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (player != null && player.isPlaying()) {
                player.pause();
            }
        } catch (Throwable ignored) {
        }
        previewing = false;
        handler.removeCallbacks(tick);
        if (previewBtn != null) {
            previewBtn.setText("▶ 预览");
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try {
            if (player != null) {
                player.release();
                player = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (surface != null) {
                surface.release();
                surface = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 裁剪框

    /** 四角可拖的裁剪框,坐标是 0..1 的显示空间(x 右, y 下) */
    static class CropOverlay extends View {

        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float l = 0f, t = 0f, r = 1f, b = 1f;
        private int dragC = -1;   // 0 TL / 1 TR / 2 BL / 3 BR / 4 整体
        private float downX, downY, sl, st0, sr, sb;

        CropOverlay(Context c) {
            super(c);
        }

        float left() {
            return l;
        }

        float top() {
            return t;
        }

        float right() {
            return r;
        }

        float bottom() {
            return b;
        }

        boolean isFull() {
            return l < 0.01f && t < 0.01f && r > 0.99f && b > 0.99f;
        }

        void reset() {
            l = t = 0f;
            r = b = 1f;
            invalidate();
        }

        private float gx(float v) {
            return v * getWidth();
        }

        private float gy(float v) {
            return v * getHeight();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float L = gx(l), T = gy(t), R = gx(r), B = gy(b);
            // 框外压暗
            p.setColor(0xB3000000);
            cv.drawRect(0, 0, getWidth(), T, p);
            cv.drawRect(0, B, getWidth(), getHeight(), p);
            cv.drawRect(0, T, L, B, p);
            cv.drawRect(R, T, getWidth(), B, p);

            // 边框
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dpf(getContext(), 1.5f));
            p.setColor(0xCCFFFFFF);
            cv.drawRect(L, T, R, B, p);
            p.setStyle(Paint.Style.FILL);

            // 四角
            float s = Ui.dpf(getContext(), 18);
            p.setColor(Ui.ACCENT);
            drawCorner(cv, L, T, s, s);
            drawCorner(cv, R, T, -s, s);
            drawCorner(cv, L, B, s, -s);
            drawCorner(cv, R, B, -s, -s);
        }

        /** 画一个 L 形的角:sx / sy 决定往哪边伸 */
        private void drawCorner(Canvas cv, float x, float y, float sx, float sy) {
            float len = Ui.dpf(getContext(), 22);
            float th = Ui.dpf(getContext(), 3.5f);
            float hx = x + (sx > 0 ? len : -len);
            cv.drawRect(Math.min(x, hx) - th / 2, y - th / 2,
                    Math.max(x, hx) + th / 2, y + th / 2, p);
            float vy = y + (sy > 0 ? len : -len);
            cv.drawRect(x - th / 2, Math.min(y, vy) - th / 2,
                    x + th / 2, Math.max(y, vy) + th / 2, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            float near = Ui.dpf(getContext(), 36);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float[] cx = {gx(l), gx(r), gx(l), gx(r)};
                    float[] cy = {gy(t), gy(t), gy(b), gy(b)};
                    dragC = -1;
                    float best = near;
                    for (int i = 0; i < 4; i++) {
                        float d = (float) Math.hypot(x - cx[i], y - cy[i]);
                        if (d < best) {
                            best = d;
                            dragC = i;
                        }
                    }
                    if (dragC < 0 && x > gx(l) && x < gx(r) && y > gy(t) && y < gy(b)) {
                        dragC = 4;   // 框内:整体挪
                    }
                    downX = x;
                    downY = y;
                    sl = l;
                    st0 = t;
                    sr = r;
                    sb = b;
                    return dragC >= 0;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragC < 0) {
                        return false;
                    }
                    float nx = x / Math.max(1f, getWidth());
                    float ny = y / Math.max(1f, getHeight());
                    float min = 0.12f;
                    if (dragC == 4) {
                        float dx = (x - downX) / Math.max(1f, getWidth());
                        float dy = (y - downY) / Math.max(1f, getHeight());
                        dx = Math.max(-sl, Math.min(1 - sr, dx));
                        dy = Math.max(-st0, Math.min(1 - sb, dy));
                        l = sl + dx;
                        r = sr + dx;
                        t = st0 + dy;
                        b = sb + dy;
                    } else if (dragC == 0) {
                        l = Math.max(0f, Math.min(nx, r - min));
                        t = Math.max(0f, Math.min(ny, b - min));
                    } else if (dragC == 1) {
                        r = Math.min(1f, Math.max(nx, l + min));
                        t = Math.max(0f, Math.min(ny, b - min));
                    } else if (dragC == 2) {
                        l = Math.max(0f, Math.min(nx, r - min));
                        b = Math.min(1f, Math.max(ny, t + min));
                    } else {
                        r = Math.min(1f, Math.max(nx, l + min));
                        b = Math.min(1f, Math.max(ny, t + min));
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragC = -1;
                    return true;
                default:
                    return dragC >= 0;
            }
        }
    }

    // ---------------------------------------------------------------- 时间轴控件

    /** 双手柄时间轴:左右两个圆点拖起止点,点空白处挪播放头 */
    static class TrimBar extends View {

        interface OnChange {
            /**
             * @param which 1 = 拖的是 A,2 = 拖的是 B
             * @param done  true 表示手指已经松开
             */
            void onChanged(long a, long b, int which, boolean done);
        }

        interface OnSeek {
            void onSeek(long ms);
        }

        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long dur = 1, a = 0, b = 1, play = 0;
        private int drag;   // 0 无 / 1 A / 2 B
        private OnChange onChange;
        private OnSeek onSeek;

        TrimBar(Context c) {
            super(c);
        }

        void setOnChange(OnChange l) {
            onChange = l;
        }

        void setOnSeek(OnSeek l) {
            onSeek = l;
        }

        void setRange(long duration, long aa, long bb) {
            dur = Math.max(1, duration);
            a = aa;
            b = bb;
            play = aa;
            invalidate();
        }

        void setPlay(long ms) {
            play = Math.max(0, Math.min(dur, ms));
            invalidate();
        }

        private float pad() {
            return Ui.dpf(getContext(), 22);
        }

        private float xOf(long ms) {
            float left = pad(), w = getWidth() - pad() * 2;
            return left + w * (Math.max(0, Math.min(dur, ms)) / (float) dur);
        }

        private long msOf(float x) {
            float left = pad(), w = Math.max(1f, getWidth() - pad() * 2);
            return Math.max(0, Math.min(dur, Math.round((x - left) / w * dur)));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float h = getHeight();
            float cy = h / 2f;
            float left = pad(), right = getWidth() - pad();
            float th = Ui.dpf(getContext(), 6);
            float r = th / 2f;

            p.setColor(0xFF2C2C36);
            cv.drawRoundRect(left, cy - r, right, cy + r, r, r, p);

            float ax = xOf(a), bx = xOf(b);
            p.setColor(Ui.ACCENT);
            cv.drawRoundRect(ax, cy - r, Math.max(ax, bx), cy + r, r, r, p);

            // 播放头
            float px = xOf(play);
            p.setColor(0xCCFFFFFF);
            p.setStrokeWidth(Ui.dpf(getContext(), 1.5f));
            cv.drawLine(px, cy - Ui.dpf(getContext(), 14), px, cy + Ui.dpf(getContext(), 14), p);
            p.setStrokeWidth(0);

            // 手柄
            float hr = Ui.dpf(getContext(), 11);
            p.setColor(Ui.ACCENT);
            cv.drawCircle(ax, cy, hr, p);
            cv.drawCircle(bx, cy, hr, p);
            p.setColor(0xFFFFFFFF);
            cv.drawCircle(ax, cy, Ui.dpf(getContext(), 4), p);
            cv.drawCircle(bx, cy, Ui.dpf(getContext(), 4), p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float ax = xOf(a), bx = xOf(b);
                    float near = Ui.dpf(getContext(), 30);
                    if (Math.abs(x - ax) <= near && Math.abs(x - ax) <= Math.abs(x - bx)) {
                        drag = 1;
                    } else if (Math.abs(x - bx) <= near) {
                        drag = 2;
                    } else {
                        drag = 0;
                        if (onSeek != null) {
                            onSeek.onSeek(msOf(x));   // 点空白:挪播放头
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (drag == 0) {
                        return true;
                    }
                    long ms = msOf(x);
                    long minGap = 200;
                    if (drag == 1) {
                        a = Math.max(0, Math.min(ms, b - minGap));
                    } else {
                        b = Math.min(dur, Math.max(ms, a + minGap));
                    }
                    if (onChange != null) {
                        onChange.onChanged(a, b, drag, false);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if ((drag == 1 || drag == 2) && onChange != null) {
                        onChange.onChanged(a, b, drag, true);   // 松手
                    }
                    drag = 0;
                    return true;
                default:
                    return true;
            }
        }
    }
}

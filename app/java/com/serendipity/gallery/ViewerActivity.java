package com.serendipity.gallery;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.DialogInterface;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.Surface;
import android.graphics.SurfaceTexture;
import android.view.TextureView;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;

/** 全屏大图:左右翻页 + 双击/双指缩放 + 轻点隐藏界面 + 编辑入口 */
public class ViewerActivity extends Activity implements ImageStore.Listener {

    private static final int REQ_EDIT = 3101;

    private ImageStore store;
    private ArrayList<ImageItem> images = new ArrayList<ImageItem>();
    private long bucketId = ImageStore.ALL_ID;
    /** 从「只看 Like」的网格进来的:这里也只翻 Like 的内容 */
    private boolean likeOnly;
    /** 打开时指定的那一张(按 key 定位,比下标可靠) */
    private String startKey;
    private int startIndex = 0;

    private PhotoPagerView pager;
    private View topBar, bottomBar;
    private TextView counter, info;
    private boolean chrome = true;

    // 视频:大图页上盖一层 VideoView,用系统自带解码器播放(零第三方依赖)
    private FrameLayout videoLayer;
    private TextureView videoTexture;
    /** TextureView 的 Surface(MediaPlayer 直接往上画) */
    private Surface videoSurface;
    private boolean textureReady;
    /** 视频画面的缩放倍数(双指捏合) */
    private float videoScaleValue = 1f;
    private View playButton;
    private TextView editPill, deletePill, samePill;
    private boolean playing;
    /** 正在播放的那一条(i12 / v12),用来判断"是不是同一个视频" */
    private String videoKey;
    /** 当前列表的"指纹",用来判断索引重建后内容是否真的变了 */
    private String listSig = "";

    // ---- 自绘播放控制器 + 循环 / 旋转 / A-B ----
    private LinearLayout videoPanel;
    private android.widget.SeekBar videoSeek;
    private TextView videoTime, btnPlayPause;
    private TextView chipLoop, chipRotate, chipAb;
    private boolean panelShown;
    private boolean seeking;
    private MediaPlayer player;
    private boolean loopOn;
    private boolean orientationLocked;
    private boolean abOn;
    private long abA = -1, abB = -1;
    /** 当前视频的帧索引(按真实 PTS 建的) */
    private FrameIndex frameIndex;
    private String frameKey;
    /** Surface 还没就绪时先挂着的播放器,等 TextureView 的 Surface 到了再 prepare */
    private MediaPlayer pendingPrepare;
    /** 是不是"只在一组重复照片里翻"(从重复照片的结果点进来) */
    private boolean groupMode;
    /** 已经自动重试过的 key:同一个视频只兜一次,别无限重试 */
    private String errorRetriedKey;
    private final Handler panelHandler = new Handler(Looper.getMainLooper());
    private final Runnable hidePanel = new Runnable() {
        @Override
        public void run() {
            setVideoPanelVisible(false);
        }
    };
    private final Runnable playTick = new Runnable() {
        @Override
        public void run() {
            if (!playing || player == null) {
                return;
            }
            try {
                int pos = vPos();
                if (videoSeek != null && !seeking) {
                    videoSeek.setProgress(Math.min(pos, videoSeek.getMax()));
                }
                updateTimeLabel(pos);
                // A-B:播到 B 就跳回 A。就在原来这个视频里循环 —— 不切片段。
                // (3.6 之前试过"切成独立片段再播"求无缝,结果换来一堆 bug,
                //  而且实测原路子的接缝本来就是秒接,不值。)
                if (abOn && abB > abA && pos >= abB) {
                    seekToExact(abA);
                    if (!vPlaying()) {
                        vStart();
                    }
                }
            } catch (Throwable ignored) {
            }
            panelHandler.postDelayed(this, 120);
        }
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideChrome = new Runnable() {
        @Override
        public void run() {
            setChrome(false);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = ImageStore.get(this);
        bucketId = getIntent().getLongExtra("bucket", ImageStore.ALL_ID);
        startIndex = getIntent().getIntExtra("index", 0);
        likeOnly = getIntent().getBooleanExtra("like_only", false);
        startKey = getIntent().getStringExtra("key");
        if (bucketId == ImageStore.TRASH_ID) {
            store.loadTrash(null);
        } else if (!store.loaded) {
            store.load(false, null);
        }
        store.load(false, this);
        images = withFilter(store.imagesOf(bucketId));
        // 从"重复照片"点进来的:临时把这组照片当成一个小相册,组内左右滑对比
        String[] gk = getIntent().getStringArrayExtra("keys");
        if (gk != null && gk.length > 0) {
            java.util.HashMap<String, ImageItem> map = new java.util.HashMap<String, ImageItem>();
            for (int i = 0; i < store.all.size(); i++) {
                map.put(store.all.get(i).key(), store.all.get(i));
            }
            for (int i = 0; i < store.trashed.size(); i++) {
                map.put(store.trashed.get(i).key(), store.trashed.get(i));
            }
            ArrayList<ImageItem> pick = new ArrayList<ImageItem>();
            for (int i = 0; i < gk.length; i++) {
                ImageItem x = map.get(gk[i]);
                if (x != null) {
                    pick.add(x);
                }
            }
            if (pick.size() > 1) {
                images = pick;
                groupMode = true;
            }
        }
        if (startKey != null) {
            for (int i = 0; i < images.size(); i++) {
                if (startKey.equals(images.get(i).key())) {
                    startIndex = i;
                    break;
                }
            }
        }
        listSig = sigOf(images);

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        goEdgeToEdge(w);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        pager = new PhotoPagerView(this);
        pager.setTapListener(new ZoomImageView.TapListener() {
            @Override
            public void onTap() {
                setChrome(!chrome);
            }
        });
        pager.setOnPageChange(new PhotoPagerView.OnPageChange() {
            @Override
            public void onPageChanged(int index, int count) {
                updateInfo(index, count);
                updateVideoFor(index);
            }
        });
        root.addView(pager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 中间的大播放按钮(只有视频页才出现)
        playButton = buildPlayButton();
        playButton.setVisibility(View.GONE);
        root.addView(playButton, new FrameLayout.LayoutParams(
                Ui.dp(this, 76), Ui.dp(this, 76), Gravity.CENTER));

        // 视频播放层:默认隐藏,点了播放才盖在大图上面
        videoLayer = buildVideoLayer();
        root.addView(videoLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildTopBar(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        bottomBar = buildBottomBar();
        root.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        setContentView(root);
        hideSystemBars();   // 必须放在 setContentView 之后,否则 insetsController 还是 null

        // 画面可以铺到挖孔区域,但顶栏底栏上的字和按钮不能被挖孔盖住
        final int topBase = topBar.getPaddingTop();
        final int bottomBase = bottomBar.getPaddingBottom();
        final int panelBase = videoPanel == null ? 0 : videoPanel.getPaddingBottom();
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = 0, bottom = 0;
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets i = insets.getInsets(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                        top = i.top;
                        bottom = i.bottom;
                    } else {
                        top = insets.getSystemWindowInsetTop();
                        bottom = insets.getSystemWindowInsetBottom();
                    }
                } catch (Throwable ignored) {
                }
                // 系统栏被隐藏了 inset 可能是 0,那就用状态栏高度兜底,别让顶栏贴着屏幕边
                top = Math.max(top, statusBarHeight());
                bottom = Math.max(bottom, Ui.dp(ViewerActivity.this, 10));
                if (topBar != null) {
                    topBar.setPadding(topBar.getPaddingLeft(), topBase + top,
                            topBar.getPaddingRight(), topBar.getPaddingBottom());
                }
                if (bottomBar != null) {
                    bottomBar.setPadding(bottomBar.getPaddingLeft(), bottomBar.getPaddingTop(),
                            bottomBar.getPaddingRight(), bottomBase + bottom);
                }
                if (videoPanel != null) {
                    videoPanel.setPadding(videoPanel.getPaddingLeft(), videoPanel.getPaddingTop(),
                            videoPanel.getPaddingRight(), panelBase + bottom);
                }
                return insets;
            }
        });

        pager.setSource(new PhotoPagerView.Source() {
            @Override
            public int count() {
                return images.size();
            }

            @Override
            public ImageItem itemAt(int i) {
                return images.get(i);
            }
        }, startIndex);

        showChromeThenAutoHide();
    }

    private void showChromeThenAutoHide() {
        setChrome(true);
        handler.removeCallbacks(hideChrome);
        handler.postDelayed(hideChrome, 2600);
    }

    /**
     * 看图/看视频时进入真全屏:系统栏隐藏,画面铺满到挖孔屏的开孔那一块。
     *
     * 和以前的 IMMERSIVE_STICKY 不一样:这里用 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
     * 从边缘内滑只是让系统栏"临时浮一下",不会把这一下吞掉 —— 返回手势还是一次就生效。
     */
    private void goEdgeToEdge(Window w) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                w.setAttributes(lp);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    // 边缘内滑只让系统栏"临时浮一下",不会吞掉这一下 -> 返回手势照旧一划生效
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                if (Build.VERSION.SDK_INT >= 28) {
                    WindowManager.LayoutParams lp = w.getAttributes();
                    lp.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    w.setAttributes(lp);
                }
                w.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) {
            // 个别 ROM 上不允许改,退回到普通窗口,不影响看图
        }
    }

    /**
     * 真正把系统栏收起来。
     *
     * 必须在 setContentView 之后调 —— onCreate 里 getWindow().getInsetsController()
     * 那时还没有 decorView,拿回来是 null,于是 hide() 根本没执行过,界面上就"什么都没发生"。
     * 另外窗口重新拿到焦点(比如关掉一个对话框)时系统栏会回来,所以 onWindowFocusChanged 里再收一次。
     */
    private void hideSystemBars() {
        try {
            Window w = getWindow();
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                }
            } else {
                w.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }

    private int navigationBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 10),
                Ui.dp(this, 6), Ui.dp(this, 16));
        bar.setBackground(Ui.topScrim());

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

        FrameLayout center = new FrameLayout(this);
        bar.addView(center, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        counter = Ui.text(this, 12, 0xFFFFFFFF, true);
        counter.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5));
        counter.setBackground(Ui.round(0x66000000, Ui.dpf(this, 100)));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        center.addView(counter, clp);

        ImageView share = new ImageView(this);
        share.setImageResource(R.drawable.ic_share);
        share.setPadding(Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11));
        share.setBackground(Ui.rippleCircle(0x33FFFFFF));
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                share();
            }
        });
        bar.addView(share, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));

        topBar = bar;
        return bar;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 18), Ui.dp(this, 18),
                Ui.dp(this, 14), Ui.dp(this, 18));
        bar.setBackground(Ui.scrim());

        info = Ui.text(this, 11.5f, 0xFFD8D8E0, false);
        info.setLineSpacing(Ui.dpf(this, 3), 1f);
        bar.addView(info, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        editPill = pill("编辑", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openEditor();
            }
        });
        bar.addView(editPill, pillParams());

        // 原来这里是「壁纸」—— 设壁纸在相册网格的长按菜单里就有,而且那件事本来也不属于图库。
        // 换成「删除」:点开看完之后才是最想删的时候,这里不给入口就得退回去长按。
        deletePill = pill("删除", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDeleteCurrent();
            }
        });
        deletePill.setTextColor(Ui.DANGER);
        bar.addView(deletePill, pillParams());

        // 和这一张"内容完全相同"的照片(哈希一样)。视频也有,所以不跟着 编辑/壁纸 一起隐藏
        samePill = pill("相同", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSameContent();
            }
        });
        bar.addView(samePill, pillParams());

        return bar;
    }

    /** 打开"相同内容":把它当一个小相册,所有哈希一样的照片聚在一起比对 */
    private void openSameContent() {
        ImageItem it = current();
        if (it == null) {
            return;
        }
        try {
            Intent i = new Intent(this, DuplicatesActivity.class);
            i.putExtra("key", it.key());
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开", Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout.LayoutParams pillParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 36));
        lp.leftMargin = Ui.dp(this, 8);
        return lp;
    }

    private TextView pill(String label, View.OnClickListener l) {
        TextView t = Ui.text(this, 13, 0xFFFFFFFF, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        t.setBackground(Ui.rippleRound(0x40FFFFFF, Ui.dpf(this, 18)));
        t.setOnClickListener(l);
        return t;
    }

    // ------------------------------------------------------------------ 视频

    private View buildPlayButton() {
        TextView t = Ui.text(this, 24, 0xFFFFFFFF, true);
        t.setText("▶");
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 2), 0, Ui.dp(this, 2));
        t.setBackground(Ui.rippleRound(0xCC111318, Ui.dpf(this, 38)));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playVideo();
            }
        });
        return t;
    }

    /** 播放层:视频 + 自己画的控制器(轻点画面出现,3.5 秒后自动消失) */
    private FrameLayout buildVideoLayer() {
        FrameLayout layer = new FrameLayout(this);
        layer.setBackgroundColor(0xFF000000);
        layer.setVisibility(View.GONE);

        videoTexture = new TextureView(this);
        videoTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                try {
                    if (videoSurface != null) {
                        videoSurface.release();
                    }
                    videoSurface = new Surface(st);
                    textureReady = true;
                    // 播放器可能在 Surface 就绪之前就建好了,这里补挂上
                    if (player != null && playing) {
                        player.setSurface(videoSurface);
                        if (pendingPrepare == player) {
                            pendingPrepare = null;
                            try {
                                player.prepareAsync();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                if (player != null) {
                    applyVideoSize(player);
                }
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                textureReady = false;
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

        videoTexture.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY, lastX, lastY;
            private float focusX, focusY;
            private float pinchStartDist, pinchStartScale;
            /** 0 空闲 / 1 单指 / 2 双指 */
            private int mode;
            /** 这一次触摸里出现过第二根手指(那就不算轻点) */
            private boolean multi;

            private float dist(android.view.MotionEvent e) {
                if (e.getPointerCount() < 2) {
                    return 0f;
                }
                float dx = e.getX(0) - e.getX(1);
                float dy = e.getY(0) - e.getY(1);
                return (float) Math.hypot(dx, dy);
            }

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        mode = 1;
                        multi = false;
                        startX = lastX = e.getX();
                        startY = lastY = e.getY();
                        return true;
                    case android.view.MotionEvent.ACTION_POINTER_DOWN:
                        if (e.getPointerCount() >= 2) {
                            mode = 2;
                            multi = true;
                            pinchStartDist = Math.max(1f, dist(e));
                            pinchStartScale = videoScaleValue;
                            focusX = (e.getX(0) + e.getX(1)) / 2f;
                            focusY = (e.getY(0) + e.getY(1)) / 2f;
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (mode == 2 && e.getPointerCount() >= 2) {
                            // 双指捏合:缩放局部画面
                            float d = dist(e);
                            if (pinchStartDist > 1f) {
                                setVideoScale(pinchStartScale * (d / pinchStartDist));
                            }
                            // 双指一起移动:平移
                            float fx = (e.getX(0) + e.getX(1)) / 2f;
                            float fy = (e.getY(0) + e.getY(1)) / 2f;
                            panBy(fx - focusX, fy - focusY);
                            focusX = fx;
                            focusY = fy;
                        } else if (mode == 1) {
                            if (videoScaleValue > 1.01f) {
                                // 放大之后,单指就是在画面里挪
                                panBy(e.getX() - lastX, e.getY() - lastY);
                            }
                            lastX = e.getX();
                            lastY = e.getY();
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_POINTER_UP:
                        // 松开一根手指:如果还剩一根,切回单指模式,别把手指位置算错
                        if (e.getPointerCount() - 1 == 1) {
                            mode = 1;
                            int keep = e.getActionIndex() == 0 ? 1 : 0;
                            lastX = e.getX(keep);
                            lastY = e.getY(keep);
                            startX = lastX;
                            startY = lastY;
                        } else {
                            mode = 0;
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        if (mode == 1 && videoScaleValue <= 1.01f) {
                            float dx = e.getX() - startX;
                            float dy = e.getY() - startY;
                            float sw = Ui.dpf(ViewerActivity.this, 48);
                            float tapSlop = Ui.dpf(ViewerActivity.this, 12);
                            if (Math.abs(dx) > sw && Math.abs(dx) > Math.abs(dy)) {
                                // 左右划:翻页(是否退出播放交给 updateVideoFor 判断)
                                if (dx < 0) {
                                    pager.goNext();
                                } else {
                                    pager.goPrev();
                                }
                            } else if (!multi && Math.abs(dx) < tapSlop && Math.abs(dy) < tapSlop) {
                                toggleVideoPanel();   // 轻点:显示/隐藏控制器
                            }
                        }
                        mode = 0;
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        mode = 0;
                        return true;
                    default:
                        return true;
                }
            }
        });
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.gravity = Gravity.CENTER;
        layer.addView(videoTexture, vlp);

        // ---------------- 控制器 ----------------
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.glass(0xB3000000, 0x80000000, Ui.dpf(this, 22)));
        panel.setPadding(Ui.dp(this, 16), Ui.dp(this, 10),
                Ui.dp(this, 16), Ui.dp(this, 16));

        videoSeek = new android.widget.SeekBar(this);
        videoSeek.setMax(1000);
        videoSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    updateTimeLabel(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar sb) {
                seeking = true;
                panelHandler.removeCallbacks(hidePanel);
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar sb) {
                seeking = false;
                seekToExact(sb.getProgress());
                scheduleHidePanel();
            }
        });
        panel.addView(videoSeek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 26)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        btnPlayPause = Ui.text(this, 13.5f, 0xFF0B0B0D, true);
        btnPlayPause.setText("❚❚");
        btnPlayPause.setGravity(Gravity.CENTER);
        btnPlayPause.setBackground(Ui.round(0xF2FFFFFF, Ui.dpf(this, 18)));
        btnPlayPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayPause();
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 36));
        row.addView(btnPlayPause, plp);

        videoTime = Ui.text(this, 11.5f, 0xFFDDDDE4, false);
        videoTime.setText("0:00 / 0:00");
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 10);
        row.addView(videoTime, tlp);

        chipLoop = videoChip("循环");
        chipLoop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loopOn = !loopOn;
                if (loopOn) {
                    clearAbLoop();
                }
                applyVideoOptions();
                scheduleHidePanel();
            }
        });
        row.addView(chipLoop);

        chipRotate = videoChip("自动转向");
        chipRotate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                orientationLocked = !orientationLocked;
                applyVideoOrientation();
                updateTools();
                scheduleHidePanel();
            }
        });
        row.addView(chipRotate);

        chipAb = videoChip("A-B");
        chipAb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                panelHandler.removeCallbacks(hidePanel);
                showAbDialog();
            }
        });
        row.addView(chipAb);

        panel.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams pnlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pnlp.gravity = Gravity.BOTTOM;
        layer.addView(panel, pnlp);
        videoPanel = panel;
        updateTools();
        return layer;
    }

    private TextView videoChip(String label) {
        TextView t = Ui.text(this, 12, 0xFFFFFFFF, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 11), Ui.dp(this, 7), Ui.dp(this, 11), Ui.dp(this, 7));
        t.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 6);
        t.setLayoutParams(lp);
        return t;
    }

    // ---------------- 控制器的显示/隐藏 ----------------

    private void toggleVideoPanel() {
        setVideoPanelVisible(!panelShown);
    }

    private void setVideoPanelVisible(boolean show) {
        if (videoPanel == null) {
            return;
        }
        panelShown = show;
        panelHandler.removeCallbacks(hidePanel);
        if (show) {
            videoPanel.setVisibility(View.VISIBLE);
            videoPanel.animate().alpha(1f).setDuration(140).start();
            if (playing) {
                scheduleHidePanel();
            }
        } else {
            videoPanel.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!panelShown) {
                        videoPanel.setVisibility(View.INVISIBLE);
                    }
                }
            }).start();
        }
    }

    private void scheduleHidePanel() {
        panelHandler.removeCallbacks(hidePanel);
        if (playing) {
            panelHandler.postDelayed(hidePanel, 3500);
        }
    }

    private void updateTimeLabel(int pos) {
        if (videoTime == null) {
            return;
        }
        int dur = 0;
        try {
            dur = vDur();
        } catch (Throwable ignored) {
        }
        videoTime.setText(ImageStore.formatDuration(pos) + " / " + ImageStore.formatDuration(dur));
    }

    private void togglePlayPause() {
        try {
            if (vPlaying()) {
                vPause();
                panelHandler.removeCallbacks(hidePanel);
            } else {
                vStart();
                scheduleHidePanel();
            }
        } catch (Throwable ignored) {
        }
        updateTools();
    }

    // ---------------- 循环 / 旋转 / A-B ----------------

    private void updateTools() {
        if (chipLoop == null) {
            return;
        }
        chipLoop.setText(loopOn ? "循环 ✓" : "循环");
        chipLoop.setTextColor(loopOn ? Ui.ACCENT : 0xFFFFFFFF);
        chipRotate.setText(orientationLocked ? "方向已锁定" : "自动转向");
        chipRotate.setTextColor(orientationLocked ? Ui.ACCENT : 0xFFFFFFFF);
        chipAb.setText(abOn ? "A-B ✓" : "A-B");
        chipAb.setTextColor(abOn ? Ui.ACCENT : 0xFFFFFFFF);
        try {
            if (btnPlayPause != null) {
                btnPlayPause.setText(vPlaying() ? "❚❚" : "▶");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 循环 / A-B 都作用在 MediaPlayer 上 */
    private void applyVideoOptions() {
        try {
            if (player != null) {
                player.setLooping(loopOn);
            }
        } catch (Throwable ignored) {
        }
        panelHandler.removeCallbacks(playTick);
        if (playing) {
            panelHandler.post(playTick);
        }
        updateTools();
    }

    /** 精确跳转:能用 SEEK_CLOSEST 就用它(A-B 需要落到帧附近) */
    private void seekToExact(long ms) {
        try {
            if (player != null && android.os.Build.VERSION.SDK_INT >= 26) {
                player.seekTo((int) Math.max(0, ms), MediaPlayer.SEEK_CLOSEST);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (player != null) {
                player.seekTo((int) Math.max(0, ms));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 视频方向:跟着陀螺仪/重力走,不需要手动点旋转。
     * FULL_SENSOR 无视系统的"方向锁定",手机横过来就是横屏。
     */
    private void applyVideoOrientation() {
        try {
            if (orientationLocked) {
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            } else {
                setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
            }
        } catch (Throwable ignored) {
        }
        updateTools();
    }

    /** 离开视频(回到图片)时恢复竖屏 */
    private void restoreOrientation() {
        try {
            setRequestedOrientation(
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        // Manifest 里声明了 configChanges,转屏不会重建页面,视频可以接着播
        try {
            if (player != null) {
                // 转屏后按新尺寸重新算一遍画面的宽高比
                videoTexture.post(new Runnable() {
                    @Override
                    public void run() {
                        if (player != null) {
                            applyVideoSize(player);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
        updateTools();
    }

    // ---------------- 带帧的 A-B 设定 ----------------

    /** 取视频帧率(拿不到就按 30fps 算) */
    private float detectFps(ImageItem it) {
        android.media.MediaMetadataRetriever r = null;
        try {
            r = new android.media.MediaMetadataRetriever();
            r.setDataSource(this, it.uri());
            String fps = r.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
            if (fps != null) {
                float f = Float.parseFloat(fps);
                if (f > 1f && f < 300f) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.release();
                }
            } catch (Throwable ignored) {
            }
        }
        return 30f;
    }

    private long safePos() {
        try {
            return vPos();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String formatTime(long ms) {
        long total = Math.max(0, ms);
        long h = total / 3600000L;
        long m = (total % 3600000L) / 60000L;
        long s = (total % 60000L) / 1000L;
        long milli = total % 1000L;
        if (h > 0) {
            return String.format(java.util.Locale.CHINA, "%d:%02d:%02d.%03d", h, m, s, milli);
        }
        return String.format(java.util.Locale.CHINA, "%d:%02d.%03d", m, s, milli);
    }

    /** 支持 "12.5" / "1:02.5" / "0:01:02.500" 三种写法 */
    private static long parseTime(String s) {
        if (s == null) {
            return 0;
        }
        s = s.trim().replace(',', '.');
        if (s.isEmpty()) {
            return 0;
        }
        String[] p = s.split(":");
        try {
            if (p.length == 1) {
                return Math.max(0, Math.round(Double.parseDouble(p[0]) * 1000));
            }
            long ms = 0;
            int n = p.length;
            for (int i = 0; i < n; i++) {
                double v = Double.parseDouble(p[i].trim());
                int power = n - 1 - i;
                if (power == 0) {
                    ms += Math.round(v * 1000);
                } else if (power == 1) {
                    ms += Math.round(v * 60000);
                } else {
                    ms += Math.round(v * 3600000);
                }
            }
            return Math.max(0, ms);
        } catch (Throwable t) {
            return 0;
        }
    }

    private android.widget.EditText timeField(long ms) {
        android.widget.EditText e = new android.widget.EditText(this);
        e.setText(formatTime(ms));
        e.setTextColor(0xFFFFFFFF);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        e.setBackground(Ui.round(0xFF23232A, Ui.dpf(this, 8)));
        e.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        e.selectAll();
        return e;
    }

    /** 一帧的说明文字:第 N 帧 / 共 M 帧,关键帧会标出来 */
    private String frameLabel(FrameIndex fi, int i) {
        if (fi == null) {
            return "";
        }
        int n = Math.max(0, Math.min(i, fi.count - 1));
        return "第 " + (n + 1) + " 帧 / 共 " + fi.count + " 帧"
                + (fi.isSync(n) ? " · 关键帧" : "")
                + " · " + formatTime(fi.ms(n));
    }

    /** ±1 帧:直接走帧表,不是拿 1000/fps 估出来的 */
    private TextView frameStep(final FrameIndex fi, final int[] idx,
                               final android.widget.EditText field, final TextView label, final int delta) {
        TextView t = Ui.text(this, 11.5f, 0xFFFFFFFF, true);
        t.setText(delta > 0 ? "+1帧" : "−1帧");
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        t.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 14)));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int n = Math.max(0, Math.min(fi.count - 1, idx[0] + delta));
                idx[0] = n;
                field.setText(formatTime(fi.ms(n)));
                label.setText(frameLabel(fi, n));
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 6);
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout abRow(final String label, final android.widget.EditText field,
                               final TextView frameLbl, final FrameIndex fi, final int[] idx) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 10), 0, 0);

        TextView l = Ui.text(this, 13, Ui.TEXT, true);
        l.setText(label);
        l.setWidth(Ui.dp(this, 44));
        row.addView(l);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frameLbl.setText(frameLabel(fi, idx[0]));
        col.addView(frameLbl);
        row.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.addView(frameStep(fi, idx, field, frameLbl, -1));
        row.addView(frameStep(fi, idx, field, frameLbl, 1));

        TextView now = Ui.text(this, 11.5f, Ui.ACCENT, true);
        now.setText("现在");
        now.setGravity(Gravity.CENTER);
        now.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        now.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 14)));
        now.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int n = fi.nearest(safePos() * 1000L);
                idx[0] = n;
                field.setText(formatTime(fi.ms(n)));
                frameLbl.setText(frameLabel(fi, n));
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 6);
        row.addView(now, lp);
        return row;
    }

    /** 输入框里的时间(可能被手改过)吸附到最近的真实帧 */
    private int snapToFrame(FrameIndex fi, android.widget.EditText field) {
        long ms = Math.max(0, parseTime(field.getText().toString()));
        return fi.nearest(ms * 1000L);
    }

    /** A-B:先建帧索引,再按帧选点,最后切成片段做无缝循环 */
    private void showAbDialog() {
        final ImageItem it = current();
        if (it == null) {
            return;
        }
        if (frameIndex != null && it.key().equals(frameKey)) {
            showAbDialogReady(it);
            return;
        }
        Toast.makeText(this, "正在读取帧信息…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final FrameIndex fi = FrameIndex.build(ViewerActivity.this, it.uri());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (fi == null) {
                            Toast.makeText(ViewerActivity.this,
                                    "这个视频读不到帧信息,没法按帧选点", Toast.LENGTH_LONG).show();
                            return;
                        }
                        frameIndex = fi;
                        frameKey = it.key();
                        showAbDialogReady(it);
                    }
                });
            }
        }, "frame-index").start();
    }

    private void showAbDialogReady(ImageItem it) {
        final FrameIndex fi = frameIndex;
        if (fi == null || fi.count < 2) {
            Toast.makeText(this, "这个视频读不到帧信息,没法按帧选点", Toast.LENGTH_LONG).show();
            return;
        }
        final int[] aIdx = new int[]{fi.nearest(safePos() * 1000L)};
        final int[] bIdx = new int[]{Math.min(fi.count - 1, aIdx[0] + Math.max(1, Math.round(fi.avgFps() * 3f)))};
        if (abOn && abA >= 0 && abB > abA) {
            aIdx[0] = fi.nearest(abA * 1000L);
            bIdx[0] = fi.nearest(abB * 1000L);
        }
        if (bIdx[0] <= aIdx[0]) {
            bIdx[0] = Math.min(fi.count - 1, aIdx[0] + 1);
        }

        final android.widget.EditText inA = timeField(fi.ms(aIdx[0]));
        final android.widget.EditText inB = timeField(fi.ms(bIdx[0]));
        final TextView lblA = Ui.text(this, 10.5f, Ui.ACCENT, false);
        final TextView lblB = Ui.text(this, 10.5f, Ui.ACCENT, false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 18), Ui.dp(this, 6), Ui.dp(this, 18), 0);

        TextView tip = Ui.text(this, 11, Ui.SUB, false);
        tip.setText("按真实帧选点(帧率 ≈ " + Math.round(fi.avgFps()) + " fps,共 " + fi.count
                + " 帧)。确定后会把这个区间切成一个独立片段再循环 —— 没有 seek、没有停顿、声音不断。\n"
                + "视频只能从关键帧开始切,所以实际起点可能比 A 早一点,我会告诉你差多少。");
        tip.setLineSpacing(Ui.dpf(this, 3), 1f);
        box.addView(tip);

        box.addView(abRow("A 点", inA, lblA, fi, aIdx));
        box.addView(abRow("B 点", inB, lblB, fi, bIdx));

        new android.app.AlertDialog.Builder(this)
                .setTitle("A-B 无缝循环")
                .setView(box)
                .setNegativeButton("清除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        clearAbLoop();
                    }
                })
                .setNeutralButton("取消", null)
                .setPositiveButton("开始循环", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int a = Math.max(0, Math.min(snapToFrame(fi, inA), fi.count - 1));
                        int b = Math.max(0, Math.min(snapToFrame(fi, inB), fi.count - 1));
                        if (b <= a) {
                            b = Math.min(fi.count - 1, a + 1);
                        }
                        if (b <= a) {
                            Toast.makeText(ViewerActivity.this, "B 点要在 A 点之后", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        startAbLoop(it, fi, a, b);
                    }
                })
                .show();
    }

    /**
     * 正式开始 A-B:**就在这个视频里原地循环**。
     *
     * 曾经试过"把 A-B 切成一个独立片段再播",图的是接缝无停顿。实测不值:
     * 接缝本来就是一帧的事(≈33ms),但换源会带来一串问题 —— 片段和原片的状态
     * 对不上、翻到下一个视频还在放旧片段、播完不收尾(看着像"一直重复播放")。
     * 所以退回原地 seek 循环。
     */
    private void startAbLoop(final ImageItem it, final FrameIndex fi, final int aIdx, final int bIdx) {
        long aUs = fi.ptsUs(aIdx);
        long bUs = fi.ptsUs(bIdx);
        abA = aUs / 1000L;
        abB = bUs / 1000L;
        abOn = true;
        loopOn = false;
        applyVideoOptions();
        seekToExact(abA);
        if (!vPlaying()) {
            vStart();
        }
        updateTools();
        Toast.makeText(this, "A-B 循环已开", Toast.LENGTH_SHORT).show();
    }

    /** 清掉 A-B */
    private void clearAbLoop() {
        abOn = false;
        abA = abB = -1;
        applyVideoOptions();
        updateTools();
    }

    private void updateVideoFor(int index) {
        ImageItem it = index >= 0 && index < images.size() ? images.get(index) : null;
        boolean video = it != null && it.isVideo;
        if (editPill != null) {
            editPill.setVisibility(video ? View.GONE : View.VISIBLE);
        }
        // 删除对视频同样有用,不再跟着视频隐藏
        if (playing) {
            if (video) {
                if (it.key().equals(videoKey)) {
                    // 同一个视频(比如刚触发过一次重新布局):继续播,别动
                    playButton.setVisibility(View.GONE);
                    return;
                }
                // 连续两个视频:不拆播放层,直接换源。
                // 拆层会让 SurfaceView 重新创建 -> 黑一帧 + 闪一下封面,观感就是"跳"
                playVideo(true);
                return;
            }
            exitVideo();
        }
        if (video) {
            playVideo(false);     // 自用:翻到视频就直接播,不用再点一下
        } else {
            playButton.setVisibility(View.GONE);
        }
    }

    private void playVideo() {
        playVideo(false);
    }

    /**
     * @param seamless true = 从另一个视频切过来。这时播放层保持可见、Surface 不重建,
     *                 只换数据源,靠上一帧的画面撑着,直到新视频出画面 —— 消除"跳/黑闪"。
     */
    private void playVideo(final boolean seamless) {
        final ImageItem it = current();
        if (it == null || !it.isVideo) {
            return;
        }
        try {
            playing = true;
            if (!it.key().equals(videoKey)) {
                errorRetriedKey = null;   // 换视频了,重试机会重新给
                // 换视频:上一个视频的 A-B 不能带过来(以前会带过来,结果新视频也在 A-B 循环)
                abOn = false;
                abA = abB = -1;
            }
            videoKey = it.key();
            playButton.setVisibility(View.GONE);
            updateTools();
            applyVideoOrientation();   // 视频:跟着陀螺仪自动横竖屏
            if (!seamless) {
                // 首帧还没出来之前先别铺黑:让底下的图片透出来,避免"黑屏一闪"
                videoLayer.setBackgroundColor(0x00000000);
                videoLayer.setAlpha(0f);
                videoLayer.animate().alpha(1f).setDuration(150).start();
            }
            videoLayer.setVisibility(View.VISIBLE);
            setVideoPanelVisible(true);
            openMedia(it);
            showChromeThenAutoHide();
        } catch (Throwable t) {
            exitVideo();
            Toast.makeText(this, "播放失败:" + t, Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ 播放器(MediaPlayer + TextureView)

    /** 换源开播。TextureView 不会被拆掉,所以视频之间切换看不到黑帧 */
    private void openMedia(final ImageItem it) {
        releasePlayer();
        resetVideoZoom();
        try {
            final MediaPlayer mp = new MediaPlayer();
            player = mp;
            try {
                mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
            } catch (Throwable ignored) {
            }
            if (textureReady && videoSurface != null) {
                mp.setSurface(videoSurface);
            }
            mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer p, int what, int extra) {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && videoLayer != null) {
                        // 画面真正上屏了才铺黑,避免"黑屏闪一下"
                        videoLayer.setBackgroundColor(0xFF000000);
                    }
                    return false;
                }
            });
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer p) {
                    try {
                        if (videoSeek != null) {
                            videoSeek.setMax(Math.max(1, p.getDuration()));
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        p.setLooping(loopOn);
                    } catch (Throwable ignored) {
                    }
                    applyVideoSize(p);
                    p.start();
                    if (abOn && abA > 0) {
                        seekToExact(abA);
                    }
                    updateTools();
                    panelHandler.removeCallbacks(playTick);
                    panelHandler.post(playTick);
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer p) {
                    if (abOn && abA >= 0) {
                        vSeek((int) abA);
                        vStart();
                        return;
                    }
                    // 播完:收掉播放层,回到封面
                    exitVideo();
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer p, int what, int extra) {
                    // Surface 刚建好/刚重建的那一瞬间,个别 ROM 的解码器会报一次错。
                    // 同一个视频先自动重开一次,真的不行再告诉用户。
                    if (!it.key().equals(errorRetriedKey)) {
                        errorRetriedKey = it.key();
                        panelHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (playing) {
                                    openMedia(it);
                                }
                            }
                        }, 150);
                        return true;
                    }
                    exitVideo();
                    Toast.makeText(ViewerActivity.this,
                            "系统解码器放不了这个视频(" + Decoder.formatLabel(it.mime) + ")",
                            Toast.LENGTH_LONG).show();
                    return true;
                }
            });
            mp.setDataSource(this, it.uri());
            if (textureReady && videoSurface != null) {
                mp.prepareAsync();
            } else {
                // 关键:视频没有 Surface 就去 prepare,部分解码器会直接报错
                // (表现就是"点开视频先说放不了,手动再点一次又能放")。
                // 这里先挂着,等 onSurfaceTextureAvailable 补挂 Surface 之后再 prepare。
                pendingPrepare = mp;
            }
        } catch (Throwable t) {
            exitVideo();
            Toast.makeText(this, "播放失败:" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void releasePlayer() {
        MediaPlayer p = player;
        player = null;
        pendingPrepare = null;
        try {
            if (p != null) {
                if (p.isPlaying()) {
                    p.stop();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (p != null) {
                p.reset();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (p != null) {
                p.release();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * TextureView 会把画面拉伸铺满自己,所以要按视频的宽高比把 TextureView 的尺寸调好,
     * 否则画面会被拉扁(SurfaceView 版的 VideoView 自带 letterbox,TextureView 没有)。
     */
    private void applyVideoSize(MediaPlayer mp) {
        if (mp == null || videoTexture == null || videoLayer == null) {
            return;
        }
        final int vw = mp.getVideoWidth();
        final int vh = mp.getVideoHeight();
        final int cw = videoLayer.getWidth();
        final int ch = videoLayer.getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }
        if (cw <= 0 || ch <= 0) {
            videoLayer.post(new Runnable() {
                @Override
                public void run() {
                    applyVideoSize(player);
                }
            });
            return;
        }
        float scale = Math.min((float) cw / vw, (float) ch / vh);
        int w = Math.max(1, Math.round(vw * scale));
        int h = Math.max(1, Math.round(vh * scale));
        try {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoTexture.getLayoutParams();
            if (lp == null) {
                lp = new FrameLayout.LayoutParams(w, h);
            }
            lp.width = w;
            lp.height = h;
            lp.gravity = Gravity.CENTER;
            videoTexture.setLayoutParams(lp);
        } catch (Throwable ignored) {
        }
        clampVideoTranslation();
    }

    // ---- 播放器状态的小包装(任何时候都不许 NPE) ----

    private int vPos() {
        try {
            return player == null ? 0 : player.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    private int vDur() {
        try {
            return player == null ? 0 : player.getDuration();
        } catch (Throwable t) {
            return 0;
        }
    }

    private boolean vPlaying() {
        try {
            return player != null && player.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private void vStart() {
        try {
            if (player != null) {
                player.start();
            }
        } catch (Throwable ignored) {
        }
        updateTools();
    }

    private void vPause() {
        try {
            if (player != null) {
                player.pause();
            }
        } catch (Throwable ignored) {
        }
        updateTools();
    }

    private void vSeek(int ms) {
        seekToExact(Math.max(0, ms));
    }

    // ---- 双指缩放 / 平移 ----

    private void setVideoScale(float s) {
        if (videoTexture == null) {
            return;
        }
        float v = Math.max(1f, Math.min(5f, s));   // 视频也放到 500%
        videoScaleValue = v;
        videoTexture.setScaleX(v);
        videoTexture.setScaleY(v);
        if (v <= 1.001f) {
            videoScaleValue = 1f;
            videoTexture.setTranslationX(0f);
            videoTexture.setTranslationY(0f);
        } else {
            clampVideoTranslation();
        }
    }

    private void panBy(float dx, float dy) {
        if (videoTexture == null || videoScaleValue <= 1.01f) {
            return;
        }
        videoTexture.setTranslationX(videoTexture.getTranslationX() + dx);
        videoTexture.setTranslationY(videoTexture.getTranslationY() + dy);
        clampVideoTranslation();
    }

    private void clampVideoTranslation() {
        if (videoTexture == null) {
            return;
        }
        float maxX = Math.max(0f, videoTexture.getWidth() * (videoScaleValue - 1f) / 2f);
        float maxY = Math.max(0f, videoTexture.getHeight() * (videoScaleValue - 1f) / 2f);
        float tx = Math.max(-maxX, Math.min(maxX, videoTexture.getTranslationX()));
        float ty = Math.max(-maxY, Math.min(maxY, videoTexture.getTranslationY()));
        videoTexture.setTranslationX(tx);
        videoTexture.setTranslationY(ty);
    }

    private void resetVideoZoom() {
        setVideoScale(1f);
    }

    private void exitVideo() {
        playing = false;
        videoKey = null;
        abOn = false;
        abA = abB = -1;
        panelHandler.removeCallbacks(playTick);
        setVideoPanelVisible(false);
        restoreOrientation();
        releasePlayer();
        resetVideoZoom();
        if (videoLayer != null) {
            videoLayer.setVisibility(View.GONE);
        }
        if (playButton != null) {
            ImageItem it = current();
            playButton.setVisibility(it != null && it.isVideo ? View.VISIBLE : View.GONE);
        }
    }

    private void updateInfo(int index, int count) {
        counter.setText((index + 1) + " / " + count);
        if (images.isEmpty()) {
            info.setText("");
            return;
        }
        ImageItem it = images.get(Math.max(0, Math.min(index, images.size() - 1)));
        StringBuilder sb = new StringBuilder();
        if (!it.name.isEmpty()) {
            sb.append(it.name);
        }
        String date = ImageStore.formatDate(it.dateAdded);
        if (!date.isEmpty()) {
            sb.append(sb.length() > 0 ? "\n" : "").append(date);
        }
        StringBuilder meta = new StringBuilder();
        if (it.isVideo) {
            String d = ImageStore.formatDuration(it.durationMs);
            meta.append(d.isEmpty() ? "视频" : "视频  " + d);
        }
        if (it.width > 0 && it.height > 0) {
            meta.append(it.width).append("×").append(it.height);
        }
        String size = ImageStore.formatSize(it.size);
        if (!size.isEmpty()) {
            meta.append(meta.length() > 0 ? "  ·  " : "").append(size);
        }
        if (!it.mime.isEmpty()) {
            meta.append(meta.length() > 0 ? "  ·  " : "").append(Decoder.formatLabel(it.mime));
        }
        if (meta.length() > 0) {
            sb.append("\n").append(meta);
        }
        info.setText(sb.toString());
    }

    /**
     * 只动画显示/隐藏自己的顶栏底栏,**不动系统栏**。
     *
     * 之前用的是 SYSTEM_UI_FLAG_IMMERSIVE_STICKY(沉浸式)。沉浸式下,
     * 从屏幕边缘往里滑的第一下会被系统拿去"唤出系统栏",返回手势要划好几次才生效 ——
     * 自用没必要为这点全屏感牺牲手感,这里改成始终保留系统栏。
     */
    private void setChrome(boolean show) {
        chrome = show;
        float target = show ? 1f : 0f;
        if (show) {
            topBar.setVisibility(View.VISIBLE);
            bottomBar.setVisibility(View.VISIBLE);
            topBar.animate().alpha(1f).setDuration(160).start();
            bottomBar.animate().alpha(1f).setDuration(160).start();
            handler.removeCallbacks(hideChrome);
            handler.postDelayed(hideChrome, 2600);
        } else {
            topBar.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!chrome) {
                        topBar.setVisibility(View.INVISIBLE);
                    }
                }
            }).start();
            bottomBar.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if (!chrome) {
                        bottomBar.setVisibility(View.INVISIBLE);
                    }
                }
            }).start();
        }
        topBar.animate().setDuration(160).setStartDelay(0);
    }

    /** 列表指纹:数量 + 首尾条目的 key(比逐条比较便宜得多) */
    private static String sigOf(ArrayList<ImageItem> l) {
        if (l == null || l.isEmpty()) {
            return "0";
        }
        return l.size() + ":" + l.get(0).key() + ":" + l.get(l.size() - 1).key();
    }

    private ImageItem current() {
        return pager == null ? null : pager.current();
    }

    private void openEditor() {
        ImageItem it = current();
        if (it == null) {
            return;
        }
        handler.removeCallbacks(hideChrome);
        try {
            Intent i = new Intent(this, EditActivity.class);
            i.putExtra("bucket", bucketId);
            i.putExtra("index", pager.getIndex());
            startActivityForResult(i, REQ_EDIT);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开编辑器:" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void share() {
        ImageItem it = current();
        if (it == null) {
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(it.mime.isEmpty() ? "image/*" : it.mime);
            i.putExtra(Intent.EXTRA_STREAM, it.uri());
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "分享图片"));
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的分享应用", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ 删除当前这一张

    private void confirmDeleteCurrent() {
        final ImageItem it = current();
        if (it == null) {
            return;
        }
        final ArrayList<ImageItem> one = new ArrayList<ImageItem>();
        one.add(it);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(it.isVideo ? "删除这个视频?" : "删除这张照片?")
                .setNegativeButton("取消", null);
        if (store.trashSupported()) {
            b.setMessage("移到回收站可以随时恢复,不复制、不搬运任何数据。\n"
                    + "回收站入口:相册首页右上角「⋯」→ 回收站。");
            b.setNeutralButton("彻底删除", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    permanentDelete(one);
                }
            });
            b.setPositiveButton("移到回收站", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    if (!MediaOps.trash(ViewerActivity.this, one)) {
                        Toast.makeText(ViewerActivity.this,
                                "这台设备不支持系统回收站", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } else {
            b.setMessage("删除后不可恢复。");
            b.setPositiveButton("删除", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    permanentDelete(one);
                }
            });
        }
        b.show();
    }

    private void permanentDelete(ArrayList<ImageItem> items) {
        MediaOps.delete(this, items, new MediaOps.Done() {
            @Override
            public void done(int success, int failed) {
                afterDeleted(success > 0 ? "已删除" : "删除失败");
            }
        });
    }

    /** 删掉之后:这一张从列表里摘掉,直接翻到下一张;删空了就退出 */
    private void afterDeleted(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                Toast.makeText(ViewerActivity.this, msg, Toast.LENGTH_SHORT).show();
                if (playing) {
                    exitVideo();
                }
                ImageItem cur = current();
                ArrayList<ImageItem> rest = new ArrayList<ImageItem>();
                if (images != null) {
                    rest.addAll(images);
                }
                if (cur != null) {
                    for (int i = 0; i < rest.size(); i++) {
                        if (cur.key().equals(rest.get(i).key())) {
                            rest.remove(i);
                            break;
                        }
                    }
                }
                images = rest;
                listSig = sigOf(images);
                if (images.isEmpty()) {
                    finish();
                    return;
                }
                int idx = Math.max(0, Math.min(pager.getIndex(), images.size() - 1));
                pager.setSource(new PhotoPagerView.Source() {
                    @Override
                    public int count() {
                        return images.size();
                    }

                    @Override
                    public ImageItem itemAt(int i) {
                        return images.get(i);
                    }
                }, idx);
                updateInfo(idx, images.size());
                if (!groupMode) {
                    // 相册那边也要把这张去掉
                    store.invalidate();
                    store.load(true, ViewerActivity.this);
                }
            }
        });
    }

    /** 上一次"返回"处理掉的时间,用来吃掉手势返回的重复投递 */
    private long lastBackAt;

    @Override
    public void onBackPressed() {
        long now = android.os.SystemClock.uptimeMillis();
        boolean videoOpen = playing
                || (videoLayer != null && videoLayer.getVisibility() == View.VISIBLE);
        if (videoOpen) {
            // 第一下返回:只退出播放(回到封面,留在本页),不退出整个看图页
            exitVideo();
            lastBackAt = now;
            showChromeThenAutoHide();   // 让顶栏(含返回箭头)露出来,能看出还留在本页
            return;
        }
        // 有些 ROM 一次手势返回会连送两次 onBackPressed ——
        // 那样就变成"一下退两层",直接在相册网格上。这里吃掉紧跟着的第二下。
        if (now - lastBackAt < 700) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == MediaOps.REQ_TRASH) {
            if (res == RESULT_OK) {
                afterDeleted("已移到回收站");
            }
            return;
        }
        if (req == MediaOps.REQ_DELETE) {
            if (res == RESULT_OK) {
                afterDeleted("已删除");
            }
            return;
        }
        if (req == REQ_EDIT && res == RESULT_OK) {
            // 编辑保存了:强制重建索引(新图片马上进相册,不用退回首页再进)
            store.invalidate();
            store.load(true, this);
        }
    }

    /** 索引重建完成后:刷新列表,并尽量停在原来那张上 */
    @Override
    public void onStoreReady(boolean ok) {
        if (isFinishing() || pager == null) {
            return;
        }
        try {
            refreshFromStore();
        } catch (Throwable ignored) {
            // 刷新出问题也不能把正在看图的人踢回桌面
        }
    }

    private ArrayList<ImageItem> withFilter(ArrayList<ImageItem> base) {
        if (!likeOnly) {
            return base;
        }
        ArrayList<ImageItem> out = new ArrayList<ImageItem>();
        for (int i = 0; i < base.size(); i++) {
            if (Prefs.isLiked(this, base.get(i).key())) {
                out.add(base.get(i));
            }
        }
        return out;
    }

    private void refreshFromStore() {
        if (groupMode) {
            return;      // 临时的一组照片,不跟着相册重排
        }
        ImageItem cur = pager.current();
        String curKey = cur == null ? null : cur.key();
        int keep = pager.getIndex();
        ArrayList<ImageItem> now = withFilter(store.imagesOf(bucketId));
        String sig = sigOf(now);
        if (sig.equals(listSig)) {
            return;   // 内容没变:不要重新绑定,免得正在看的图闪一下
        }
        listSig = sig;
        images = now;
        if (images.isEmpty()) {
            return;
        }
        int idx = keep;
        if (curKey != null) {
            for (int i = 0; i < images.size(); i++) {
                if (curKey.equals(images.get(i).key())) {
                    idx = i;
                    break;
                }
            }
        }
        idx = Math.max(0, Math.min(idx, images.size() - 1));
        pager.setSource(new PhotoPagerView.Source() {
            @Override
            public int count() {
                return images.size();
            }

            @Override
            public ImageItem itemAt(int i) {
                return images.get(i);
            }
        }, idx);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        store.load(false, this);
        showChromeThenAutoHide();
        // 从后台回来时如果还在播放,把控制器露出来
        if (playing && player != null) {
            try {
                if (vDur() > 0) {
                    setVideoPanelVisible(true);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(hideChrome);
        if (playing) {
            try {
                vPause();
            } catch (Throwable ignored) {
            }
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        panelHandler.removeCallbacksAndMessages(null);
        store.removeListener(this);
        exitVideo();
        try {
            if (videoSurface != null) {
                videoSurface.release();
                videoSurface = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}

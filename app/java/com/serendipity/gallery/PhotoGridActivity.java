package com.serendipity.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.ContentValues;
import android.content.Intent;
import android.app.WallpaperManager;
import android.provider.MediaStore;
import android.widget.EditText;
import android.widget.PopupWindow;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;

/** 相册内的缩略图网格 + 多选(分享/移动/删除) */
public class PhotoGridActivity extends Activity implements ImageStore.Listener, ExportBus.L {

    private static final String STATE_POS = "pos";
    private static final int REQ_TRIM = 4301;

    private ImageStore store;
    private long bucketId = ImageStore.ALL_ID;
    private ArrayList<ImageItem> images = new ArrayList<ImageItem>();
    private int cellPx;
    private int appliedCell = -1;
    private int appliedColumns = -1;
    private int columns = 3;
    private boolean pinchInvert = false;

    private PinchGridView grid;
    /** 快速滚动条:默认藏起来,快速滑动才现身(只在相册内,相册列表不做) */
    private FastBar fastBar;
    private CellAdapter adapter;
    private TextView title, sub, action;
    private View bottomBar;
    /** 只看 Like */
    private boolean likeOnly;
    private ImageView likeBtn;
    private ImageView moreBtn;
    /** 改名/改时间的写入授权回来之后要重做的事 */
    private ContentValues pendingCv;
    private ArrayList<Uri> pendingUris;
    private String pendingMsg;
    private TextView emptyView;
    private int restorePos = -1;

    private boolean selecting = false;
    /** 选择集用 key()("i12"/"v12")—— 图片和视频的 MediaStore id 会重复 */
    private final LinkedHashSet<String> selected = new LinkedHashSet<String>();
    private ArrayList<ImageItem> pendingMove;
    private TextView act1, act2, act3, act4;
    /** 只看"本相册内内容一样"的那些(哈希一致) */
    private boolean sameOnly;
    private final java.util.HashSet<String> sameKeys = new java.util.HashSet<String>();
    /** key → 内容哈希,开着"相似"时按它排序,同哈希的自然挨在一起 */
    private final java.util.HashMap<String, String> sameHash =
            new java.util.HashMap<String, String>();
    private boolean sameBusy;
    private TextView sameBtn;
    private boolean trashMode = false;
    /** 进来只是为了给相册选一张封面 */
    private boolean pickCover = false;
    private String pendingRelPath;
    /** 从"相同内容/重复照片"点文件夹跳过来时,要定位到的那张 */
    private String focusKey;
    private int hiPos = -1;
    private int focusTries;
    private boolean focusDone;

    // ------------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = ImageStore.get(this);
        bucketId = getIntent().getLongExtra("bucket", ImageStore.ALL_ID);
        pickCover = getIntent().getBooleanExtra("pick_cover", false);
        focusKey = getIntent().getStringExtra("focus");
        trashMode = bucketId == ImageStore.TRASH_ID;
        if (b != null) {
            restorePos = b.getInt(STATE_POS, -1);
        }
        applyLikeFilter();

        columns = Prefs.columns(this);
        pinchInvert = Prefs.pinchInvert(this);
        cellPx = cellForWidth(getResources().getDisplayMetrics().widthPixels, columns);

        buildUi();
        if (trashMode) {
            store.loadTrash(this);   // 回收站单独查(系统 trash 标记)
        } else if (!store.loaded) {
            store.load(false, this);
        }
        if (restorePos > 0) {
            grid.setSelection(restorePos);
        }
    }

    private void setCoverAndBack(ImageItem it) {
        Prefs.setCoverKey(this, bucketId, it.key());
        Toast.makeText(this, "已设为相册封面", Toast.LENGTH_SHORT).show();
        store.invalidate();
        store.load(true, null);
        setResult(RESULT_OK);
        finish();
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        grid = new PinchGridView(this);
        grid.setVerticalSpacing(gapPx());
        grid.setHorizontalSpacing(gapPx());
        grid.setPadding(gapPx(), gapPx(), gapPx(), Ui.dp(this, 90));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        grid.setFastScrollEnabled(false);   // 不要滑轨:滑轨会挡住它附近的格子,点不中
        // 定位过来的亮边一直留着,直到用户自己碰一下屏幕
        grid.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (hiPos >= 0 && e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    hiPos = -1;
                    grid.invalidateViews();
                }
                return false;
            }
        });
        adapter = new CellAdapter();
        grid.setAdapter(adapter);
        syncGrid(true);
        grid.setOnPinchStep(new PinchGridView.OnPinchStep() {
            @Override
            public void onPinchStep(int direction) {
                int dir = pinchInvert ? -direction : direction;
                int next = Math.max(1, Math.min(5, columns + dir));
                if (next != columns) {
                    applyColumns(next, true);
                }
            }
        });
        grid.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> p, View v, int position, long id) {
                ImageItem it = adapter.getItem(position);
                if (it == null) {
                    return;
                }
                if (pickCover) {
                    setCoverAndBack(it);
                    return;
                }
                if (selecting) {
                    toggle(it);
                } else {
                    Intent i = new Intent(PhotoGridActivity.this, ViewerActivity.class);
                    i.putExtra("bucket", bucketId);
                    i.putExtra("index", position);
                    i.putExtra("key", it.key());
                    i.putExtra("like_only", likeOnly);
                    startActivity(i);
                }
            }
        });
        grid.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, int position, long id) {
                ImageItem it = adapter.getItem(position);
                if (it == null) {
                    return false;
                }
                if (pickCover) {
                    return true;
                }
                // 长按直接选中这一张,并在原地弹出操作菜单(不用再去点右上角)
                if (!selecting) {
                    enterSelection();
                }
                selected.clear();
                selected.add(it.key());
                refreshSelectionUi();
                showActionMenuForCell(v);
                return true;
            }
        });
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE && fastBar != null) {
                    fastBar.onScrollStateIdle();
                }
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
                if (fastBar != null) {
                    fastBar.onGridScrolled(first, visible, total);
                }
            }
        });
        content.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fastBar = new FastBar(this, new FastBar.Host() {
            @Override
            public int count() {
                return images == null ? 0 : images.size();
            }

            @Override
            public int firstVisible() {
                return grid == null ? 0 : grid.getFirstVisiblePosition();
            }

            @Override
            public void jumpTo(int position) {
                try {
                    grid.setSelection(position);
                } catch (Throwable ignored) {
                }
            }
        });
        FrameLayout.LayoutParams fbp = new FrameLayout.LayoutParams(
                Ui.dp(this, 96), ViewGroup.LayoutParams.MATCH_PARENT);
        fbp.gravity = Gravity.RIGHT;
        content.addView(fastBar, fbp);
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if (r - l <= 0) {
                    return;
                }
                syncGrid(false);
            }
        });

        emptyView = Ui.text(this, 14, Ui.SUB, false);
        emptyView.setText("相册是空的");
        emptyView.setPadding(Ui.dp(this, 32), 0, Ui.dp(this, 32), 0);
        emptyView.setLineSpacing(Ui.dpf(this, 4), 1f);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bottomBar = buildBottomBar();
        bottomBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        blp.leftMargin = Ui.dp(this, 14);
        blp.rightMargin = Ui.dp(this, 14);
        blp.bottomMargin = Ui.dp(this, 18);
        content.addView(bottomBar, blp);

        setContentView(root);
    }

    private int navigationBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private View buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(Ui.dp(this, 6), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 6));

        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_back);
        back.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        back.setBackground(Ui.rippleCircle(0x33FFFFFF));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selecting) {
                    exitSelection();
                } else {
                    finish();
                }
            }
        });
        h.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 8);
        h.addView(texts, tlp);

        title = Ui.text(this, 19, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(title);

        sub = Ui.text(this, 12, Ui.SUB, false);
        texts.addView(sub);

        likeBtn = new ImageView(this);
        likeBtn.setImageResource(R.drawable.ic_heart);
        likeBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        likeBtn.setBackground(Ui.rippleCircle(0x33FFFFFF));
        likeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                likeOnly = !likeOnly;
                applyLikeFilter();
                updateHeader();
                refreshGridData();
                emptyView.setText(likeOnly ? "还没有 Like 的内容\n\n长按或选中后点「操作 → Like」" : "相册是空的");
                emptyView.setVisibility(images.isEmpty() ? View.VISIBLE : View.GONE);
                grid.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
                Toast.makeText(PhotoGridActivity.this,
                        likeOnly ? "只看 Like" : "显示全部", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 38), Ui.dp(this, 38));
        hlp.rightMargin = Ui.dp(this, 2);
        h.addView(likeBtn, hlp);

        // 这里原来放"每行几列"的按钮 —— 捏合就能改列数,那个按钮是多余的,
        // 换成一个真的有用的开关:只看本相册里内容一样的
        sameBtn = Ui.text(this, 12, Ui.SUB, true);
        sameBtn.setText("相似");
        sameBtn.setGravity(Gravity.CENTER);
        sameBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 10), Ui.dp(this, 7));
        sameBtn.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 18)));
        sameBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSameOnly();
            }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.rightMargin = Ui.dp(this, 4);
        h.addView(sameBtn, glp);

        action = Ui.text(this, 13, Ui.ACCENT, true);
        action.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12));
        action.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 18)));
        action.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSortMenu();
            }
        });
        h.addView(action);

        moreBtn = new ImageView(this);
        moreBtn.setImageResource(R.drawable.ic_more);
        moreBtn.setPadding(Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9));
        moreBtn.setBackground(Ui.rippleCircle(0x33FFFFFF));
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showActionMenu(v);
            }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 36), Ui.dp(this, 36));
        mlp.leftMargin = Ui.dp(this, 2);
        h.addView(moreBtn, mlp);

        updateHeader();
        return h;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(Ui.glass(0xD92A2A33, 0xB318181E, Ui.dpf(this, 22)));
        bar.setElevation(Ui.dpf(this, 8));
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));

        act1 = barButton("分享", Ui.TEXT, null);
        act2 = barButton("移动", Ui.TEXT, null);
        act3 = barButton("删除", Ui.DANGER, null);
        act4 = barButton("封面", Ui.ACCENT, null);
        bar.addView(act1, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f));
        bar.addView(act2, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f));
        bar.addView(act3, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f));
        bar.addView(act4, new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f));
        refreshActions();
        return bar;
    }

    private TextView barButton(String label, int color, View.OnClickListener l) {
        TextView t = Ui.text(this, 14, color, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 16)));
        t.setOnClickListener(l);
        return t;
    }

    // ------------------------------------------------------------------ 布局

    private int gapPx() {
        return Ui.dp(this, 4);
    }

    /** 按网格实际可用宽度算每格边长(留 2px 余量,避免四舍五入后挤掉一列) */
    private int cellForWidth(int w, int n) {
        if (w <= 0) {
            w = getResources().getDisplayMetrics().widthPixels;
        }
        n = Math.max(1, n);
        int gap = gapPx();
        int avail = w - gap * 2 - gap * (n - 1) - 2;
        return Math.max(1, avail / n);
    }

    /**
     * 把列数 / 列宽 / 格子边长一次性对齐。
     *
     * 之前的写法只调了 setNumColumns,完全不碰列宽 —— GridView 会自己"量"出一个列宽,
     * 一旦这个量和我们算的格子尺寸对不上,就会出现"标称 2 列、实际只画 1 列"(列被挤出屏幕)。
     * 现在:① 显式 setColumnWidth;② 用 STRETCH_COLUMN_WIDTH 让 GridView 按列数把宽度摊平;
     * ③ 布局完成后再校验一次 getNumColumns(),不一致就立刻纠正。
     */
    private void syncGrid(boolean force) {
        if (grid == null) {
            return;
        }
        int w = grid.getWidth();
        int cell = cellForWidth(w, columns);
        if (!force && cell == appliedCell && columns == appliedColumns) {
            return;
        }
        appliedCell = cell;
        appliedColumns = columns;
        cellPx = cell;

        if (grid.getNumColumns() != columns) {
            grid.setNumColumns(columns);
        }
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setColumnWidth(cellPx);
        refreshGridData();
        grid.requestLayout();
        updateHeader();
    }

    private void showColumnDialog() {
        final String[] items = {
                "单行(1 列 · 大图)", "2 列", "3 列", "4 列", "5 列",
                pinchInvert ? "捏合方向:外滑=图变大(点击恢复默认)" : "捏合方向:外滑=图变小(点击反转)"
        };
        int sel = Math.max(0, Math.min(4, columns - 1));
        new AlertDialog.Builder(this)
                .setTitle("每行显示 · 现在 " + columns + " 列 / 每格 " + cellPx + "px")
                .setSingleChoiceItems(items, sel, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        if (which == 5) {
                            pinchInvert = !pinchInvert;
                            Prefs.setPinchInvert(PhotoGridActivity.this, pinchInvert);
                            Toast.makeText(PhotoGridActivity.this,
                                    pinchInvert ? "已反转:外滑 = 图变大" : "已恢复默认:外滑 = 图变小",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            applyColumns(which + 1);
                        }
                    }
                })
                .show();
    }

    private void applyColumns(int n) {
        applyColumns(n, false);
    }

    /**
     * 统一的数据刷新入口。
     *
     * 这里必须用字段 adapter(而不是临时 new 一个),否则 notifyDataSetChanged()
     * 会发到一个已经不在屏幕上的适配器实例上 —— 界面看起来"永远不刷新",
     * 只有退出相册再进来(重新 onCreate)才看得到变化。
     */
    /** 只看 Like 时,把 images 换成过滤后的副本 */
    private void applyLikeFilter() {
        ArrayList<ImageItem> base = trashMode ? store.trashed : store.imagesOf(bucketId);
        int ov = Prefs.sortInAlbumFor(this, bucketId);
        if (ov >= 0) {
            base = new ArrayList<ImageItem>(base);
            Sorter.sortImages(base, ov);
        }
        if (!likeOnly && !sameOnly) {
            images = base;
            return;
        }
        ArrayList<ImageItem> out = new ArrayList<ImageItem>();
        for (int i = 0; i < base.size(); i++) {
            String k = base.get(i).key();
            if (likeOnly && !Prefs.isLiked(this, k)) {
                continue;
            }
            if (sameOnly && !sameKeys.contains(k)) {
                continue;
            }
            out.add(base.get(i));
        }
        if (sameOnly) {
            // 按哈希值排:同一份内容的几份一定会挨在一起,扫一眼就能看出哪几张是一伙的。
            // 同一个哈希内部保持相册原来的顺序(Collections.sort 是稳定排序)
            java.util.Collections.sort(out, new java.util.Comparator<ImageItem>() {
                @Override
                public int compare(ImageItem a, ImageItem b) {
                    String ha = sameHash.get(a.key());
                    String hb = sameHash.get(b.key());
                    if (ha == null) {
                        return hb == null ? 0 : 1;
                    }
                    if (hb == null) {
                        return -1;
                    }
                    return ha.compareTo(hb);
                }
            });
        }
        images = out;
    }

    /** 「相似」开关:只看这个相册里内容一样的(哈希一致),不跨相册 */
    private void toggleSameOnly() {
        if (sameBusy) {
            return;
        }
        if (sameOnly) {
            sameOnly = false;
            sameHash.clear();
            applyLikeFilter();
            refreshGridData();
            updateHeader();
            emptyView.setVisibility(images.isEmpty() ? View.VISIBLE : View.GONE);
            grid.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
            Toast.makeText(this, "显示全部", Toast.LENGTH_SHORT).show();
            return;
        }
        sameBusy = true;
        Toast.makeText(this, "正在比对这个相册里的内容…", Toast.LENGTH_SHORT).show();
        final ArrayList<ImageItem> pool =
                new ArrayList<ImageItem>(trashMode ? store.trashed : store.imagesOf(bucketId));
        DupScan.sameInAlbum(getApplicationContext(), pool, new DupScan.KeySet() {
            @Override
            public void onKeys(final boolean ok, final ArrayList<String> keys,
                               final java.util.HashMap<String, String> hashOf,
                               final int hashed) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        sameBusy = false;
                        if (isFinishing()) {
                            return;
                        }
                        if (keys.isEmpty()) {
                            Toast.makeText(PhotoGridActivity.this,
                                    "这个相册里没有内容一样的文件", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        sameKeys.clear();
                        sameKeys.addAll(keys);
                        sameHash.clear();
                        if (hashOf != null) {
                            sameHash.putAll(hashOf);
                        }
                        sameOnly = true;
                        applyLikeFilter();
                        refreshGridData();
                        updateHeader();
                        emptyView.setVisibility(images.isEmpty() ? View.VISIBLE : View.GONE);
                        grid.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
                        int groups = 0;
                        Toast.makeText(PhotoGridActivity.this,
                                "只看内容一样的:" + keys.size() + " 个文件,已按哈希值排"
                                        + (hashed > 0 ? "(新算了 " + hashed + " 个)" : ""),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void refreshGridData() {
        if (adapter == null || grid == null) {
            return;
        }
        try {
            if (grid.getAdapter() != adapter) {
                grid.setAdapter(adapter);
            }
            adapter.notifyDataSetChanged();
        } catch (Throwable ignored) {
        }
        tryFocus();
    }

    /** 数据一到位就瞬间跳过去,不用长距离平滑滚动(那个会疯狂请求缩略图) */
    private void tryFocus() {
        if (focusDone || focusKey == null || grid == null || images == null) {
            return;
        }
        if (focusTries++ > 6) {
            focusDone = true;
            return;
        }
        int idx = -1;
        for (int i = 0; i < images.size(); i++) {
            if (focusKey.equals(images.get(i).key())) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return;
        }
        focusDone = true;
        final int pos = idx;
        grid.post(new Runnable() {
            @Override
            public void run() {
                hiPos = pos;
                grid.setSelection(pos);
            }
        });
    }

    private void applyColumns(int n, boolean fromGesture) {
        n = Math.max(1, Math.min(5, n));
        if (n == columns) {
            return;
        }
        final int first = grid.getFirstVisiblePosition();
        columns = n;
        Prefs.setColumns(this, n);
        syncGrid(true);
        if (first > 0) {
            grid.setSelection(first);
        }
        // 再补一次:GridView 偶发会保留上一次布局算出的列宽,补一帧能保证列数真的生效
        grid.post(new Runnable() {
            @Override
            public void run() {
                syncGrid(true);
                if (first > 0) {
                    grid.setSelection(first);
                }
            }
        });
        if (fromGesture) {
            Toast.makeText(this, n == 1 ? "单行 · 大图" : ("每行 " + n + " 张"),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** 普通相册:分享/移动/删除(+选中一张时:设为封面);回收站:分享/恢复/彻底删除 */
    private void refreshActions() {
        if (act1 == null) {
            return;
        }
        // "封面"只在普通相册里、且只选了一张时出现
        if (act4 != null) {
            boolean single = !trashMode && selected.size() == 1;
            act4.setVisibility(single ? View.VISIBLE : View.GONE);
            act4.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setAsCover();
                }
            });
        }
        act1.setText("分享");
        act1.setTextColor(Ui.TEXT);
        act1.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareSelected();
            }
        });
        if (trashMode) {
            act2.setText("恢复");
            act2.setTextColor(Ui.ACCENT);
            act2.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    restoreSelected();
                }
            });
            act3.setText("彻底删除");
            act3.setTextColor(Ui.DANGER);
            act3.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmPermanentDelete();
                }
            });
        } else {
            act2.setText("移动");
            act2.setTextColor(Ui.TEXT);
            act2.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    moveSelected();
                }
            });
            act3.setText("删除");
            act3.setTextColor(Ui.DANGER);
            act3.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete();
                }
            });
        }
    }

    // ------------------------------------------------------------------ 选择状态

    private void enterSelection() {
        selecting = true;
        selected.clear();
        updateHeader();
        refreshGridData();
    }

    private void exitSelection() {
        selecting = false;
        selected.clear();
        bottomBar.animate().alpha(0f).setDuration(140).withEndAction(new Runnable() {
            @Override
            public void run() {
                bottomBar.setVisibility(View.GONE);
            }
        }).start();
        updateHeader();
        refreshGridData();
    }

    private void toggle(ImageItem it) {
        if (!selected.remove(it.key())) {
            selected.add(it.key());
        }
        refreshSelectionUi();
    }

    private void refreshSelectionUi() {
        if (selecting && selected.isEmpty()) {
            exitSelection();
            return;
        }
        refreshActions();
        updateHeader();
        refreshGridData();
    }

    /** 这个相册自己的排序:只影响当前相册,不动别的相册 */
    private void showSortMenu() {
        final int override = Prefs.sortInAlbumFor(this, bucketId);
        final int def = Prefs.sortInAlbum(this);
        final int cur = override >= 0 ? override : def;
        final boolean hasOverride = override >= 0;

        final String[] labels = new String[Sorter.LABELS.length + (hasOverride ? 1 : 0)];
        System.arraycopy(Sorter.LABELS, 0, labels, 0, Sorter.LABELS.length);
        if (hasOverride) {
            labels[labels.length - 1] = "跟随默认(" + Sorter.LABELS[def] + ")";
        }

        new android.app.AlertDialog.Builder(this)
                .setTitle("这个相册的排序")
                .setSingleChoiceItems(labels, cur, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        d.dismiss();
                        if (which >= Sorter.LABELS.length) {
                            // 跟随默认
                            Prefs.setSortInAlbumFor(PhotoGridActivity.this, bucketId, -1);
                            Toast.makeText(PhotoGridActivity.this,
                                    "已跟随默认:" + Sorter.LABELS[def], Toast.LENGTH_SHORT).show();
                        } else {
                            Prefs.setSortInAlbumFor(PhotoGridActivity.this, bucketId, which);
                            Toast.makeText(PhotoGridActivity.this,
                                    "已按「" + Sorter.LABELS[which] + "」排,只影响这个相册",
                                    Toast.LENGTH_SHORT).show();
                        }
                        applyLikeFilter();
                        refreshGridData();
                        updateHeader();
                        if (grid != null) {
                            grid.setSelection(0);
                        }
                    }
                })
                .show();
    }

    private void updateHeader() {
        if (title == null) {
            return;
        }
        if (likeBtn != null) {
            likeBtn.setVisibility(selecting ? View.GONE : View.VISIBLE);
            likeBtn.setColorFilter(likeOnly ? Ui.ACCENT : 0xFFFFFFFF);
        }
        if (sameBtn != null) {
            sameBtn.setVisibility(selecting ? View.GONE : View.VISIBLE);
        }
        if (moreBtn != null) {
            moreBtn.setVisibility(selecting ? View.VISIBLE : View.GONE);
        }
        if (selecting) {
            title.setText("已选择 " + selected.size() + " 项");
            sub.setVisibility(View.GONE);
            // 全选/取消全选挪到长按菜单里了,头部这个位置在选择时先空出来
            action.setVisibility(View.GONE);
        } else {
            action.setVisibility(View.VISIBLE);
            if (sameBtn != null) {
                sameBtn.setTextColor(sameOnly ? 0xFF0B0B0D : Ui.SUB);
                sameBtn.setBackground(sameOnly
                        ? Ui.round(Ui.ACCENT, Ui.dpf(this, 18))
                        : Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 18)));
            }
            title.setText(pickCover ? "选择封面 · 点一张"
                    : (trashMode ? "回收站" : store.nameOf(bucketId)));
            sub.setVisibility(View.VISIBLE);
            sub.setText(trashMode && !store.trashSupported()
                    ? "需要 Android 11 及以上"
                    : ImageStore.formatCount(images.size()) + " · 每行 " + columns);
            action.setText("排序");
        }
    }

    private ArrayList<ImageItem> selectedItems() {
        ArrayList<ImageItem> out = new ArrayList<ImageItem>();
        for (int i = 0; i < images.size(); i++) {
            if (selected.contains(images.get(i).key())) {
                out.add(images.get(i));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 操作

    private void shareSelected() {
        ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.setType("image/*");
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, MediaOps.uris(items));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "分享图片"));
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的分享应用", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmDelete() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("删除 " + items.size() + " 张图片?")
                .setNegativeButton("取消", null);
        if (store.trashSupported()) {
            b.setMessage("移到回收站可以随时恢复,不复制、不搬运任何数据。\n"
                    + "回收站入口:相册首页右上角「⋯」→ 回收站。");
            b.setNeutralButton("彻底删除", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    permanentDelete(items);
                }
            });
            b.setPositiveButton("移到回收站", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    if (!MediaOps.trash(PhotoGridActivity.this, items)) {
                        Toast.makeText(PhotoGridActivity.this, "这台设备不支持系统回收站",
                                Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } else {
            b.setMessage("删除后不可恢复。");
            b.setPositiveButton("删除", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    permanentDelete(items);
                }
            });
        }
        b.show();
    }

    private void permanentDelete(ArrayList<ImageItem> items) {
        boolean async = MediaOps.delete(this, items, new MediaOps.Done() {
            @Override
            public void done(int success, int failed) {
                afterChange("已彻底删除 " + success + " 项");
            }
        });
        if (!async) {
            exitSelection();
        }
    }

    private void confirmPermanentDelete() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("彻底删除 " + items.size() + " 张?")
                .setMessage("回收站里的图片被彻底删除后无法恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("彻底删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        permanentDelete(items);
                    }
                })
                .show();
    }

    private void restoreSelected() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        pendingMove = items;
        if (!MediaOps.requestRestore(this, items)) {
            pendingMove = null;
            Toast.makeText(this, "这台设备不支持恢复", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把选中的那一张设为当前相册的封面 */
    private void setAsCover() {
        ArrayList<ImageItem> items = selectedItems();
        if (items.size() != 1 || trashMode) {
            return;
        }
        Prefs.setCoverKey(this, bucketId, items.get(0).key());
        Toast.makeText(this, "已把这个相册的封面换成这张", Toast.LENGTH_SHORT).show();
        exitSelection();
        store.invalidate();
        store.load(true, this);
    }

    private void moveSelected() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 30) {
            Toast.makeText(this, "移动功能需要 Android 11 及以上", Toast.LENGTH_LONG).show();
            return;
        }
        showAlbumPicker("移动到", items, true);
    }


    // ------------------------------------------------------------------ 展开式操作菜单

    /** 把和这张"内容完全相同"(哈希一样)的照片聚成一个小相册来比对 */
    private void openSameContent() {
        ArrayList<ImageItem> items = selectedItems();
        if (items.size() != 1) {
            return;
        }
        try {
            android.content.Intent i = new android.content.Intent(this, DuplicatesActivity.class);
            i.putExtra("key", items.get(0).key());
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开", Toast.LENGTH_SHORT).show();
        }
    }

    private void showActionMenu(View anchor) {
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        showActionMenuAt(loc[0] + anchor.getWidth() / 2,
                loc[1] + anchor.getHeight() + Ui.dp(this, 40));
    }

    private void showActionMenuForCell(View cell) {
        int[] loc = new int[2];
        cell.getLocationOnScreen(loc);
        showActionMenuAt(loc[0] + cell.getWidth() / 2,
                loc[1] + cell.getHeight() / 2);
    }

    private void showActionMenuAt(int focusX, int focusY) {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        boolean single = items.size() == 1;
        ImageItem one = items.get(0);
        boolean allLiked = true;
        for (int i = 0; i < items.size(); i++) {
            if (!Prefs.isLiked(this, items.get(i).key())) {
                allLiked = false;
            }
        }

        ArrayList<String> labels = new ArrayList<String>();
        ArrayList<Integer> colors = new ArrayList<Integer>();
        final ArrayList<Runnable> acts = new ArrayList<Runnable>();

        if (trashMode) {
            labels.add("彻底删除");
            colors.add(Ui.DANGER);
            acts.add(new Runnable() {
                public void run() {
                    confirmPermanentDelete();
                }
            });
            labels.add("恢复");
            colors.add(Ui.ACCENT);
            acts.add(new Runnable() {
                public void run() {
                    restoreSelected();
                }
            });
        } else {
            // 删除放最上面:离手指最远,最不容易误触
            labels.add("删除");
            colors.add(Ui.DANGER);
            acts.add(new Runnable() {
                public void run() {
                    confirmDelete();
                }
            });
            if (single) {
                labels.add("相同内容");
                colors.add(Ui.ACCENT);
                acts.add(new Runnable() {
                    public void run() {
                        openSameContent();
                    }
                });
                labels.add("重命名");
                colors.add(Ui.TEXT);
                acts.add(new Runnable() {
                    public void run() {
                        showRename();
                    }
                });
            }
            labels.add("移动");
            colors.add(Ui.TEXT);
            acts.add(new Runnable() {
                public void run() {
                    moveSelected();
                }
            });
            labels.add("复制");
            colors.add(Ui.TEXT);
            acts.add(new Runnable() {
                public void run() {
                    copySelected();
                }
            });
            if (single) {
                labels.add("设置封面");
                colors.add(Ui.TEXT);
                acts.add(new Runnable() {
                    public void run() {
                        setAsCover();
                    }
                });
                if (!one.isVideo) {
                    labels.add("设为壁纸");
                    colors.add(Ui.TEXT);
                    acts.add(new Runnable() {
                        public void run() {
                            setAsWallpaper();
                        }
                    });
                } else {
                    labels.add("编辑视频");
                    colors.add(Ui.TEXT);
                    acts.add(new Runnable() {
                        public void run() {
                            trimVideo(one);
                        }
                    });
                }
            }
        }

        labels.add(allLiked ? "取消 Like" : "Like");
        colors.add(allLiked ? Ui.SUB : 0xFFFF7A9A);
        acts.add(new Runnable() {
            public void run() {
                toggleLike();
            }
        });

        labels.add("分享");
        colors.add(Ui.TEXT);
        acts.add(new Runnable() {
            public void run() {
                shareSelected();
            }
        });

        // 全选直接放在这个菜单里:长按一张就够,不用先进多选再多点一下
        final boolean allPicked = !images.isEmpty() && selected.size() == images.size();
        labels.add(allPicked ? "取消全选" : "全选(" + images.size() + " 项)");
        colors.add(Ui.ACCENT);
        acts.add(new Runnable() {
            public void run() {
                selected.clear();
                if (!allPicked) {
                    for (int i = 0; i < images.size(); i++) {
                        selected.add(images.get(i).key());
                    }
                }
                if (selected.isEmpty()) {
                    exitSelection();
                } else {
                    selecting = true;
                    refreshSelectionUi();
                }
            }
        });

        // 列数按钮从头部撤了,入口留在这里(平时用捏合改就行)
        labels.add("每行 " + columns + " 列");
        colors.add(Ui.SUB);
        acts.add(new Runnable() {
            public void run() {
                showColumnDialog();
            }
        });

        final int w = Ui.dp(this, 208);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.glass(0xCC2A2A33, 0xA618181E, Ui.dpf(this, 20)));
        box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));

        final PopupWindow pw = new PopupWindow(box, w,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        pw.setOutsideTouchable(true);
        pw.setElevation(Ui.dpf(this, 12));

        for (int i = 0; i < labels.size(); i++) {
            final int idx = i;
            TextView t = Ui.text(this, 14.5f, colors.get(i), false);
            t.setText(labels.get(i));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
            t.setBackground(Ui.rippleRound(0x1AFFFFFF, Ui.dpf(this, 12)));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pw.dismiss();
                    acts.get(idx).run();
                }
            });
            box.addView(t, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        // 量一下高度,再把弹层夹进屏幕里(靠下的格子会往上翻)
        box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = box.getMeasuredHeight();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int minX = Ui.dp(this, 8);
        int maxX = Math.max(minX, dm.widthPixels - w - Ui.dp(this, 8));
        int x = Math.max(minX, Math.min(focusX - w / 2, maxX));
        int minY = Ui.dp(this, 56);
        int maxY = Math.max(minY, dm.heightPixels - h - Ui.dp(this, 28));
        int y = Math.max(minY, Math.min(focusY - h / 2, maxY));
        pw.showAtLocation(getWindow().getDecorView(), Gravity.NO_GRAVITY, x, y);
    }

    // ------------------------------------------------------------------ 复制 / 壁纸 / 改名 / 日期 / Like

    private void copySelected() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, "复制需要 Android 10 及以上", Toast.LENGTH_LONG).show();
            return;
        }
        showAlbumPicker("复制到", items, false);
    }

    // ------------------------------------------------------------------ App 内相册选择

    /**
     * 移动 / 复制时选目标相册。
     *
     * 以前用的是系统的文件夹选择器(SAF)—— 又绕又看不懂,还得自己在树里找原相册。
     * 现在只列**已经在用的相册**,再给一个「新建相册」,一眼就知道东西放哪。
     */
    private void showAlbumPicker(final String title, final ArrayList<ImageItem> items,
                                 final boolean move) {
        if (items.isEmpty()) {
            return;
        }
        final ArrayList<Album> list = new ArrayList<>();
        for (Album a : store.albums) {
            if (a.id == ImageStore.TRASH_ID || a.images.isEmpty()) {
                continue;
            }
            if (a.id == ImageStore.ALL_ID) {
                continue;
            }
            list.add(a);
        }

        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 8);
        box.setPadding(pad, pad, pad, pad);
        sv.addView(box);

        LinearLayout add = albumPickerRow("＋ 新建相册", "新建一个相册放进去", Ui.ACCENT);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                askNewAlbum(items, move);
            }
        });
        box.addView(add);

        // 已经全在这个相册里了就没必要选
        for (final Album a : list) {
            final String rel = relPathOf(a);
            if (rel == null || rel.isEmpty()) {
                continue;
            }
            boolean already = true;
            for (int i = 0; i < items.size(); i++) {
                if (!rel.equals(items.get(i).relativePath)) {
                    already = false;
                    break;
                }
            }
            String sub = a.images.size() + " 项" + (already ? " · 就在这个相册" : "");
            LinearLayout row = albumPickerRow(a.name, sub, already ? Ui.SUB : Ui.TEXT);
            if (already) {
                row.setAlpha(0.45f);
            } else {
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                        if (move) {
                            startMoveTo(items, rel);
                        } else {
                            startCopyTo(items, rel);
                        }
                    }
                });
            }
            box.addView(row);
        }

        holder[0] = new android.app.AlertDialog.Builder(this)
                .setTitle(title + "相册")
                .setView(sv)
                .setNegativeButton("取消", null)
                .show();
    }

    private LinearLayout albumPickerRow(String name, String sub, int nameColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        row.setBackground(Ui.rippleRound(0x22FFFFFF, Ui.dpf(this, 12)));

        TextView t = Ui.text(this, 14, nameColor, true);
        t.setText(name);
        row.addView(t);

        TextView d = Ui.text(this, 11, Ui.SUB, false);
        d.setText(sub);
        d.setPadding(0, Ui.dp(this, 3), 0, 0);
        row.addView(d);
        return row;
    }

    private static String relPathOf(Album a) {
        for (ImageItem it : a.images) {
            if (it.relativePath != null && !it.relativePath.isEmpty()) {
                return it.relativePath;
            }
        }
        return null;
    }

    private void startMoveTo(ArrayList<ImageItem> items, String rel) {
        pendingMove = items;
        pendingRelPath = rel;
        if (!MediaOps.requestWrite(this, items)) {
            pendingMove = null;
            pendingRelPath = null;
        }
    }

    private void startCopyTo(final ArrayList<ImageItem> items, String rel) {
        Toast.makeText(this, "正在复制…", Toast.LENGTH_SHORT).show();
        MediaOps.copyAsync(this, items, rel, new MediaOps.Done() {
            @Override
            public void done(int success, int failed) {
                afterChange("已复制 " + success + " 项");
            }
        });
    }

    private void askNewAlbum(final ArrayList<ImageItem> items, final boolean move) {
        final EditText in = new EditText(this);
        in.setHint("相册名");
        in.setSingleLine(true);
        in.setTextColor(Ui.TEXT);
        int p = Ui.dp(this, 12);
        in.setPadding(p, p, p, p);

        new android.app.AlertDialog.Builder(this)
                .setTitle("新建相册")
                .setView(in)
                .setNegativeButton("取消", null)
                .setPositiveButton(move ? "新建并移动" : "新建并复制",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                String name = in.getText().toString().trim()
                                        .replaceAll("[/\\\\:*?\"<>|]", "");
                                if (name.isEmpty()) {
                                    Toast.makeText(PhotoGridActivity.this,
                                            "名字不能为空", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                boolean allVideo = true;
                                for (int i = 0; i < items.size(); i++) {
                                    if (!items.get(i).isVideo) {
                                        allVideo = false;
                                        break;
                                    }
                                }
                                String rel = (allVideo ? "Movies/" : "Pictures/") + name + "/";
                                if (move) {
                                    startMoveTo(items, rel);
                                } else {
                                    startCopyTo(items, rel);
                                }
                            }
                        })
                .show();
    }

    /** 长按视频 → 编辑视频(粗剪)。播放页里不给这个入口,那边点开就是直接播 */
    private void trimVideo(ImageItem it) {
        if (it == null) {
            return;
        }
        try {
            Intent i = new Intent(this, VideoTrimActivity.class);
            i.putExtra("uri", it.uri().toString());
            i.putExtra("name", it.name);
            i.putExtra("rel", it.relativePath);
            i.putExtra("dur", it.durationMs);
            startActivityForResult(i, REQ_TRIM);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开剪辑:" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void setAsWallpaper() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        final ImageItem it = items.get(0);
        if (it.isVideo) {
            Toast.makeText(this, "视频不能设为壁纸", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在设置壁纸…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(it.uri());
                    WallpaperManager.getInstance(PhotoGridActivity.this).setStream(in);
                    ok = true;
                } catch (Throwable ignored) {
                } finally {
                    try {
                        if (in != null) {
                            in.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                final boolean done = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(PhotoGridActivity.this,
                                done ? "已设为壁纸" : "设置壁纸失败(系统不允许)",
                                Toast.LENGTH_SHORT).show();
                        if (done) {
                            exitSelection();
                        }
                    }
                });
            }
        }, "serendipity-wallpaper").start();
    }

    private void showRename() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.size() != 1) {
            return;
        }
        final ImageItem it = items.get(0);
        final EditText e = new EditText(this);
        e.setText(it.name);
        e.setSingleLine(true);
        e.selectAll();
        int pad = Ui.dp(this, 20);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, Ui.dp(this, 8), pad, 0);
        wrap.addView(e, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(wrap)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String name = e.getText().toString().trim();
                        if (name.isEmpty()) {
                            return;
                        }
                        String old = it.name == null ? "" : it.name;
                        int dot = old.lastIndexOf('.');
                        if (dot > 0 && name.lastIndexOf('.') < 0) {
                            name = name + old.substring(dot);   // 补回扩展名
                        }
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                        ArrayList<Uri> uris = new ArrayList<Uri>();
                        uris.add(it.uri());
                        applyMediaUpdate(uris, cv, "已重命名");
                    }
                })
                .show();
    }

    private void showDateTaken() {
        final ArrayList<ImageItem> items = selectedItems();
        if (items.size() != 1) {
            return;
        }
        final ImageItem it = items.get(0);
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA);
        String cur = "";
        try {
            cur = f.format(new java.util.Date(it.dateAdded * 1000L));
        } catch (Throwable ignored) {
        }
        final EditText e = new EditText(this);
        e.setText(cur);
        e.setSingleLine(true);
        e.selectAll();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);
        TextView tip = Ui.text(this, 11.5f, Ui.SUB, false);
        tip.setText("改的是相册数据库里的拍摄日期(会影响排序,以及别的应用看到的日期)。"
                + "不重写文件内部的 EXIF 字节。");
        tip.setLineSpacing(Ui.dpf(this, 3), 1f);
        box.addView(tip);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dp(this, 8);
        box.addView(e, elp);

        new AlertDialog.Builder(this)
                .setTitle("修改拍摄日期")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        long ms;
                        try {
                            java.text.SimpleDateFormat pf = new java.text.SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA);
                            pf.setLenient(false);
                            ms = pf.parse(e.getText().toString().trim()).getTime();
                        } catch (Throwable t) {
                            Toast.makeText(PhotoGridActivity.this,
                                    "时间格式不对,应该是 2026-12-29 14:30:00", Toast.LENGTH_LONG).show();
                            return;
                        }
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.MediaColumns.DATE_TAKEN, ms);
                        ArrayList<Uri> uris = new ArrayList<Uri>();
                        uris.add(it.uri());
                        applyMediaUpdate(uris, cv, "已修改日期");
                    }
                })
                .show();
    }

    /** 直接改 MediaStore 行;被系统拦下就申请一次写入授权(Android 11+),授权回来再改 */
    private void applyMediaUpdate(ArrayList<Uri> uris, ContentValues cv, String okMsg) {
        try {
            for (int i = 0; i < uris.size(); i++) {
                getContentResolver().update(uris.get(i), cv, null, null);
            }
            afterChange(okMsg);
            return;
        } catch (SecurityException ignored) {
        } catch (Throwable t) {
            Toast.makeText(this, "修改失败:" + t, Toast.LENGTH_LONG).show();
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            pendingCv = cv;
            pendingUris = uris;
            pendingMsg = okMsg;
            try {
                android.app.PendingIntent pi = MediaStore.createWriteRequest(
                        getContentResolver(), uris);
                startIntentSenderForResult(pi.getIntentSender(),
                        MediaOps.REQ_WRITE_META, null, 0, 0, 0);
                return;
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(this, "系统不允许修改这个文件", Toast.LENGTH_LONG).show();
    }

    private void toggleLike() {
        ArrayList<ImageItem> items = selectedItems();
        if (items.isEmpty()) {
            return;
        }
        boolean allLiked = true;
        for (int i = 0; i < items.size(); i++) {
            if (!Prefs.isLiked(this, items.get(i).key())) {
                allLiked = false;
            }
        }
        for (int i = 0; i < items.size(); i++) {
            Prefs.setLiked(this, items.get(i).key(), !allLiked);
        }
        Toast.makeText(this, allLiked ? "已取消 Like" : ("已 Like " + items.size() + " 项"),
                Toast.LENGTH_SHORT).show();
        exitSelection();
        applyLikeFilter();
        refreshGridData();
        updateHeader();
        emptyView.setVisibility(images.isEmpty() ? View.VISIBLE : View.GONE);
        grid.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void afterChange(String msg) {
        if (msg != null) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
        store.invalidate();
        if (trashMode) {
            store.loadTrash(this);
        } else {
            store.load(true, this);
        }
        if (selecting) {
            exitSelection();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_TRIM) {
            if (res == RESULT_OK) {
                afterChange("已导出剪辑片段");
            }
            return;
        }
        if (req == MediaOps.REQ_DELETE) {
            if (res == RESULT_OK) {
                afterChange("已删除");
            }
            return;
        }
        if (req == MediaOps.REQ_TREE) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                String rel = MediaOps.relativePathOfTree(data.getData());
                if (rel == null) {
                    Toast.makeText(this, "目前只支持移动到内部存储的相册", Toast.LENGTH_LONG).show();
                    return;
                }
                pendingRelPath = rel;
                if (pendingMove != null && !pendingMove.isEmpty()) {
                    MediaOps.requestWrite(this, pendingMove);
                }
            }
            return;
        }
        if (req == MediaOps.REQ_TRASH) {
            if (res == RESULT_OK) {
                afterChange("已移到回收站");
            }
            return;
        }
        if (req == MediaOps.REQ_RESTORE) {
            if (res == RESULT_OK && pendingMove != null) {
                MediaOps.restoreAsync(this, pendingMove, new MediaOps.Done() {
                    @Override
                    public void done(int success, int failed) {
                        afterChange("已恢复 " + success + " 项");
                    }
                });
            }
            pendingMove = null;
            return;
        }
        if (req == MediaOps.REQ_WRITE) {
            if (res == RESULT_OK && pendingMove != null && pendingRelPath != null) {
                final ArrayList<ImageItem> items = pendingMove;
                final String rel = pendingRelPath;
                Toast.makeText(this, "正在移动…", Toast.LENGTH_SHORT).show();
                MediaOps.moveAsync(this, items, rel, new MediaOps.Done() {
                    @Override
                    public void done(int success, int failed) {
                        afterChange("已移动 " + success + " 项");
                    }
                });
            } else {
                Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show();
            }
            pendingMove = null;
            pendingRelPath = null;
            return;
        }
        if (req == MediaOps.REQ_WRITE_META) {
            if (res == RESULT_OK && pendingCv != null && pendingUris != null) {
                try {
                    for (int i = 0; i < pendingUris.size(); i++) {
                        getContentResolver().update(pendingUris.get(i), pendingCv, null, null);
                    }
                    afterChange(pendingMsg);
                } catch (Throwable t) {
                    Toast.makeText(this, "修改失败", Toast.LENGTH_LONG).show();
                }
            } else {
                Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show();
            }
            pendingCv = null;
            pendingUris = null;
            pendingMsg = null;
            return;
        }
        if (req == MediaOps.REQ_WRITE_PERM) {
            Toast.makeText(this, "已获得权限,请再次删除", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == MediaOps.REQ_WRITE_PERM) {
            Toast.makeText(this, "请再次点击删除", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onStoreReady(boolean ok) {
        if (isFinishing()) {
            return;
        }
        applyLikeFilter();
        if (selecting) {
            // 图片可能已被删除,清理掉失效的选择
            LinkedHashSet<String> keep = new LinkedHashSet<String>();
            for (int i = 0; i < images.size(); i++) {
                if (selected.contains(images.get(i).key())) {
                    keep.add(images.get(i).key());
                }
            }
            selected.clear();
            selected.addAll(keep);
        }
        if (trashMode) {
            emptyView.setText(store.trashSupported()
                    ? "回收站是空的\n\n删除照片时选「移到回收站」,就会出现在这里,\n可以随时恢复。"
                    : "回收站需要 Android 11 及以上");
        } else {
            emptyView.setText("相册是空的");
        }
        refreshGridData();
        updateHeader();
        emptyView.setVisibility(images.isEmpty() ? View.VISIBLE : View.GONE);
        grid.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
        if (selecting && selected.isEmpty()) {
            exitSelection();
        }
    }

    @Override
    public void onExportDone(final boolean ok) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                afterChange(ok ? "已导出剪辑片段" : "导出失败");
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        ExportBus.setListener(this);
        // 上次停在哪张照片 —— 等数据回来后再跳到它(不能在这里 setSelection,
        // 因为 onResume 之后 store 会异步重查一次,一 notifyDataSetChanged 又被打回顶部)
        if (trashMode) {
            store.loadTrash(this);
            return;
        }
        // 强制重建一次:编辑保存 / 截图 / 其它 App 新增的照片,
        // 都要在回到这个相册时立刻出现(以前只靠"脏标记",时机不对就刷不出来)
        store.invalidate();
        store.load(true, this);
        if (!store.loaded) {
            return;
        }
        applyLikeFilter();
        if (adapter.getCount() != images.size()) {
            refreshGridData();
            updateHeader();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (grid != null) {
            out.putInt(STATE_POS, grid.getFirstVisiblePosition());
        }
    }

    @Override
    protected void onDestroy() {
        store.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (selecting) {
            exitSelection();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ 月份药丸


    // ------------------------------------------------------------------ adapter

    private class CellAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return images.size();
        }

        @Override
        public ImageItem getItem(int position) {
            return position >= 0 && position < images.size() ? images.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            ImageItem i = getItem(position);
            return i == null ? 0 : i.id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            GridCellView v;
            if (convertView instanceof GridCellView) {
                v = (GridCellView) convertView;
            } else {
                v = new GridCellView(PhotoGridActivity.this, cellPx);
            }
            ImageItem it = getItem(position);
            v.setLayoutParams(new AbsListView.LayoutParams(cellPx, cellPx));
            ThumbLoader.get(PhotoGridActivity.this).load(v.thumb, it, cellPx, cellPx);
            v.setVideo(it != null && it.isVideo, it == null ? 0L : it.durationMs);
            v.setState(selecting, selecting && it != null && selected.contains(it.key()));
            v.setHighlight(position == hiPos);
            return v;
        }
    }
}

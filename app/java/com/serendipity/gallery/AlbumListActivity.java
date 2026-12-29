package com.serendipity.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.app.Dialog;
import android.net.Uri;
import android.view.Window;
import android.view.WindowManager;
import android.widget.PopupWindow;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Toast;

import java.util.ArrayList;

/** 首页:相册列表 */
public class AlbumListActivity extends Activity implements ImageStore.Listener {

    private ImageStore store;
    private PinchGridView grid;
    private AlbumAdapter adapter;
    private View permView;
    private View loadingView;
    private TextView subtitle;
    private int cellPx;
    private int columns = 2;
    private boolean requestedOnce = false;
    private boolean videoAsked = false;
    private TextView emptyView;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = ImageStore.get(this);
        try {
            buildUi();
        } catch (Throwable t) {
            // 兜底:宁可把错误显示出来,也不要一闪而退让人无从下手
            TextView err = Ui.text(this, 12, 0xFFFF8A80, false);
            err.setText("启动失败:\n" + android.util.Log.getStackTraceString(t));
            err.setPadding(Ui.dp(this, 20), Ui.dp(this, 60), Ui.dp(this, 20), Ui.dp(this, 20));
            err.setTextIsSelectable(true);
            setContentView(err);
        }
    }

    private void buildUi() {

        columns = Prefs.albumColumns(this);
        cellPx = cellForWidth(getResources().getDisplayMetrics().widthPixels, columns);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        grid = new PinchGridView(this);
        grid.setNumColumns(columns);
        // 用 STRETCH_COLUMN_WIDTH 让 GridView 按列数把宽度摊平,
        // 这样列宽和格子尺寸永远自洽,不会出现"只画出一列"
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(Ui.dp(this, 10));
        grid.setHorizontalSpacing(Ui.dp(this, 10));
        grid.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 24));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        grid.setFastScrollEnabled(false);   // 不要滑轨:滑轨会挡住它附近的格子,点不中
        adapter = new AlbumAdapter();
        grid.setAdapter(adapter);
        grid.setOnPinchStep(new PinchGridView.OnPinchStep() {
            @Override
            public void onPinchStep(int direction) {
                applyColumns(Math.max(1, Math.min(3, columns + direction)));
            }
        });
        // 平时(非整理模式)点击/长按都交给 GridView 这一层 —— 4.6 就是这么做的,最稳。
        // 整理模式下卡片的点击是关掉的,GGridView 收不到,由卡片自己接管拖动。
        grid.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> p, View v, int position, long id) {
                openAlbum(adapter == null ? null : adapter.getItem(position));
            }
        });
        grid.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> p, View v,
                                           int position, long id) {
                if (rearranging) {
                    return false;
                }
                Album a = adapter == null ? null : adapter.getItem(position);
                if (a == null) {
                    return false;
                }
                if (a.id == ImageStore.TRASH_ID) {
                    openTrash();
                } else {
                    showAlbumMenu(a);
                }
                return true;
            }
        });

        // 拖动排序:把卡片挪到指头下面那个位置
        grid.setOnDragListener(new View.OnDragListener() {
            @Override
            public boolean onDrag(View view, android.view.DragEvent e) {
                switch (e.getAction()) {
                    case android.view.DragEvent.ACTION_DRAG_STARTED:
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_LOCATION: {
                        if (dragFrom < 0 && e.getLocalState() instanceof Integer) {
                            dragFrom = (Integer) e.getLocalState();
                        }
                        dragLastX = (int) e.getX();
                        dragLastY = (int) e.getY();
                        moveDragTo(dragLastX, dragLastY);
                        if (!edgeRunning) {
                            edgeRunning = true;
                            grid.post(edgeScroll);
                        }
                        return true;
                    }
                    case android.view.DragEvent.ACTION_DROP:
                    case android.view.DragEvent.ACTION_DRAG_ENDED:
                        dragFrom = -1;
                        edgeRunning = false;
                        grid.removeCallbacks(edgeScroll);
                        // 记住新顺序(下次进相册也按这个排)
                        Prefs.setAlbumOrder(AlbumListActivity.this,
                                Sorter.orderCsv(store.albums));
                        if (adapter != null) {
                            adapter.notifyDataSetChanged();
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
        content.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                int w = r - l;
                if (w > 0 && cellForWidth(w, columns) != cellPx) {
                    cellPx = cellForWidth(w, columns);
                    grid.post(new Runnable() {
                        @Override
                        public void run() {
                            grid.setAdapter(adapter);
                        }
                    });
                }
            }
        });

        loadingView = buildLoading();
        content.addView(loadingView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Ui.text(this, 14, Ui.SUB, false);
        emptyView.setText("没有找到图片");
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        permView = buildPerm();
        content.addView(permView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    private View buildHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 主题本身不是全屏(windowFitsSystemWindows),内容已经在状态栏下面了,
        // 这里再加一次状态栏高度就会变成两块空白 —— 以前那个大间隙就是这么来的
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                Ui.dp(this, 10), Ui.dp(this, 8));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = Ui.text(this, 28, Ui.TEXT, true);
        title.setText("相册");
        col.addView(title);
        subtitle = Ui.text(this, 12.5f, Ui.SUB, false);
        subtitle.setText("");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 2);
        col.addView(subtitle, lp);

        row.addView(headerButton(R.drawable.ic_more, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMoreMenu(v);
            }
        }));
        return row;
    }

    private View headerButton(int icon, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        iv.setBackground(Ui.rippleCircle(0x33FFFFFF));
        iv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40));
        lp.leftMargin = Ui.dp(this, 4);
        iv.setLayoutParams(lp);
        return iv;
    }

    // ------------------------------------------------------------------ 排序 / 菜单

    // ------------------------------------------------------------------ 整理模式

    /** 整理模式:长按卡片拖动重排;按返回即完成(不用确认按钮) */
    private void enterRearrange() {
        if (rearranging) {
            return;
        }
        rearranging = true;
        // 先把当前顺序存成基准,之后拖动才有起算点
        Prefs.setAlbumOrder(this, Sorter.orderCsv(store.albums));
        Toast.makeText(this, "整理模式:长按相册就能拖,拖到屏幕上下边缘会自动滚动;按返回完成",
                Toast.LENGTH_LONG).show();
        updateSubtitle();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void exitRearrange() {
        if (!rearranging) {
            return;
        }
        rearranging = false;
        dragFrom = -1;
        edgeRunning = false;
        if (grid != null) {
            grid.removeCallbacks(edgeScroll);
        }
        Prefs.setAlbumOrder(this, Sorter.orderCsv(store.albums));
        Toast.makeText(this, "顺序已保存", Toast.LENGTH_SHORT).show();
        updateSubtitle();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    /** 相册内的默认排序:一次套用到所有相册(单独设过的会被清掉) */
    private void showSortInAlbumDialog() {
        int mode = Prefs.sortInAlbum(this);
        new AlertDialog.Builder(this)
                .setTitle("排序方式")
                .setSingleChoiceItems(Sorter.LABELS, mode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        Prefs.setSortInAlbum(AlbumListActivity.this, which);
                        // 统一批量:把每个相册单独设过的排序清掉,一起跟着走
                        Prefs.clearAlbumSorts(AlbumListActivity.this);
                        Toast.makeText(AlbumListActivity.this,
                                "所有相册内已按「" + Sorter.LABELS[which] + "」排",
                                Toast.LENGTH_SHORT).show();
                        store.invalidate();
                        store.load(true, AlbumListActivity.this);
                    }
                })
                .show();
    }

    /** 右上角 ⋯ :贴着按钮弹出来的小卡片,不再是屏幕正中的弹窗 */
    private void showMoreMenu(View anchor) {
        final int w = Ui.dp(this, 212);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.glass(0xCC2A2A33, 0xA618181E, Ui.dpf(this, 20)));
        box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));

        final PopupWindow pw = new PopupWindow(box, w,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        pw.setOutsideTouchable(true);
        pw.setElevation(Ui.dpf(this, 12));

        menuRow(box, pw, "整理模式", new Runnable() {
            @Override
            public void run() {
                enterRearrange();
            }
        });
        menuRow(box, pw, "排序方式 · " + Sorter.LABELS[Prefs.sortInAlbum(this)],
                new Runnable() {
                    @Override
                    public void run() {
                        showSortInAlbumDialog();
                    }
                });
        menuRow(box, pw, "每行相册数 · " + columns, new Runnable() {
            @Override
            public void run() {
                showColumnsDialog();
            }
        });
        menuRow(box, pw, "已隐藏的相册"
                + (store.hiddenAlbums.isEmpty() ? "" : "(" + store.hiddenAlbums.size() + ")"),
                new Runnable() {
                    @Override
                    public void run() {
                        showHiddenDialog();
                    }
                });
        menuRow(box, pw, "重复照片", new Runnable() {
            @Override
            public void run() {
                try {
                    startActivity(new android.content.Intent(AlbumListActivity.this,
                            DuplicatesActivity.class));
                } catch (Throwable t) {
                    Toast.makeText(AlbumListActivity.this, "打不开", Toast.LENGTH_SHORT).show();
                }
            }
        });
        menuRow(box, pw, "存储与缓存", new Runnable() {
            @Override
            public void run() {
                try {
                    startActivity(new android.content.Intent(AlbumListActivity.this,
                            StorageActivity.class));
                } catch (Throwable t) {
                    Toast.makeText(AlbumListActivity.this, "打不开", Toast.LENGTH_SHORT).show();
                }
            }
        });
        menuRow(box, pw, "关于 Serendipity", new Runnable() {
            @Override
            public void run() {
                showAbout();
            }
        });

        pw.showAsDropDown(anchor, -(w - anchor.getWidth()), Ui.dp(this, 4));
    }

    private void menuRow(LinearLayout box, final PopupWindow pw, String label,
                         final Runnable action) {
        TextView t = Ui.text(this, 14.5f, Ui.TEXT, false);
        t.setText(label);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 13), Ui.dp(this, 18), Ui.dp(this, 13));
        t.setBackground(Ui.rippleRound(0x1AFFFFFF, Ui.dpf(this, 12)));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pw.dismiss();
                action.run();
            }
        });
        box.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void showColumnsDialog() {
        final String[] labels = {"每行 1 个(大图)", "每行 2 个", "每行 3 个"};
        new AlertDialog.Builder(this)
                .setTitle("每行显示几个相册")
                .setSingleChoiceItems(labels, columns - 1, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        applyColumns(which + 1);
                    }
                })
                .show();
    }

    private void showAbout() {
        int videos = 0;
        for (int i = 0; i < store.all.size(); i++) {
            if (store.all.get(i).isVideo) {
                videos++;
            }
        }
        String ver = "2.2";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        String msg = "版本 " + ver + "\n"
                + "相册 " + store.albums.size() + " 个 · 图片 " + (store.all.size() - videos)
                + " 张 · 视频 " + videos + " 个\n\n"
                + "纯本地图库:不联网、不上传、不收集任何信息。\n"
                + "零第三方依赖,全部用系统 API。";
        new AlertDialog.Builder(this)
                .setTitle("Serendipity")
                .setMessage(msg)
                .setPositiveButton("好", null)
                .show();
    }

    private void openTrash() {
        if (!store.trashSupported()) {
            Toast.makeText(this, "回收站需要 Android 11 及以上", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, PhotoGridActivity.class);
        i.putExtra("bucket", ImageStore.TRASH_ID);
        i.putExtra("title", "回收站");
        startActivity(i);
    }

    private void showHiddenDialog() {
        if (store.hiddenAlbums.isEmpty()) {
            Toast.makeText(this, "没有被隐藏的相册", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[store.hiddenAlbums.size()];
        for (int i = 0; i < names.length; i++) {
            Album a = store.hiddenAlbums.get(i);
            names[i] = a.name + " · " + a.images.size() + " 项";
        }
        new AlertDialog.Builder(this)
                .setTitle("已隐藏的相册(点击恢复)")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Prefs.setHidden(AlbumListActivity.this, store.hiddenAlbums.get(which).id, false);
                        store.invalidate();
                        store.load(true, AlbumListActivity.this);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void confirmHide(final Album album) {
        new AlertDialog.Builder(this)
                .setTitle("隐藏「" + album.name + "」?")
                .setMessage("只是在本应用里不显示,不会改动任何文件。可在右上角菜单「已隐藏的相册」里恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("隐藏", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Prefs.setHidden(AlbumListActivity.this, album.id, true);
                        store.invalidate();
                        store.load(true, AlbumListActivity.this);
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ 相册操作(长按)

    /** 长按相册卡片:底部滑起一个小面板。注意这里**没有删除** —— 相册删除太容易误操作。 */
    private void showAlbumMenu(final Album a) {
        final String[] items = {"设置封面", "分享整个相册", "隐藏相册"};
        showSheet(a.name, items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int which) {
                if (which == 0) {
                    pickCover(a);
                } else if (which == 1) {
                    shareAlbum(a);
                } else {
                    confirmHide(a);
                }
            }
        });
    }

    /** 底部滑起的动作面板(替代居中弹窗) */
    private void showSheet(String title, final String[] items,
                          final DialogInterface.OnClickListener pick) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.glass(0xCC2A2A33, 0xA618181E, Ui.dpf(this, 22)));
        box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10));
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 16), pad, Ui.dp(this, 12));

        TextView t = Ui.text(this, 12.5f, Ui.SUB, true);
        t.setText(title);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView r = Ui.text(this, 16, Ui.TEXT, false);
            r.setText(items[i]);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14));
            r.setBackground(Ui.rippleRound(0x1AFFFFFF, Ui.dpf(this, 14)));
            r.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    pick.onClick(d, idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, 2);
            box.addView(r, lp);
        }

        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            int width = getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 20);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = width;
            lp.dimAmount = 0.28f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        d.show();
    }

    /** 整个相册一次性分享出去(网盘 / 微信 / 邮件都认得 ACTION_SEND_MULTIPLE) */
    private void shareAlbum(Album a) {
        if (a.images.isEmpty()) {
            Toast.makeText(this, "这个相册是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        // 一次别塞太多:系统对 Intent 大小有限制,超了会崩。100 个足够覆盖日常相册
        final int cap = 100;
        int n = Math.min(cap, a.images.size());
        boolean allImg = true, allVid = true;
        ArrayList<Uri> uris = new ArrayList<Uri>();
        for (int i = 0; i < n; i++) {
            ImageItem it = a.images.get(i);
            uris.add(it.uri());
            if (it.isVideo) {
                allImg = false;
            } else {
                allVid = false;
            }
        }
        Intent send = new Intent(n == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        send.setType(allImg ? "image/*" : (allVid ? "video/*" : "*/*"));
        if (n == 1) {
            send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send, "分享「" + a.name + "」"));
        } catch (Throwable t) {
            Toast.makeText(this, "没有可以接收分享的应用", Toast.LENGTH_LONG).show();
        }
        if (a.images.size() > cap) {
            Toast.makeText(this, "相册共 " + a.images.size() + " 项,本次分享前 " + cap + " 项",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 换封面:进相册点一张就行(复用网格,不用另做选图界面) */
    private void pickCover(Album a) {
        if (a.images.isEmpty()) {
            Toast.makeText(this, "这个相册是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, PhotoGridActivity.class);
        i.putExtra("bucket", a.id);
        i.putExtra("title", a.name);
        i.putExtra("pick_cover", true);
        startActivity(i);
    }

    private View buildLoading() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(Ui.BG);
        ProgressBar p = new ProgressBar(this);
        l.addView(p, new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        TextView t = Ui.text(this, 14, Ui.SUB, false);
        t.setText("正在建立索引…");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 14);
        l.addView(t, lp);
        return l;
    }

    private View buildPerm() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(Ui.dp(this, 36), 0, Ui.dp(this, 36), 0);
        l.setBackgroundColor(Ui.BG);
        TextView t1 = Ui.text(this, 18, Ui.TEXT, true);
        t1.setGravity(Gravity.CENTER);
        t1.setText("需要照片访问权限");
        l.addView(t1);
        TextView t2 = Ui.text(this, 14, Ui.SUB, false);
        t2.setGravity(Gravity.CENTER);
        t2.setText("Serendipity 只在本机读取图片,不会上传任何内容。");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        l.addView(t2, lp);

        TextView btn = Ui.text(this, 15, 0xFF0B1A2E, true);
        btn.setText("授予权限");
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(Ui.round(Ui.ACCENT, Ui.dpf(this, 24)));
        btn.setPadding(Ui.dp(this, 26), Ui.dp(this, 12), Ui.dp(this, 26), Ui.dp(this, 12));
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perm.request(AlbumListActivity.this);
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = Ui.dp(this, 22);
        l.addView(btn, lp2);
        return l;
    }

    /** 整理模式:长按可拖,单击不打开相册 */
    private boolean rearranging;

    /** 当前正在被拖的条目位置(拖动过程中会跟着更新) */
    private int dragFrom = -1;
    /** 手指最后停在哪(拖到边缘时靠它算滚多少) */
    private int dragLastX, dragLastY;
    private boolean edgeRunning;

    /**
     * 拖到屏幕上下边缘时连续滚动 —— 手指不动也一直滚,
     * 滚到想放的位置再松手就停。越靠边滚得越快。
     */
    private final Runnable edgeScroll = new Runnable() {
        @Override
        public void run() {
            if (dragFrom < 0 || grid == null) {
                edgeRunning = false;
                return;
            }
            int h = grid.getHeight();
            if (h <= 0) {
                edgeRunning = false;
                return;
            }
            int zone = Ui.dp(AlbumListActivity.this, 96);
            int unit = Ui.dp(AlbumListActivity.this, 30);
            int step = 0;
            if (dragLastY < zone) {
                float f = (zone - dragLastY) / (float) zone;
                step = -(Ui.dp(AlbumListActivity.this, 3) + (int) (f * unit));
            } else if (dragLastY > h - zone) {
                float f = (dragLastY - (h - zone)) / (float) zone;
                step = Ui.dp(AlbumListActivity.this, 3) + (int) (f * unit);
            }
            if (step == 0) {
                edgeRunning = false;
                return;
            }
            int before = grid.getFirstVisiblePosition();
            int beforeTop = grid.getChildCount() > 0 ? grid.getChildAt(0).getTop() : 0;
            try {
                grid.scrollListBy(step);
            } catch (Throwable ignored) {
            }
            boolean moved = grid.getFirstVisiblePosition() != before
                    || (grid.getChildCount() > 0 && grid.getChildAt(0).getTop() != beforeTop);
            moveDragTo(dragLastX, dragLastY);
            if (moved) {
                grid.postDelayed(this, 16);
            } else {
                edgeRunning = false;
            }
        }
    };

    /** 上一次打开的时间/目标,用来防两条点击路径各触发一次 */
    private long lastOpenAt;
    private long lastOpenId = Long.MIN_VALUE;

    /** 打开相册(单击卡片、或 GridView 的 item 点击,都走这里) */
    private void openAlbum(Album a) {
        if (a == null) {
            return;
        }
        if (rearranging) {
            Toast.makeText(this, "整理模式:长按拖动,按返回完成", Toast.LENGTH_SHORT).show();
            return;
        }
        long now = System.currentTimeMillis();
        if (a.id == lastOpenId && now - lastOpenAt < 800) {
            return;      // 同一张卡片 0.8 秒内重复触发:忽略
        }
        lastOpenId = a.id;
        lastOpenAt = now;

        if (a.id == ImageStore.TRASH_ID) {
            openTrash();
            return;
        }
        try {
            Intent i = new Intent(this, PhotoGridActivity.class);
            i.putExtra("bucket", a.id);
            i.putExtra("title", a.name);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开「" + a.name + "」:" + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 卡片 → 相册(回收站卡片也在这张表里) */
    private Album albumOfCell(View v) {
        Object tag = v.getTag();
        if (!(tag instanceof Holder)) {
            return null;
        }
        int pos = ((Holder) tag).pos;
        if (adapter == null) {
            return null;
        }
        return adapter.getItem(pos);
    }

    /** 把被拖的卡片挪到手指下面那个格子 */
    private void moveDragTo(int x, int y) {
        int from = dragFrom;
        if (from < 0 || from >= store.albums.size()) {
            return;
        }
        int to;
        try {
            to = grid.pointToPosition(x, y) - albumOffset();
        } catch (Throwable t) {
            return;
        }
        if (to < 0 || to == from || to >= store.albums.size()) {
            return;
        }
        Album moved = store.albums.remove(from);
        store.albums.add(to, moved);
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        dragFrom = to;
    }

    /** 回收站卡片现在排在最后,不占相册下标,所以偏移恒为 0 */
    private int albumOffset() {
        return 0;
    }

    private void startAlbumDrag(View v, int position) {
        dragFrom = position - albumOffset();
        try {
            android.view.View.DragShadowBuilder shadow =
                    new android.view.View.DragShadowBuilder(v);
            v.startDrag(android.content.ClipData.newPlainText("album", "album"),
                    shadow, Integer.valueOf(position), 0);
        } catch (Throwable t) {
            Toast.makeText(this, "这台设备不支持拖动排序", Toast.LENGTH_SHORT).show();
        }
    }

    private int cellForWidth(int w, int n) {
        int gap = Ui.dp(this, 10), pad = Ui.dp(this, 12);
        int avail = w - pad * 2 - gap * (n - 1);
        return Math.max(1, avail / Math.max(1, n));
    }

    private void applyColumns(int n) {
        n = Math.max(1, Math.min(3, n));
        if (n == columns) {
            return;
        }
        columns = n;
        Prefs.setAlbumColumns(this, n);
        int w = grid.getWidth() > 0 ? grid.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        cellPx = cellForWidth(w, n);
        grid.setNumColumns(n);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setColumnWidth(cellPx);
        adapter.notifyDataSetChanged();
        grid.requestLayout();
        grid.post(new Runnable() {
            @Override
            public void run() {
                if (grid.getNumColumns() != columns) {
                    grid.setNumColumns(columns);
                }
                grid.requestLayout();
            }
        });
        Toast.makeText(this, n == 1 ? "单行 · 大图" : ("每行 " + n + " 个相册"),
                Toast.LENGTH_SHORT).show();
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 离开这个界面就不该还留在整理模式里(防止状态残留导致"点不动")
        if (rearranging) {
            rearranging = false;
            dragFrom = -1;
            edgeRunning = false;
            if (grid != null) {
                grid.removeCallbacks(edgeScroll);
            }
            if (subtitle != null) {
                updateSubtitle();
            }
            if (adapter != null) {
                adapter.notifyDataSetChanged();
            }
        }
        if (!Perm.has(this)) {
            permView.setVisibility(View.VISIBLE);
            loadingView.setVisibility(View.GONE);
            grid.setVisibility(View.GONE);
            if (!requestedOnce) {
                requestedOnce = true;
                Perm.request(this);
            }
            return;
        }
        permView.setVisibility(View.GONE);
        if (store.loaded) {
            grid.setVisibility(View.VISIBLE);
            loadingView.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            updateSubtitle();
        } else {
            grid.setVisibility(View.GONE);
            loadingView.setVisibility(View.VISIBLE);
        }
        store.load(false, this);
        if (store.trashSupported()) {
            store.loadTrash(null);   // 从回收站回来时卡片上的数量要是新的
        }
        maybeAskVideoPermission();
    }

    /**
     * Android 13+ 视频是独立权限。从旧版本升上来的用户只会被授过「图片」,
     * 于是视频一个都扫不到 —— 这里静默补申请一次。
     */
    private void maybeAskVideoPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (videoAsked || !Prefs.showVideos(this) || Perm.canReadVideo(this)) {
            return;
        }
        videoAsked = true;
        Perm.requestVideo(this);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == Perm.REQ) {
            if (Perm.has(this)) {
                onResume();
            } else {
                permView.setVisibility(View.VISIBLE);
            }
        } else if (req == Perm.REQ_VIDEO) {
            if (Perm.canReadVideo(this)) {
                store.invalidate();
                store.load(true, this);
                Toast.makeText(this, "已开启视频显示", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "没有视频权限,只显示图片", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void onStoreReady(boolean ok) {
        if (isFinishing()) {
            return;
        }
        permView.setVisibility(View.GONE);
        if (loadingView.getVisibility() == View.VISIBLE) {
            loadingView.animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
                @Override
                public void run() {
                    loadingView.setVisibility(View.GONE);
                }
            }).start();
        }
        grid.setVisibility(View.VISIBLE);
        adapter.notifyDataSetChanged();
        updateSubtitle();
        if (grid.getAlpha() < 1f) {
            grid.setAlpha(0f);
            grid.setTranslationY(Ui.dpf(this, 10));
            grid.animate().alpha(1f).translationY(0f).setDuration(280).start();
        }
        if (store.trashSupported()) {
            store.loadTrash(null);   // 只是为了让菜单里能显示「回收站 · N 项」
        }
    }

    @Override
    public void onBackPressed() {
        if (rearranging) {
            exitRearrange();     // 按返回就是确认,直接回主界面
            return;
        }
        super.onBackPressed();
    }

    private void updateSubtitle() {
        String extra = "";
        if (!store.hiddenAlbums.isEmpty()) {
            extra = " · " + store.hiddenAlbums.size() + " 个已隐藏";
        }
        int videos = 0;
        for (int i = 0; i < store.all.size(); i++) {
            if (store.all.get(i).isVideo) {
                videos++;
            }
        }
        int photos = store.all.size() - videos;
        String count = photos + " 张图片"
                + (videos > 0 ? " · " + videos + " 个视频" : "");
        if (rearranging) {
            subtitle.setText("整理模式 · 长按相册拖动 · 按返回完成");
        } else {
            subtitle.setText(count + " · " + store.albums.size() + " 个相册" + extra);
        }
        boolean none = store.albums.isEmpty()
                && (!store.trashSupported() || store.trashed.isEmpty());
        emptyView.setVisibility(none ? View.VISIBLE : View.GONE);
        grid.setVisibility(none ? View.GONE : View.VISIBLE);
    }

    private Album trashAlbum;

    private Album trashAlbum() {
        if (trashAlbum == null) {
            trashAlbum = new Album();
            trashAlbum.id = ImageStore.TRASH_ID;
            trashAlbum.name = "回收站";
        }
        return trashAlbum;
    }

    // ---------------------------------------------------------------- adapter

    private class AlbumAdapter extends BaseAdapter {

        private final ArrayList<Album> data = new ArrayList<Album>();

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Album getItem(int position) {
            return position < data.size() ? data.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            Album a = getItem(position);
            return a == null ? 0 : a.id;
        }

        private ArrayList<ImageItem> imagesOf(Album a) {
            return a.id == ImageStore.ALL_ID ? store.all : a.images;
        }

        private ImageItem coverOf(Album a) {
            return a.cover();   // 走 Album.cover():用户设过自定义封面就用那张
        }

        @Override
        public void notifyDataSetChanged() {
            data.clear();
            // 不再插入「全部」这张假相册:只看相册,少一张碍事的卡片
            // 回收站单独当成一张相册卡放在最前面,比藏在菜单里直观
            data.addAll(store.albums);
            // 回收站永远排最后,不占相册的位置
            if (store.trashSupported()) {
                Album t = trashAlbum();
                t.images.clear();
                t.images.addAll(store.trashed);
                data.add(t);
            }
            super.notifyDataSetChanged();
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FrameLayout cell;
            Holder h;
            if (convertView == null) {
                cell = new FrameLayout(AlbumListActivity.this);
                cell.setLayoutParams(new AbsListView.LayoutParams(cellPx, cellPx));
                cell.setForeground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(AlbumListActivity.this, 18)));
                cell.setOnTouchListener(new View.OnTouchListener() {
                    @Override
                    public boolean onTouch(View v, android.view.MotionEvent e) {
                        int a = e.getActionMasked();
                        if (a == android.view.MotionEvent.ACTION_DOWN) {
                            v.animate().scaleX(0.975f).scaleY(0.975f).setDuration(90).start();
                        } else if (a == android.view.MotionEvent.ACTION_UP
                                || a == android.view.MotionEvent.ACTION_CANCEL) {
                            v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                        }
                        return false;
                    }
                });
                RoundedThumbView thumb = new RoundedThumbView(AlbumListActivity.this, 18);
                cell.addView(thumb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                View scrim = new View(AlbumListActivity.this);
                scrim.setBackground(Ui.scrim());
                cell.addView(scrim, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                TextView handle = Ui.text(AlbumListActivity.this, 13, 0xE6FFFFFF, true);
                handle.setText("≡");
                handle.setGravity(Gravity.CENTER);
                handle.setBackground(Ui.rippleRound(0x73000000, Ui.dpf(AlbumListActivity.this, 11)));
                handle.setVisibility(View.GONE);
                FrameLayout.LayoutParams hnd = new FrameLayout.LayoutParams(
                        Ui.dp(AlbumListActivity.this, 30), Ui.dp(AlbumListActivity.this, 30));
                hnd.gravity = Gravity.TOP | Gravity.END;
                hnd.topMargin = Ui.dp(AlbumListActivity.this, 6);
                hnd.rightMargin = Ui.dp(AlbumListActivity.this, 6);
                cell.addView(handle, hnd);
                handle.setOnTouchListener(new View.OnTouchListener() {
                    @Override
                    public boolean onTouch(View hv, android.view.MotionEvent e) {
                        if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                            View cell = (View) hv.getParent();
                            Object tag = cell.getTag();
                            if (tag instanceof Holder) {
                                startAlbumDrag(cell, ((Holder) tag).pos);
                            }
                        }
                        return true;
                    }
                });

                TextView badge = Ui.text(AlbumListActivity.this, 30, 0x66FFFFFF, false);
                badge.setGravity(Gravity.CENTER);
                badge.setVisibility(View.GONE);
                cell.addView(badge, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                LinearLayout info = new LinearLayout(AlbumListActivity.this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(Ui.dp(AlbumListActivity.this, 12), 0,
                        Ui.dp(AlbumListActivity.this, 12), Ui.dp(AlbumListActivity.this, 10));
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.gravity = Gravity.BOTTOM;
                cell.addView(info, ilp);

                TextView name = Ui.text(AlbumListActivity.this, 14.5f, 0xFFFFFFFF, true);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                info.addView(name);
                TextView count = Ui.text(AlbumListActivity.this, 11.5f, 0xB3FFFFFF, false);
                info.addView(count);

                // 整理模式下才由卡片自己接管手势(长按=拖动);平时把点击交回 GridView
                h = new Holder();
                h.clickInRearrange = new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Toast.makeText(AlbumListActivity.this,
                                "整理模式:长按拖动,按返回完成", Toast.LENGTH_SHORT).show();
                    }
                };
                h.dragInRearrange = new View.OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View v) {
                        Object tag = v.getTag();
                        if (!(tag instanceof Holder) || adapter == null) {
                            return false;
                        }
                        int pos = ((Holder) tag).pos;
                        Album a = adapter.getItem(pos);
                        if (a == null || a.id == ImageStore.TRASH_ID) {
                            return false;    // 回收站不参与排序
                        }
                        startAlbumDrag(v, pos);
                        return true;
                    }
                };

                h.handle = handle;
                h.badge = badge;
                h.thumb = thumb;
                h.name = name;
                h.count = count;
                cell.setTag(h);
                convertView = cell;
            } else {
                h = (Holder) convertView.getTag();
            }
            convertView.setLayoutParams(new AbsListView.LayoutParams(cellPx, cellPx));
            Album a = getItem(position);
            if (a == null) {
                return convertView;
            }
            h.pos = position;
            boolean custom = rearranging && a.id != ImageStore.TRASH_ID;
            h.handle.setVisibility(custom ? View.VISIBLE : View.GONE);
            // 整理模式:卡片自己吃手势(拖动);平时:完全不拦,点击交给 GridView 的 item 监听
            if (rearranging) {
                convertView.setOnClickListener(h.clickInRearrange);
                convertView.setOnLongClickListener(h.dragInRearrange);
            } else {
                convertView.setOnClickListener(null);
                convertView.setOnLongClickListener(null);
                convertView.setClickable(false);
                convertView.setLongClickable(false);
            }
            ArrayList<ImageItem> imgs = imagesOf(a);
            h.name.setText(a.name);
            h.count.setText(imgs.size() + " 项");
            ImageItem cover = coverOf(a);
            if (cover != null) {
                h.badge.setVisibility(View.GONE);
                ThumbLoader.get(AlbumListActivity.this).load(h.thumb, cover, cellPx, cellPx);
            } else {
                h.thumb.setImage(null);
                // 空相册 / 空回收站:中间放个大图标,别留一块黑
                h.badge.setText(a.id == ImageStore.TRASH_ID ? "🗑" : "");
                h.badge.setVisibility(View.VISIBLE);
            }
            return convertView;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            return getView(position, convertView, parent);
        }
    }

    private static class Holder {
        View.OnClickListener clickInRearrange;
        View.OnLongClickListener dragInRearrange;
        TextView handle;
        int pos;
        TextView badge;
        RoundedThumbView thumb;
        TextView name;
        TextView count;
    }
}

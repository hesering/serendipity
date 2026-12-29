package com.serendipity.gallery;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;

/**
 * 存储与缓存。
 *
 * 为什么要自己做一个(系统设置里本来就有"清除缓存"):
 *  1. 系统那个只给一个总数,你不知道 180MB 是缩略图还是半截视频;
 *  2. 系统那个是一刀切,想只清缩略图不行;
 *  3. 这里**只删 cacheDir 里的东西,永远不碰相册目录**,照片一张都不会少。
 */
public class StorageActivity extends Activity {

    private TextView thumbSize;
    private TextView tempSize;
    private TextView indexSize;
    private boolean working;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        // ---------------------------------------------------------- 头部
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 10));

        TextView back = Ui.text(this, 22, Ui.TEXT, false);
        back.setText("‹");
        back.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 14), 0);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        head.addView(back);

        TextView title = Ui.text(this, 19, Ui.TEXT, true);
        title.setText("存储与缓存");
        head.addView(title);
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---------------------------------------------------------- 三行
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 4));

        thumbSize = row(list, "缩略图缓存", "滑过的照片都存了一份小图,删了会自动重建", true,
                new Runnable() {
                    @Override
                    public void run() {
                        ThumbLoader.get(app()).clearDisk();
                        afterClear("缩略图缓存已清空");
                    }
                });

        tempSize = row(list, "临时文件", "导出中间文件 + 查重的哈希库", true,
                new Runnable() {
                    @Override
                    public void run() {
                        clearTemp(app());
                        afterClear("临时文件已清空");
                    }
                });

        indexSize = row(list, "查重索引", "重复照片扫描过的哈希,删了下次要重算", true,
                new Runnable() {
                    @Override
                    public void run() {
                        DupScan.clearIndex(app());
                        afterClear("查重索引已清空");
                    }
                });


        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---------------------------------------------------------- 全部清理
        TextView all = Ui.text(this, 14.5f, Ui.ACCENT, true);
        all.setText("全部清理");
        all.setGravity(Gravity.CENTER);
        all.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        all.setBackground(Ui.rippleRound(0x1A4C9AFF, Ui.dpf(this, 14)));
        all.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ThumbLoader.get(app()).clearDisk();
                clearTemp(app());
                DupScan.clearIndex(app());
                afterClear("缓存已全部清空");
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), 0);
        root.addView(all, alp);

        TextView note = Ui.text(this, 12, Ui.SUB, false);
        note.setText("清理缓存不会删除任何照片。\n"
                + "磁盘缓存平时不设上限 —— 只有手机剩余空间低于 5GB 时,\n"
                + "才会自动删掉最旧的一半。");
        note.setLineSpacing(Ui.dpf(this, 3), 1f);
        note.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), 0);
        root.addView(note);

        setContentView(root);
        refresh();
    }

    private Context app() {
        return getApplicationContext();
    }

    // ------------------------------------------------------------------ 行

    /** @return 右侧显示占用大小的那个 TextView */
    private TextView row(LinearLayout parent, String name, String sub, boolean clearable,
                         final Runnable clear) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14));
        row.setBackground(Ui.rippleRound(0x14FFFFFF, Ui.dpf(this, 14)));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView t = Ui.text(this, 14.5f, Ui.TEXT, true);
        t.setText(name);
        left.addView(t);

        TextView d = Ui.text(this, 11.5f, Ui.SUB, false);
        d.setText(sub);
        d.setPadding(0, Ui.dp(this, 3), 0, 0);
        left.addView(d);
        row.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView size = Ui.text(this, 13, Ui.TEXT, false);
        size.setText("…");
        size.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(size);

        if (clearable && clear != null) {
            TextView btn = Ui.text(this, 13, Ui.ACCENT, true);
            btn.setText("清理");
            btn.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
            btn.setBackground(Ui.rippleRound(0x1A4C9AFF, Ui.dpf(this, 10)));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMargins(Ui.dp(this, 14), 0, Ui.dp(this, 4), 0);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (working) {
                        return;
                    }
                    working = true;
                    clear.run();
                }
            });
            row.addView(btn, blp);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, Ui.dp(this, 8));
        parent.addView(row, lp);
        return size;
    }

    // ------------------------------------------------------------------ 统计 / 清理

    private void afterClear(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        refresh();
    }

    private void refresh() {
        if (thumbSize != null) {
            thumbSize.setText("计算中…");
        }
        if (tempSize != null) {
            tempSize.setText("计算中…");
        }
        final Context c = app();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final long t = ThumbLoader.get(c).diskSize();
                final long m = tempBytes(c);
                final long x = DupScan.indexSize(c);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        working = false;
                        if (thumbSize != null) {
                            thumbSize.setText(human(t));
                        }
                        if (tempSize != null) {
                            tempSize.setText(human(m));
                        }
                        if (indexSize != null) {
                            indexSize.setText(human(x));
                        }
                    }
                });
            }
        }, "serendipity-cache-size").start();
    }

    /** 缓存目录里**除了缩略图**都算临时文件 */
    private static long tempBytes(Context c) {
        File dir = c.getCacheDir();
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) {
            return 0;
        }
        long n = 0;
        for (File f : fs) {
            if ("thumbs".equals(f.getName())) {
                continue;
            }
            n += sizeOf(f);
        }
        return n;
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        if (f.isFile()) {
            return f.length();
        }
        long n = 0;
        File[] fs = f.listFiles();
        if (fs != null) {
            for (File g : fs) {
                n += sizeOf(g);
            }
        }
        return n;
    }

    private static void clearTemp(Context c) {
        File dir = c.getCacheDir();
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if ("thumbs".equals(f.getName())) {
                continue;
            }
            deleteTree(f);
        }
    }

    private static void deleteTree(File f) {
        try {
            if (f.isDirectory()) {
                File[] fs = f.listFiles();
                if (fs != null) {
                    for (File g : fs) {
                        deleteTree(g);
                    }
                }
            }
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    private static String human(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024) {
            return String.format(Locale.CHINA, "%.0f KB", bytes / 1024f);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.CHINA, "%.1f MB", bytes / 1024f / 1024f);
        }
        return String.format(Locale.CHINA, "%.2f GB", bytes / 1024f / 1024f / 1024f);
    }
}

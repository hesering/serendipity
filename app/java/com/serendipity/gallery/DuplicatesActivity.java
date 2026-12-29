package com.serendipity.gallery;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 重复照片。
 *
 * 两种模式(用户只关心"快"和"准"):
 *  · **普通模式**:按大小粗筛 + 头尾各 64KB 指纹 —— 几秒,不用建库
 *  · **哈希模式**:整份 SHA-256,并建一份哈希库(第二次扫就快了)
 *
 * 结果按"能省多少空间"从大到小排。每组默认**保留最早的那一张**,
 * 点任意一张可以改成保留它;最后一次性把多余的移到系统回收站(可撤销)。
 */
public class DuplicatesActivity extends Activity implements ImageStore.Listener {

    private boolean scanning;
    /** 非空 = "只看这一张的相同内容"模式(从大图或相册菜单进来),不显示扫描按钮 */
    private String singleKey;
    private boolean singleWhenReady;
    private boolean scanWhenReady;

    private final ArrayList<DupScan.Group> groups = new ArrayList<DupScan.Group>();
    /** 每组保留第几张 */
    private final ArrayList<Integer> keep = new ArrayList<Integer>();

    private TextView scanBtn, progressText, bottomBtn, pageTitle;
    private LinearLayout scanRow;
    private ProgressBar progress;
    private LinearLayout results;
    private LinearLayout bottomBar;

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
        head.setPadding(Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 6));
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
        pageTitle = Ui.text(this, 19, Ui.TEXT, true);
        pageTitle.setText("重复照片");
        head.addView(pageTitle);
        root.addView(head);

        // ---------------------------------------------------------- 扫描按钮 + 进度
        scanRow = new LinearLayout(this);
        scanRow.setOrientation(LinearLayout.VERTICAL);

        scanBtn = Ui.text(this, 15, Ui.TEXT, true);
        scanBtn.setText("开始扫描");
        scanBtn.setGravity(Gravity.CENTER);
        scanBtn.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        scanBtn.setBackground(Ui.rippleRound(0x22FFFFFF, Ui.dpf(this, 14)));
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scanning) {
                    DupScan.cancelled = true;
                    progressText.setText("正在停下…");
                } else {
                    startScan();
                }
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), 0);
        scanRow.addView(scanBtn, slp);

        progressText = Ui.text(this, 12, Ui.SUB, false);
        progressText.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), 0);
        scanRow.addView(progressText);
        root.addView(scanRow);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgress(0);
        progress.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) {
            progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
            progress.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        }
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 4));
        plp.setMargins(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), 0);
        root.addView(progress, plp);

        // ---------------------------------------------------------- 结果
        ScrollView sv = new ScrollView(this);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 12));
        sv.addView(results);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------------------------------------------------------- 底部
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 18));
        bottomBtn = Ui.text(this, 15, 0xFFFFFFFF, true);
        bottomBtn.setGravity(Gravity.CENTER);
        bottomBtn.setPadding(0, Ui.dp(this, 15), 0, Ui.dp(this, 15));
        bottomBtn.setBackground(Ui.rippleRound(0x33FF5A5F, Ui.dpf(this, 14)));
        bottomBtn.setTextColor(Ui.DANGER);
        bottomBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                trashExtras();
            }
        });
        bottomBar.addView(bottomBtn);
        bottomBar.setVisibility(View.GONE);
        root.addView(bottomBar);

        setContentView(root);
        singleKey = getIntent().getStringExtra("key");
        if (singleKey != null) {
            // 从"大图"或"相册长按菜单"进来:只看这一张的相同内容,不显示扫描按钮
            pageTitle.setText("相同内容");
            scanRow.removeView(scanBtn);
            startSingle();
        } else {
            progressText.setText("按内容判定:每个文件整份算 SHA-256。\n"
                    + "第一次要几分钟(建库),之后每次再扫都是一两秒。\n"
                    + "结果里会标出每张图在哪个文件夹,方便你核验。");
        }
    }

    // ------------------------------------------------------------------ 扫描

    private void startScan() {
        ImageStore store = ImageStore.get(this);
        if (store.all.isEmpty()) {
            scanWhenReady = true;
            progressText.setText("正在读取相册…");
            store.load(true, this);
            return;
        }
        doScan(store);
    }

    private void doScan(ImageStore store) {
        scanning = true;
        scanBtn.setText("停止");
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        progressText.setText("正在算哈希并建索引(第一次会慢)…");
        groups.clear();
        keep.clear();
        results.removeAllViews();
        bottomBar.setVisibility(View.GONE);

        final ArrayList<ImageItem> all = new ArrayList<ImageItem>(store.all);
        DupScan.start(getApplicationContext(), all, new DupScan.Cb() {
            @Override
            public void onProgress(final int done, final int total) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!scanning) {
                            return;
                        }
                        int pct = total <= 0 ? 0 : (int) (done * 1000L / total);
                        progress.setProgress(pct);
                        progressText.setText(String.format(Locale.CHINA,
                                "算哈希 %d / %d", done, total));
                    }
                });
            }

            @Override
            public void onDone(final boolean ok, final ArrayList<DupScan.Group> out) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        scanning = false;
                        scanBtn.setText("重新扫描");
                        progress.setVisibility(View.GONE);
                        if (!ok) {
                            progressText.setText("停止了。已经扫到的结果不会保留。");
                            return;
                        }
                        groups.clear();
                        groups.addAll(out);
                        keep.clear();
                        for (int i = 0; i < groups.size(); i++) {
                            keep.add(0);
                        }
                        render();
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ 只看这一张

    private void startSingle() {
        ImageStore st = ImageStore.get(this);
        if (st.all.isEmpty()) {
            singleWhenReady = true;
            progressText.setText("正在读取相册…");
            st.load(true, this);
            return;
        }
        doSingle(st);
    }

    private void doSingle(ImageStore st) {
        ImageItem target = null;
        for (int i = 0; i < st.all.size(); i++) {
            if (singleKey.equals(st.all.get(i).key())) {
                target = st.all.get(i);
                break;
            }
        }
        if (target == null) {
            progressText.setText("找不到这张照片了。");
            return;
        }
        final ImageItem t = target;
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        progressText.setText("正在比内容(只比大小相同的几个文件,马上就好)…");
        final ArrayList<ImageItem> all = new ArrayList<ImageItem>(st.all);
        DupScan.findSame(getApplicationContext(), all, t, new DupScan.Found() {
            @Override
            public void onFound(final boolean ok, final ArrayList<ImageItem> items) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            progress.setIndeterminate(false);
                        } catch (Throwable ignored) {
                        }
                        progress.setVisibility(View.GONE);
                        groups.clear();
                        keep.clear();
                        if (!ok) {
                            progressText.setText("这张图读不出来,没法算内容。");
                            results.removeAllViews();
                            bottomBar.setVisibility(View.GONE);
                            return;
                        }
                        if (items.size() <= 1) {
                            progressText.setText("没有发现内容相同的照片。\n"
                                    + "这张在 " + folderOf(t) + "。");
                            results.removeAllViews();
                            bottomBar.setVisibility(View.GONE);
                            return;
                        }
                        DupScan.Group g = DupScan.groupOf(items);
                        groups.add(g);
                        keep.add(0);
                        progressText.setText("共 " + g.items.size() + " 张内容一模一样,"
                                + "存在 " + foldersOf(g) + " 个文件夹里。\n"
                                + "点一行看原图;点「▸ 文件夹」跳到那个相册;点右边按钮决定留哪张。");
                        render();
                    }
                });
            }
        });
    }

    private int foldersOf(DupScan.Group g) {
        java.util.HashSet<String> set = new java.util.HashSet<String>();
        for (int i = 0; i < g.items.size(); i++) {
            set.add(folderOf(g.items.get(i)));
        }
        return set.size();
    }

    @Override
    public void onStoreReady(boolean ok) {
        if (isFinishing()) {
            return;
        }
        if (singleWhenReady) {
            singleWhenReady = false;
            doSingle(ImageStore.get(this));
            return;
        }
        if (!scanWhenReady) {
            return;
        }
        scanWhenReady = false;
        doScan(ImageStore.get(this));
    }

    // ------------------------------------------------------------------ 结果

    private void render() {
        results.removeAllViews();
        if (groups.isEmpty()) {
            progressText.setText("没有发现重复的照片。");
            bottomBar.setVisibility(View.GONE);
            return;
        }
        int totalDup = 0;
        long totalWaste = 0;
        for (DupScan.Group g : groups) {
            totalDup += g.items.size() - 1;
            totalWaste += g.wasted;
        }
        if (singleKey == null) {
            progressText.setText("找到 " + groups.size() + " 组,重复 "
                    + totalDup + " 张,可省 " + human(totalWaste)
                    + "\n点一行看原图;点「▸ 文件夹」跳到那个相册;点右边按钮决定留哪张。");
        }

        for (int gi = 0; gi < groups.size(); gi++) {
            results.addView(card(gi));
        }
        bottomBar.setVisibility(View.VISIBLE);
        updateBottom();
    }

    private View card(final int gi) {
        final DupScan.Group g = groups.get(gi);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 8));
        card.setBackground(Ui.round(0x14FFFFFF, Ui.dpf(this, 16)));

        java.util.HashSet<String> folders = new java.util.HashSet<String>();
        for (int i = 0; i < g.items.size(); i++) {
            folders.add(folderOf(g.items.get(i)));
        }
        TextView head = Ui.text(this, 12.5f, Ui.SUB, false);
        head.setText(g.items.size() + " 张一样 · 可省 " + human(g.wasted)
                + (folders.size() > 1 ? " · 来自 " + folders.size() + " 个文件夹" : ""));
        card.addView(head);

        // 一行一张:横排三张的时候名字、文件夹、大小全挤没了,看不清就不敢删
        for (int i = 0; i < g.items.size(); i++) {
            card.addView(row(gi, i));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, Ui.dp(this, 10));
        card.setLayoutParams(lp);
        return card;
    }

    /** 一组里的一行:缩略图 + 文件名 + 所在相册(可点进去) + 大小/日期 + 保留按钮 */
    private View row(final int gi, final int ii) {
        final DupScan.Group g = groups.get(gi);
        final ImageItem item = g.items.get(ii);
        final boolean isKeep = keep.get(gi) == ii;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        row.setBackground(Ui.rippleRound(0x14FFFFFF, Ui.dpf(this, 12)));

        int side = Ui.dp(this, 76);
        RoundedThumbView thumb = new RoundedThumbView(this, 10);
        ThumbLoader.get(this).load(thumb, item, side, side);
        thumb.setAlpha(isKeep ? 1f : 0.55f);
        row.addView(thumb, new LinearLayout.LayoutParams(side, side));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 8), 0);

        TextView name = Ui.text(this, 13, isKeep ? Ui.TEXT : Ui.SUB, true);
        name.setText(item.name == null || item.name.isEmpty() ? "(没有文件名)" : item.name);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        mid.addView(name);

        // 所在相册 —— 点它跳到那个相册
        TextView folder = Ui.text(this, 11.5f, Ui.ACCENT, false);
        folder.setText("▸ " + folderOf(item));
        folder.setMaxLines(1);
        folder.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        folder.setPadding(Ui.dp(this, 7), Ui.dp(this, 4), Ui.dp(this, 7), Ui.dp(this, 4));
        folder.setBackground(Ui.rippleRound(0x1A4C9AFF, Ui.dpf(this, 8)));
        folder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAlbumOf(item);
            }
        });
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(Ui.dp(this, -7), Ui.dp(this, 4), 0, 0);
        mid.addView(folder, flp);

        StringBuilder meta = new StringBuilder(ImageStore.formatSize(item.size));
        if (item.isVideo) {
            String d = ImageStore.formatDuration(item.durationMs);
            if (!d.isEmpty()) {
                meta.append("  ·  ").append(d);
            }
        }
        String date = ImageStore.formatDate(item.dateAdded);
        if (!date.isEmpty()) {
            meta.append("  ·  ").append(date);
        }
        TextView sub = Ui.text(this, 11, 0xFF6A6A76, false);
        sub.setText(meta);
        sub.setPadding(0, Ui.dp(this, 3), 0, 0);
        mid.addView(sub);

        row.addView(mid, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = Ui.text(this, 11, isKeep ? 0xFF0B0B0D : Ui.SUB, true);
        badge.setGravity(Gravity.CENTER);
        badge.setText(isKeep ? "保留" : "删");
        badge.setBackground(Ui.round(isKeep ? Ui.ACCENT : 0xCC101014, Ui.dpf(this, 9)));
        badge.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        badge.setClickable(true);
        badge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                keep.set(gi, ii);
                render();
            }
        });
        row.addView(badge);

        // 点这一行 = 看原图核验(组内左右滑)
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openVerify(gi, ii);
            }
        });

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, Ui.dp(this, 6), 0, 0);
        row.setLayoutParams(rlp);
        return row;
    }

    /** 跳到这张图所在的那个相册 */
    private void openAlbumOf(ImageItem it) {
        if (it == null || it.bucketId == 0) {
            return;
        }
        try {
            Intent i = new Intent(this, PhotoGridActivity.class);
            i.putExtra("bucket", it.bucketId);
            i.putExtra("title", it.bucketName == null ? "" : it.bucketName);
            i.putExtra("focus", it.key());   // 到了相册直接定位到这张
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开这个相册", Toast.LENGTH_SHORT).show();
        }
    }

    /** 这张图在哪:优先用真实路径,老系统退回相册名 */
    private static String folderOf(ImageItem it) {
        String p = it.relativePath;
        if (p != null && !p.isEmpty()) {
            while (p.endsWith("/")) {
                p = p.substring(0, p.length() - 1);
            }
            return p;
        }
        if (it.bucketName != null && !it.bucketName.isEmpty()) {
            return it.bucketName;
        }
        return "未知文件夹";
    }

    /** 打开原图核验:把这一组的几张丢给大图页,组内左右滑 */
    private void openVerify(int gi, int index) {
        DupScan.Group g = groups.get(gi);
        String[] keys = new String[g.items.size()];
        for (int i = 0; i < g.items.size(); i++) {
            keys[i] = g.items.get(i).key();
        }
        try {
            Intent i = new Intent(this, ViewerActivity.class);
            i.putExtra("bucket", ImageStore.ALL_ID);
            i.putExtra("keys", keys);
            i.putExtra("key", g.items.get(index).key());
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateBottom() {
        int n = 0;
        for (int i = 0; i < groups.size(); i++) {
            n += groups.get(i).items.size() - 1;
        }
        bottomBtn.setText(n <= 0 ? "没有要删的" : ("把多余 " + n + " 张移到回收站"));
        bottomBtn.setEnabled(n > 0);
    }

    /** 一键去重:第 1 步是我们自己的确认框,第 2 步是系统回收站的确认框 */
    private void trashExtras() {
        final ArrayList<ImageItem> victims = new ArrayList<ImageItem>();
        for (int i = 0; i < groups.size(); i++) {
            DupScan.Group g = groups.get(i);
            int k = keep.get(i);
            for (int j = 0; j < g.items.size(); j++) {
                if (j != k) {
                    victims.add(g.items.get(j));
                }
            }
        }
        if (victims.isEmpty()) {
            return;
        }
        long waste = 0;
        for (int i = 0; i < victims.size(); i++) {
            waste += Math.max(0, victims.get(i).size);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("把这 " + victims.size() + " 张移到回收站?")
                .setMessage("每组会保留你选的那一张(没改过就是最早的一张),"
                        + "每组至少留一张。\n\n"
                        + "能省出约 " + human(waste) + "。\n"
                        + "这些照片进的是**系统回收站**,随时可以恢复。")
                .setNegativeButton("再想想", null)
                .setPositiveButton("下一步", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            if (!MediaOps.trash(DuplicatesActivity.this, victims)) {
                                Toast.makeText(DuplicatesActivity.this,
                                        "调不起系统回收站", Toast.LENGTH_SHORT).show();
                            }   // 系统还会再问一次
                        } else {
                            MediaOps.delete(DuplicatesActivity.this, victims, null);
                        }
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == MediaOps.REQ_TRASH || req == MediaOps.REQ_DELETE) {
            if (res == RESULT_OK) {
                ImageStore.get(this).invalidate();
                Toast.makeText(this, "已移到回收站,回去看看", Toast.LENGTH_SHORT).show();
                finish();
            } else {
                Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static String human(long bytes) {
        if (bytes <= 0) {
            return "0 B";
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

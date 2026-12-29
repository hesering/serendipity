package com.serendipity.gallery;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 重复照片扫描 —— **只按内容判定:整份 SHA-256**。
 *
 * 曾经还有一个"普通模式"(大小粗筛 + 头 64KB + 尾 64KB)。真机实测下来:
 * 速度并没有快多少(该读的文件一样要走一遍),准确度却不如全量哈希,
 * 所以直接砍掉 —— 一个判据,一个结果,不用再解释"这次用的是哪个模式"。
 *
 * **索引缓存**:`cacheDir/dup-index.txt`,一行一图 `key | 大小 | 加入日期 | 哈希`。
 * 失效规则:key / 大小 / 加入日期 任何一个变了就重算 —— 文件被替换过一定重算。
 * 所以第一次几分钟,之后**每次再扫都是一两秒**(读索引 + 分组)。
 * 存的是**索引**不是**分组**:分组重算毫秒级,存结果只会多一个"什么时候变脏"的坑。
 */
public final class DupScan {

    public interface Found {
        void onFound(boolean ok, ArrayList<ImageItem> items);
    }

    /** 相册内"只看内容一样"的结果:返回所有"同内容不止一份"的 key */
    public interface KeySet {
        void onKeys(boolean ok, ArrayList<String> keys,
                    HashMap<String, String> hashOf, int hashed);
    }

    public interface Cb {
        void onProgress(int done, int total);

        void onDone(boolean ok, ArrayList<Group> groups);
    }

    /** 一组重复的照片 */
    public static class Group {
        public final ArrayList<ImageItem> items = new ArrayList<ImageItem>();
        /** 只留一张之外,能省下的字节数 */
        public long wasted;
    }

    public static volatile boolean cancelled;

    private static final int CHUNK = 64 * 1024;
    private static final String IDX = "dup-index.txt";
    /** 索引格式版本:结构改了就把版本号 +1,旧文件自动作废重算 */
    private static final String IDX_VER = "#v2";
    private static final int SAVE_EVERY = 200;

    private DupScan() {
    }

    /** 索引里一条记录 */
    private static final class Ent {
        long size;
        long date;
        String hash = "-";
    }

    public static void start(final Context ctx, final List<ImageItem> all, final Cb cb) {
        cancelled = false;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                ArrayList<Group> out = null;
                boolean ok = false;
                try {
                    Map<String, Ent> idx = loadIndex(ctx);
                    out = byHash(ctx, all, idx, cb);
                    prune(idx, all);
                    saveIndex(ctx, idx);
                    ok = true;
                } catch (Throwable ignored) {
                }
                final boolean fok = ok && !cancelled;
                final ArrayList<Group> fout = out == null ? new ArrayList<Group>() : out;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.onDone(fok, fout);
                        }
                    }
                });
            }
        }, "serendipity-dup");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    // ------------------------------------------------------------------ 哈希模式

    private static ArrayList<Group> byHash(Context c, List<ImageItem> all,
                                           Map<String, Ent> idx, Cb cb) {
        HashMap<String, ArrayList<ImageItem>> byKey = new HashMap<String, ArrayList<ImageItem>>();
        int total = all.size();
        int computed = 0;
        if (cb != null) {
            cb.onProgress(0, total);
        }
        for (int i = 0; i < total; i++) {
            if (cancelled) {
                break;
            }
            ImageItem it = all.get(i);
            Ent e = fresh(idx, it);
            if ("-".equals(e.hash)) {
                String h = fullHash(c, it);
                if (h != null) {
                    e.hash = h;
                    if (++computed % SAVE_EVERY == 0) {
                        saveIndex(c, idx);
                    }
                }
            }
            if (!"-".equals(e.hash)) {
                ArrayList<ImageItem> l = byKey.get(e.hash);
                if (l == null) {
                    l = new ArrayList<ImageItem>();
                    byKey.put(e.hash, l);
                }
                l.add(it);
            }
            if (cb != null && (i % 4 == 0 || i == total - 1)) {
                cb.onProgress(i + 1, total);
            }
        }
        return collect(byKey);
    }

    /** 取一条**还有效**的记录:大小或加入日期变了就当成没有,重新算 */
    private static Ent fresh(Map<String, Ent> idx, ImageItem it) {
        String k = it.key();
        Ent e = idx.get(k);
        if (e == null || e.size != it.size || e.date != it.dateAdded) {
            e = new Ent();
            e.size = it.size;
            e.date = it.dateAdded;
            idx.put(k, e);
        }
        return e;
    }

    /**
     * 现场找"内容完全相同"的照片 —— **不需要先跑一次全库扫描**。
     *
     * 关键一步:同一份内容必然**同大小**,所以先用大小筛出候选(通常就几个),
     * 再比整份哈希。索引里已经有哈希的直接用,没有的当场算(算几个文件而已)。
     * 结果顺手写回索引,下次更快。
     */
    public static void findSame(final Context ctx, final List<ImageItem> all,
                                final ImageItem target, final Found cb) {
        cancelled = false;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                ArrayList<ImageItem> hits = new ArrayList<ImageItem>();
                try {
                    Map<String, Ent> idx = loadIndex(ctx);
                    Ent te = fresh(idx, target);
                    if ("-".equals(te.hash)) {
                        te.hash = fullHash(ctx, target);
                    }
                    if (!"-".equals(te.hash)) {
                        for (int i = 0; i < all.size(); i++) {
                            if (cancelled) {
                                break;
                            }
                            ImageItem it = all.get(i);
                            if (it.size != target.size) {
                                continue;      // 同内容必然同大小
                            }
                            String h;
                            if (it.key().equals(target.key())) {
                                h = te.hash;
                            } else {
                                Ent e = fresh(idx, it);
                                if ("-".equals(e.hash)) {
                                    e.hash = fullHash(ctx, it);
                                }
                                h = e.hash;
                            }
                            if (te.hash.equals(h)) {
                                hits.add(it);
                            }
                        }
                    }
                    saveIndex(ctx, idx);
                    ok = !"-".equals(te.hash);
                } catch (Throwable ignored) {
                }
                final boolean fok = ok;
                final ArrayList<ImageItem> fhits = hits;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.onFound(fok, fhits);
                        }
                    }
                });
            }
        }, "serendipity-same");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /**
     * **相册内**找内容一样的(不是全库)。
     *
     * 关键:先按**文件大小**分组,只对"大小撞了"的那几组算哈希 ——
     * 一般人一个相册里同大小的照片屈指可数,所以是秒级;
     * 而"同内容必然同大小"保证不会漏。
     */
    public static void sameInAlbum(final Context ctx, final List<ImageItem> items,
                                   final KeySet cb) {
        cancelled = false;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = true;
                int hashed = 0;
                ArrayList<String> out = new ArrayList<String>();
                HashMap<String, String> hashOf = new HashMap<String, String>();
                try {
                    // 1) 按大小分桶
                    HashMap<Long, ArrayList<ImageItem>> bySize =
                            new HashMap<Long, ArrayList<ImageItem>>();
                    for (int i = 0; i < items.size(); i++) {
                        ImageItem it = items.get(i);
                        if (it.size <= 0) {
                            continue;
                        }
                        ArrayList<ImageItem> l = bySize.get(it.size);
                        if (l == null) {
                            l = new ArrayList<ImageItem>(2);
                            bySize.put(it.size, l);
                        }
                        l.add(it);
                    }

                    Map<String, Ent> idx = loadIndex(ctx);
                    // 2) 只对撞了大小的算哈希
                    for (ArrayList<ImageItem> l : bySize.values()) {
                        if (l.size() < 2) {
                            continue;
                        }
                        HashMap<String, ArrayList<ImageItem>> byHash =
                                new HashMap<String, ArrayList<ImageItem>>();
                        for (int i = 0; i < l.size(); i++) {
                            if (cancelled) {
                                throw new RuntimeException("cancel");
                            }
                            ImageItem it = l.get(i);
                            Ent e = fresh(idx, it);
                            if ("-".equals(e.hash)) {
                                e.hash = fullHash(ctx, it);
                                hashed++;
                            }
                            if ("-".equals(e.hash)) {
                                continue;
                            }
                            ArrayList<ImageItem> g = byHash.get(e.hash);
                            if (g == null) {
                                g = new ArrayList<ImageItem>(2);
                                byHash.put(e.hash, g);
                            }
                            g.add(it);
                        }
                        for (Map.Entry<String, ArrayList<ImageItem>> en : byHash.entrySet()) {
                            ArrayList<ImageItem> g = en.getValue();
                            if (g.size() < 2) {
                                continue;
                            }
                            for (int i = 0; i < g.size(); i++) {
                                out.add(g.get(i).key());
                                hashOf.put(g.get(i).key(), en.getKey());
                            }
                        }
                    }
                    saveIndex(ctx, idx);
                } catch (Throwable ignored) {
                }
                final boolean fok = ok;
                final ArrayList<String> fout = out;
                final HashMap<String, String> fhash = hashOf;
                final int fh = hashed;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.onKeys(fok, fout, fhash, fh);
                        }
                    }
                });
            }
        }, "serendipity-samealbum");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /** 把一堆照片整理成一个"组"(按时间排、算能省多少),外部也用它拼单组 */
    public static Group groupOf(List<ImageItem> items) {
        return buildGroup(items);
    }

    // ------------------------------------------------------------------ 分组

    private static Group buildGroup(List<ImageItem> l) {
        Group g = new Group();
        g.items.addAll(l);
        // 最早的在前面:删的时候默认留最早的那张
        Collections.sort(g.items, new Comparator<ImageItem>() {
            @Override
            public int compare(ImageItem a, ImageItem b) {
                if (a.dateAdded == b.dateAdded) {
                    return a.id < b.id ? -1 : (a.id > b.id ? 1 : 0);
                }
                return a.dateAdded < b.dateAdded ? -1 : 1;
            }
        });
        for (int i = 1; i < g.items.size(); i++) {
            g.wasted += Math.max(0, g.items.get(i).size);
        }
        return g;
    }

    private static ArrayList<Group> collect(HashMap<String, ArrayList<ImageItem>> byKey) {
        ArrayList<Group> out = new ArrayList<Group>();
        for (ArrayList<ImageItem> l : byKey.values()) {
            if (l.size() < 2) {
                continue;
            }
            out.add(buildGroup(l));
        }
        Collections.sort(out, new Comparator<Group>() {
            @Override
            public int compare(Group a, Group b) {
                return a.wasted < b.wasted ? 1 : (a.wasted > b.wasted ? -1 : 0);
            }
        });
        return out;
    }

    // ------------------------------------------------------------------ 索引文件

    public static File indexFile(Context c) {
        return new File(c.getCacheDir(), IDX);
    }

    public static long indexSize(Context c) {
        File f = indexFile(c);
        return f.isFile() ? f.length() : 0;
    }

    public static void clearIndex(Context c) {
        try {
            indexFile(c).delete();
        } catch (Throwable ignored) {
        }
    }

    private static Map<String, Ent> loadIndex(Context c) {
        HashMap<String, Ent> m = new HashMap<String, Ent>();
        File f = indexFile(c);
        if (!f.isFile()) {
            return m;
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            if (!IDX_VER.equals(r.readLine())) {
                return m;      // 旧格式:当作没有,重算
            }
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\\|");
                if (p.length < 4) {
                    continue;
                }
                Ent e = new Ent();
                try {
                    e.size = Long.parseLong(p[1]);
                    e.date = Long.parseLong(p[2]);
                } catch (Throwable t) {
                    continue;
                }
                e.hash = p[3];
                m.put(p[0], e);
            }
        } catch (Throwable ignored) {
        } finally {
            close(r);
        }
        return m;
    }

    /** 先写 .tmp 再改名:中途被杀也不会留下半截索引 */
    private static void saveIndex(Context c, Map<String, Ent> idx) {
        File tmp = new File(c.getCacheDir(), IDX + ".tmp");
        OutputStreamWriter w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            w.write(IDX_VER);
            w.write('\n');
            for (Map.Entry<String, Ent> me : idx.entrySet()) {
                Ent e = me.getValue();
                w.write(me.getKey());
                w.write('|');
                w.write(String.valueOf(e.size));
                w.write('|');
                w.write(String.valueOf(e.date));
                w.write('|');
                w.write(e.hash);
                w.write('\n');
            }
            w.flush();
            w.close();
            w = null;
            File dst = indexFile(c);
            if (!tmp.renameTo(dst)) {
                // 某些机型 rename 会失败,退化成"删了再改"
                dst.delete();
                tmp.renameTo(dst);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (w != null) {
                    w.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 把已经不在相册里的条目去掉,索引不会越攒越大 */
    private static void prune(Map<String, Ent> idx, List<ImageItem> all) {
        HashSet<String> live = new HashSet<String>();
        for (int i = 0; i < all.size(); i++) {
            live.add(all.get(i).key());
        }
        idx.keySet().retainAll(live);
    }

    // ------------------------------------------------------------------ 读文件

    private static String fullHash(Context c, ImageItem it) {
        InputStream in = null;
        try {
            in = c.getContentResolver().openInputStream(it.uri());
            if (in == null) {
                return null;
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[CHUNK * 2];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled) {
                    return null;
                }
                md.update(buf, 0, n);
            }
            return hex(md.digest(), 16);
        } catch (Throwable t) {
            return null;
        } finally {
            close(in);
        }
    }

    private static int readSome(InputStream in, byte[] buf) throws Exception {
        int n = 0;
        while (n < buf.length) {
            int r = in.read(buf, n, buf.length - n);
            if (r <= 0) {
                break;
            }
            n += r;
        }
        return n;
    }

    private static void skipFully(InputStream in, long n) throws Exception {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) {
                    return;
                }
                s = 1;
            }
            n -= s;
        }
    }

    private static String hex(byte[] d, int bytes) {
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (int i = 0; i < bytes && i < d.length; i++) {
            sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(d[i] & 0xF, 16));
        }
        return sb.toString();
    }

    private static void close(java.io.Closeable in) {
        try {
            if (in != null) {
                in.close();
            }
        } catch (Throwable ignored) {
        }
    }
}

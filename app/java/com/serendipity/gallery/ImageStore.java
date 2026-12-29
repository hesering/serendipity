package com.serendipity.gallery;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;

/**
 * 全局图片索引。
 *
 * 设计目标:相册再多(几千个文件夹 / 十万张图)也不影响使用体验。
 *  - 只做"一次" MediaStore 游标查询,读出全部图片的元数据(没有任何解码),
 *    在内存里按 bucket 分组;整个过程通常几百毫秒。
 *  - 索引结果常驻内存,后续进入相册/大图页都是零查询。
 *  - 注册 ContentObserver,只有相册内容真的变了才标脏并重建,回前台时增量刷新。
 *  - 绝不在主线程做 IO。
 */
public class ImageStore {

    public static final long ALL_ID = -1L;
    public static final long TRASH_ID = -2L;

    public interface Listener {
        void onStoreReady(boolean ok);
    }

    private static ImageStore sInstance;

    public static synchronized ImageStore get(Context c) {
        if (sInstance == null) {
            sInstance = new ImageStore(c.getApplicationContext());
        }
        return sInstance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Listener> pending = new ArrayList<Listener>();

    /** 所有图片,按拍摄时间倒序 */
    public final ArrayList<ImageItem> all = new ArrayList<ImageItem>();
    /** 可见相册 */
    public final ArrayList<Album> albums = new ArrayList<Album>();
    /** 被隐藏的相册(不在列表里显示,但照片仍在设备上) */
    public final ArrayList<Album> hiddenAlbums = new ArrayList<Album>();
    /** 回收站(Android 11+ 的 MediaStore trash 标记,不占用额外空间) */
    public final ArrayList<ImageItem> trashed = new ArrayList<ImageItem>();

    public volatile boolean loaded = false;
    private volatile boolean dirty = true;
    private volatile boolean loading = false;

    private ImageStore(Context c) {
        app = c;
        // 相册有变化就标脏,下次回到前台时重建索引
        try {
            ContentObserver obs = new ContentObserver(main) {
                @Override
                public void onChange(boolean selfChange) {
                    dirty = true;
                }
            };
            c.getContentResolver().registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs);
            c.getContentResolver().registerContentObserver(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs);
        } catch (Throwable ignored) {
        }
    }

    /** 标记索引已过期(删除/移动/编辑之后调用),下次 load() 会重建 */
    public void invalidate() {
        dirty = true;
    }

    /** 页面销毁时反注册,避免索引重建完还去回调一个已经没了的界面 */
    public void removeListener(Listener l) {
        if (l == null) {
            return;
        }
        synchronized (pending) {
            pending.remove(l);
        }
        synchronized (pendingTrash) {
            pendingTrash.remove(l);
        }
    }

    /** 取某个相册的图片列表(ALL_ID 表示全部) */
    public ArrayList<ImageItem> imagesOf(long albumId) {
        if (albumId == ALL_ID) {
            return all;
        }
        if (albumId == TRASH_ID) {
            return trashed;
        }
        for (int i = 0; i < albums.size(); i++) {
            if (albums.get(i).id == albumId) {
                return albums.get(i).images;
            }
        }
        return all;
    }

    public String nameOf(long albumId) {
        if (albumId == ALL_ID) {
            return app.getString(R.string.all_photos);
        }
        if (albumId == TRASH_ID) {
            return "回收站";
        }
        for (int i = 0; i < albums.size(); i++) {
            if (albums.get(i).id == albumId) {
                return albums.get(i).name;
            }
        }
        return "";
    }

    /**
     * 确保索引可用。索引已就绪且未变脏时,回调在同一个线程里同步触发(零等待)。
     */
    public void load(boolean force, Listener l) {
        boolean fresh = loaded && !dirty;
        if (fresh && !force) {
            if (l != null) {
                l.onStoreReady(true);
            }
            return;
        }
        if (l != null) {
            synchronized (pending) {
                pending.add(l);
            }
        }
        boolean start;
        synchronized (this) {
            start = !loading;
            if (start) {
                loading = true;
            }
        }
        if (start) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    build();
                }
            }, "serendipity-index");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.start();
        }
    }

    // ---------------------------------------------------------------- 查询

    /** 图片 collection */
    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    /** 视频 collection(图片和视频在 MediaStore 里是两个表,id 也会重复) */
    private static final Uri VIDEOS = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

    // bucket_id / bucket_display_name / duration 在图片表和视频表里是同一个列名
    private static final String COL_BUCKET_ID = "bucket_id";
    private static final String COL_BUCKET_NAME = "bucket_display_name";
    private static final String COL_DURATION = "duration";

    private static String[] projection(boolean video, boolean q) {
        ArrayList<String> l = new ArrayList<String>();
        l.add(MediaStore.MediaColumns._ID);
        l.add(COL_BUCKET_ID);
        l.add(COL_BUCKET_NAME);
        l.add(MediaStore.MediaColumns.DISPLAY_NAME);
        l.add(MediaStore.MediaColumns.DATE_ADDED);
        l.add(MediaStore.MediaColumns.SIZE);
        l.add(MediaStore.MediaColumns.WIDTH);
        l.add(MediaStore.MediaColumns.HEIGHT);
        l.add(MediaStore.MediaColumns.MIME_TYPE);
        if (q) {
            l.add(MediaStore.MediaColumns.RELATIVE_PATH);
        } else {
            l.add("_data");
        }
        if (video) {
            l.add(COL_DURATION);
        }
        return l.toArray(new String[0]);
    }

    /**
     * 扫一个 collection(图片 or 视频),只读元数据、不碰像素。
     *
     * @param trashMode true 时只查系统回收站里的条目
     * @param map       非 null 时顺便按 bucket 分组(相册列表用)
     */
    private boolean scan(final Uri base, final boolean video, final boolean trashMode,
                         final ArrayList<ImageItem> out, final LinkedHashMap<Long, Album> map) {
        if (!video && trashMode && !trashSupported()) {
            return true;
        }
        Cursor c = null;
        try {
            ContentResolver cr = app.getContentResolver();
            boolean q = android.os.Build.VERSION.SDK_INT >= 29;
            String[] proj = projection(video, q);
            if (trashMode) {
                android.os.Bundle args = new android.os.Bundle();
                args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY);
                c = cr.query(base, proj, args, null);
            } else {
                c = cr.query(base, proj, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC");
            }
            if (c == null) {
                return true;
            }
            final int iId = c.getColumnIndex(MediaStore.MediaColumns._ID);
            final int iBk = c.getColumnIndex(COL_BUCKET_ID);
            final int iBkN = c.getColumnIndex(COL_BUCKET_NAME);
            final int iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            final int iDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED);
            final int iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            final int iW = c.getColumnIndex(MediaStore.MediaColumns.WIDTH);
            final int iH = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT);
            final int iMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE);
            final int iRel = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            final int iData = c.getColumnIndex("_data");
            final int iDur = c.getColumnIndex(COL_DURATION);
            out.ensureCapacity(out.size() + Math.max(c.getCount(), 0));

            while (c.moveToNext()) {
                ImageItem it = new ImageItem();
                it.id = iId >= 0 ? c.getLong(iId) : 0L;
                it.isVideo = video;
                it.bucketId = iBk >= 0 ? c.getLong(iBk) : 0L;
                it.bucketName = iBkN >= 0 && !c.isNull(iBkN) ? c.getString(iBkN) : "";
                it.name = iName >= 0 && !c.isNull(iName) ? c.getString(iName) : "";
                it.dateAdded = iDate >= 0 ? c.getLong(iDate) : 0L;
                it.size = iSize >= 0 ? c.getLong(iSize) : 0L;
                it.width = iW >= 0 ? c.getInt(iW) : 0;
                it.height = iH >= 0 ? c.getInt(iH) : 0;
                it.mime = iMime >= 0 && !c.isNull(iMime) ? c.getString(iMime) : "";
                it.durationMs = iDur >= 0 && !c.isNull(iDur) ? c.getLong(iDur) : 0L;
                it.contentUri = ContentUris.withAppendedId(base, it.id);
                if (iRel >= 0 && !c.isNull(iRel)) {
                    it.relativePath = c.getString(iRel);
                } else if (iData >= 0 && !c.isNull(iData)) {
                    String d = c.getString(iData);
                    int slash = d.lastIndexOf('/');
                    if (slash > 0) {
                        it.relativePath = d.substring(0, slash);
                    }
                }
                out.add(it);

                if (map != null) {
                    Album a = map.get(it.bucketId);
                    if (a == null) {
                        a = new Album();
                        a.id = it.bucketId;
                        a.name = it.bucketName.isEmpty() ? "未命名相册" : it.bucketName;
                        map.put(it.bucketId, a);
                    }
                    a.images.add(it);
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- 回收站

    private final ArrayList<Listener> pendingTrash = new ArrayList<Listener>();
    private volatile boolean trashLoading = false;

    /** 重新查询回收站(Android 11+ 才有系统级的 trash 标记,图片和视频都查) */
    public void loadTrash(final Listener l) {
        if (l != null) {
            synchronized (pendingTrash) {
                pendingTrash.add(l);
            }
        }
        boolean start;
        synchronized (this) {
            start = !trashLoading;
            if (start) {
                trashLoading = true;
            }
        }
        if (!start) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<ImageItem> found = new ArrayList<ImageItem>();
                try {
                    if (trashSupported()) {
                        scan(IMAGES, false, true, found, null);
                        scan(VIDEOS, true, true, found, null);
                        Sorter.sortImages(found, Prefs.sortInAlbum(app));
                    }
                } catch (Throwable ignored) {
                    // 任何异常都不能让 trashLoading 卡住,否则回收站再也刷不出来
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        trashed.clear();
                        trashed.addAll(found);
                        synchronized (ImageStore.this) {
                            trashLoading = false;
                        }
                        ArrayList<Listener> copy;
                        synchronized (pendingTrash) {
                            copy = new ArrayList<Listener>(pendingTrash);
                            pendingTrash.clear();
                        }
                        for (int i = 0; i < copy.size(); i++) {
                            try {
                                copy.get(i).onStoreReady(true);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
            }
        }, "serendipity-trash").start();
    }

    public boolean trashSupported() {
        return android.os.Build.VERSION.SDK_INT >= 30;
    }

    // ---------------------------------------------------------------- 建立索引

    private void build() {
        final ArrayList<ImageItem> newAll = new ArrayList<ImageItem>();
        final LinkedHashMap<Long, Album> map = new LinkedHashMap<Long, Album>();
        // 图片
        boolean ok = scan(IMAGES, false, false, newAll, map);
        // 视频(可在菜单里关掉)—— 图片和视频合并进同一个相册,按时间排在一起。
        // 注意:视频查询失败不能把整次重建判为失败,否则新拍/新编辑的照片会永远刷不出来
        if (Prefs.showVideos(app) && Perm.canReadVideo(app)) {
            scan(VIDEOS, true, false, newAll, map);
        }

        // 隐藏相册:不再出现在列表里,其照片也不计入"全部照片"
        final ArrayList<Album> newAlbums = new ArrayList<Album>();
        final ArrayList<Album> newHiddenAlbums = new ArrayList<Album>();
        final HashSet<Long> hiddenIds = new HashSet<Long>();
        Set<String> hiddenKeys = Prefs.hiddenBuckets(app);
        for (Album a : map.values()) {
            if (hiddenKeys.contains(String.valueOf(a.id))) {
                newHiddenAlbums.add(a);
                hiddenIds.add(a.id);
            } else {
                newAlbums.add(a);
            }
        }
        if (!hiddenIds.isEmpty()) {
            ArrayList<ImageItem> visible = new ArrayList<ImageItem>(newAll.size());
            for (int i = 0; i < newAll.size(); i++) {
                if (!hiddenIds.contains(newAll.get(i).bucketId)) {
                    visible.add(newAll.get(i));
                }
            }
            newAll.clear();
            newAll.addAll(visible);
        }

        // 相册内的排序(默认值,单个相册可以在相册页里单独改)
        final int inAlbum = Prefs.sortInAlbum(app);
        Sorter.sortImages(newAll, inAlbum);
        for (int i = 0; i < newAlbums.size(); i++) {
            Sorter.sortImages(newAlbums.get(i).images, inAlbum);
        }
        for (int i = 0; i < newHiddenAlbums.size(); i++) {
            Sorter.sortImages(newHiddenAlbums.get(i).images, inAlbum);
        }
        // 相册列表的顺序 = 用户在「整理模式」里拖出来的顺序;
        // 从来没整理过就按日期排,整理过之后新相册自动排到末尾
        String order = Prefs.albumOrder(app);
        if (order == null || order.isEmpty()) {
            Sorter.sortAlbums(newAlbums, Sorter.DATE_DESC);
            Sorter.sortAlbums(newHiddenAlbums, Sorter.DATE_DESC);
        } else {
            Sorter.sortAlbumsCustom(newAlbums, order);
            Sorter.sortAlbumsCustom(newHiddenAlbums, order);
        }

        // 自定义封面:把用户选的那张挂到相册上(找不到就自动回到第一张)
        applyCustomCovers(newAlbums);
        applyCustomCovers(newHiddenAlbums);

        final boolean okFinal = ok;

        // 只有切换在结果真正可用时才替换,避免界面拿到半成品
        main.post(new Runnable() {
            @Override
            public void run() {
                if (okFinal || !loaded) {
                    all.clear();
                    all.addAll(newAll);
                    albums.clear();
                    albums.addAll(newAlbums);
                    hiddenAlbums.clear();
                    hiddenAlbums.addAll(newHiddenAlbums);
                    loaded = true;
                    dirty = false;
                }
                synchronized (ImageStore.this) {
                    loading = false;
                }
                ArrayList<Listener> copy;
                synchronized (pending) {
                    copy = new ArrayList<Listener>(pending);
                    pending.clear();
                }
                for (int i = 0; i < copy.size(); i++) {
                    copy.get(i).onStoreReady(okFinal);
                }
            }
        });
    }

    private void applyCustomCovers(ArrayList<Album> list) {
        for (int i = 0; i < list.size(); i++) {
            Album a = list.get(i);
            String want = Prefs.coverKey(app, a.id);
            a.customCover = null;
            if (want == null) {
                continue;
            }
            for (int j = 0; j < a.images.size(); j++) {
                if (want.equals(a.images.get(j).key())) {
                    a.customCover = a.images.get(j);
                    break;
                }
            }
        }
    }

    /** 索引里某张图的位置(用于从网格跳到查看器) */
    public int indexOf(ArrayList<ImageItem> list, long id) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).id == id) {
                return i;
            }
        }
        return 0;
    }

    public static Uri uriOf(long id) {
        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
    }

    public static String formatCount(int n) {
        return n + " 项";
    }

    /** 视频时长:mm:ss(超过一小时 h:mm:ss) */
    public static String formatDuration(long ms) {
        if (ms <= 0) {
            return "";
        }
        long total = ms / 1000L;
        long h = total / 3600L, m = (total % 3600L) / 60L, sec = total % 60L;
        if (h > 0) {
            return String.format(java.util.Locale.CHINA, "%d:%02d:%02d", h, m, sec);
        }
        return String.format(java.util.Locale.CHINA, "%d:%02d", m, sec);
    }

    public static String formatDate(long seconds) {
        try {
            java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat("yyyy年M月d日 HH:mm", java.util.Locale.CHINA);
            return f.format(new java.util.Date(seconds * 1000L));
        } catch (Throwable t) {
            return "";
        }
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.CHINA, "%.0f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(java.util.Locale.CHINA, "%.1f MB", mb);
        }
        return String.format(java.util.Locale.CHINA, "%.2f GB", mb / 1024.0);
    }
}

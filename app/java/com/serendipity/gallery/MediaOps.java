package com.serendipity.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 删除 / 移动 / 另存。
 *
 * 全部走系统的"征求同意"通道,不申请 MANAGE_EXTERNAL_STORAGE 那种全盘权限:
 *  - Android 11+ 删除、修改用 MediaStore.createDeleteRequest / createWriteRequest,系统弹一个确认框
 *  - Android 10 用 RecoverableSecurityException 上交系统处理
 *  - Android 9 及以下才需要 WRITE_EXTERNAL_STORAGE(仅对这些系统声明)
 */
public final class MediaOps {

    public static final int REQ_DELETE = 2001;
    public static final int REQ_WRITE = 2002;
    public static final int REQ_TREE = 2003;
    public static final int REQ_WRITE_PERM = 2004;
    public static final int REQ_TRASH = 2006;
    /** 改名 / 改拍摄时间用的写入授权 */
    public static final int REQ_WRITE_META = 2010;
    public static final int REQ_RESTORE = 2007;

    public interface Done {
        void done(int success, int failed);
    }

    private MediaOps() {
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static ArrayList<Uri> uris(List<ImageItem> items) {
        ArrayList<Uri> out = new ArrayList<Uri>(items.size());
        for (int i = 0; i < items.size(); i++) {
            out.add(items.get(i).uri());
        }
        return out;
    }

    // ------------------------------------------------------------------ 删除

    /**
     * @return true 表示已经在走系统确认流程(结果会回到 onActivityResult)
     */
    public static boolean delete(Activity a, ArrayList<ImageItem> items, Done cb) {
        if (items.isEmpty()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                PendingIntent pi = MediaStore.createDeleteRequest(a.getContentResolver(), uris(items));
                a.startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
                return true;
            } catch (Throwable t) {
                toast(a, "调起系统删除确认失败");
                return false;
            }
        }
        if (Build.VERSION.SDK_INT == 29) {
            try {
                int ok = deleteQuietly(a, items);
                if (cb != null) {
                    cb.done(ok, items.size() - ok);
                }
                return false;
            } catch (RecoverableSecurityException rse) {
                try {
                    a.startIntentSenderForResult(rse.getUserAction().getActionIntent().getIntentSender(),
                            REQ_DELETE, null, 0, 0, 0);
                    return true;
                } catch (Throwable t) {
                    toast(a, "没有权限删除这张图片");
                    return false;
                }
            } catch (Throwable t) {
                toast(a, "删除失败");
                return false;
            }
        }
        // Android 9 及以下:直接删(需要写权限)
        if (a.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE_PERM);
            return true;
        }
        int ok = deleteQuietly(a, items);
        if (cb != null) {
            cb.done(ok, items.size() - ok);
        }
        return false;
    }

    public static int deleteQuietly(Activity a, ArrayList<ImageItem> items) {
        ContentResolver cr = a.getContentResolver();
        int ok = 0;
        for (int i = 0; i < items.size(); i++) {
            try {
                if (cr.delete(items.get(i).uri(), null, null) > 0) {
                    ok++;
                }
            } catch (RecoverableSecurityException rse) {
                throw rse;   // Android 10:交给系统弹确认框
            } catch (Throwable ignored) {
            }
        }
        return ok;
    }

    // ------------------------------------------------------------------ 回收站

    /**
     * 移到系统回收站(Android 11+)。
     * 和 Fossify 的"复制到 .recyclebin"完全不同:这里只是给文件打个 trash 标记,
     * 不复制、不搬运任何字节,所以删 200 张和删 1 张一样快,而且可以随时恢复。
     */
    public static boolean trash(Activity a, ArrayList<ImageItem> items) {
        if (items.isEmpty() || Build.VERSION.SDK_INT < 30) {
            return false;
        }
        try {
            PendingIntent pi = MediaStore.createTrashRequest(a.getContentResolver(), uris(items), true);
            a.startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
            return true;
        } catch (Throwable t) {
            toast(a, "调起系统回收站失败");
            return false;
        }
    }

    /** 恢复:先要一次写入授权,再把 IS_TRASHED 置回 0 */
    public static boolean requestRestore(Activity a, ArrayList<ImageItem> items) {
        if (items.isEmpty() || Build.VERSION.SDK_INT < 30) {
            return false;
        }
        try {
            PendingIntent pi = MediaStore.createWriteRequest(a.getContentResolver(), uris(items));
            a.startIntentSenderForResult(pi.getIntentSender(), REQ_RESTORE, null, 0, 0, 0);
            return true;
        } catch (Throwable t) {
            toast(a, "申请恢复权限失败");
            return false;
        }
    }

    public static void restoreAsync(final Activity a, final ArrayList<ImageItem> items, final Done cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_TRASHED, 0);
                int ok = 0;
                for (int i = 0; i < items.size(); i++) {
                    try {
                        if (a.getContentResolver().update(items.get(i).uri(), v, null, null) > 0) {
                            ok++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                final int success = ok;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.done(success, items.size() - success);
                        }
                    }
                });
            }
        }, "serendipity-restore").start();
    }

    // ------------------------------------------------------------------ 移动

    /** 弹系统文件夹选择器 */
    public static void pickFolder(Activity a) {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            a.startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) {
            toast(a, "这台设备不支持选择文件夹");
        }
    }

    /** 把 SAF 树 URI 转成 MediaStore 的 RELATIVE_PATH;不支持时返回 null */
    public static String relativePathOfTree(Uri treeUri) {
        try {
            String docId = android.provider.DocumentsContract.getTreeDocumentId(treeUri);
            int colon = docId.indexOf(':');
            if (colon < 0) {
                return null;
            }
            String volume = docId.substring(0, colon);
            String path = docId.substring(colon + 1);
            if (!"primary".equalsIgnoreCase(volume)) {
                return null; // 目前只支持内部存储
            }
            if (!path.endsWith("/")) {
                path = path + "/";
            }
            return path;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 申请写入权限(移动需要在源文件上做删除,Android 11+ 一次授权即可) */
    public static boolean requestWrite(Activity a, ArrayList<ImageItem> items) {
        if (Build.VERSION.SDK_INT < 30) {
            toast(a, "移动功能需要 Android 11 及以上");
            return false;
        }
        try {
            PendingIntent pi = MediaStore.createWriteRequest(a.getContentResolver(), uris(items));
            a.startIntentSenderForResult(pi.getIntentSender(), REQ_WRITE, null, 0, 0, 0);
            return true;
        } catch (Throwable t) {
            toast(a, "申请写入权限失败");
            return false;
        }
    }

    /** 后台线程执行真正的"复制到目标相册 + 删除原文件" */
    public static void moveAsync(final Activity a, final ArrayList<ImageItem> items,
                                 final String relPath, final Done cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                for (int i = 0; i < items.size(); i++) {
                    try {
                        if (moveOne(a, items.get(i), relPath)) {
                            ok++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                final int success = ok;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.done(success, items.size() - success);
                        }
                    }
                });
            }
        }, "serendipity-move").start();
    }

    private static boolean moveOne(Activity a, ImageItem it, String relPath) throws Exception {
        ContentResolver cr = a.getContentResolver();
        if (it.relativePath != null && it.relativePath.equals(relPath)) {
            return false; // 已经在目标相册里
        }
        String name = it.name == null || it.name.isEmpty() ? ("IMG_" + it.id + ".jpg") : it.name;
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, it.mime == null || it.mime.isEmpty()
                ? (it.isVideo ? "video/mp4" : "image/jpeg") : it.mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);

        // 视频要插到视频表,图片插到图片表,否则媒体库会认不出来
        Uri collection = it.isVideo
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri dest = cr.insert(collection, v);
        if (dest == null) {
            return false;
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = cr.openInputStream(it.uri());
            out = cr.openOutputStream(dest);
            if (in == null || out == null) {
                throw new Exception("stream");
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(dest, done, null, null);

        try {
            cr.delete(it.uri(), null, null);
        } catch (Throwable t) {
            // 删不掉原文件就把新文件也撤掉,避免出现重复
            try {
                cr.delete(dest, null, null);
            } catch (Throwable ignored) {
            }
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 另存

    /** 把处理后的位图保存成一个新文件(不覆盖原图) */
    public static void saveCopy(final Activity a, final Bitmap bmp, final ImageItem src,
                                final String suffix, final Done cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = saveCopySync(a, bmp, src, suffix);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.done(ok ? 1 : 0, ok ? 0 : 1);
                        }
                    }
                });
            }
        }, "serendipity-save").start();
    }

    public static boolean saveCopySync(Activity a, Bitmap bmp, ImageItem src, String suffix) {
        String base = src.name == null ? "image" : src.name;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String name = base + suffix + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = a.getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                String rel = src.relativePath;
                if (rel == null || rel.isEmpty()) {
                    rel = "Pictures/QingTu/";
                }
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri dest = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (dest == null) {
                    return false;
                }
                OutputStream out = cr.openOutputStream(dest);
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out);
                closeQuietly(out);
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(dest, done, null, null);
                return true;
            }
            // Android 9 及以下:直接写文件再通知媒体库
            String dir = src.relativePath;
            if (dir == null || dir.isEmpty()) {
                dir = android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_PICTURES).getAbsolutePath() + "/QingTu";
            }
            File d = new File(dir);
            if (!d.exists() && !d.mkdirs()) {
                return false;
            }
            File f = new File(d, name);
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            fos.flush();
            fos.close();
            MediaScannerConnection.scanFile(a, new String[]{f.getAbsolutePath()}, null, null);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 杂项

    public static void toast(Activity a, String s) {
        try {
            Toast.makeText(a, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    public static void toastMain(final Activity a, final String s) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                toast(a, s);
            }
        });
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 复制:默认在同一个目录里新建一份,名字加「副本」后缀(Android 10+) */
    public static void copyAsync(final Activity a, final List<ImageItem> items, final Done cb) {
        copyAsync(a, items, null, cb);
    }

    /** 复制到指定相册;relPath 为 null 表示复制到原相册 */
    public static void copyAsync(final Activity a, final List<ImageItem> items,
                                 final String relPath, final Done cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                for (int i = 0; i < items.size(); i++) {
                    try {
                        if (copyOne(a, items.get(i), relPath)) {
                            ok++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                final int success = ok;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.done(success, items.size() - success);
                        }
                    }
                });
            }
        }, "serendipity-copy").start();
    }

    private static boolean copyOne(Activity a, ImageItem it, String relPath) throws Exception {
        ContentResolver r = a.getContentResolver();
        String base = it.name == null ? "QingTu" : it.name;
        int dot = base.lastIndexOf('.');
        String ext = dot > 0 ? base.substring(dot) : "";
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String newName = stem + " (副本)" + ext;

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, newName);
        if (it.mime != null && !it.mime.isEmpty()) {
            cv.put(MediaStore.MediaColumns.MIME_TYPE, it.mime);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            String rel = relPath;
            if (rel == null || rel.isEmpty()) {
                rel = it.relativePath;
            }
            if (rel == null || rel.isEmpty()) {
                rel = it.isVideo ? "Movies/Serendipity" : "Pictures/Serendipity";
            }
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        Uri collection = it.isVideo
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri dst = r.insert(collection, cv);
        if (dst == null) {
            return false;
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = r.openInputStream(it.uri());
            out = r.openOutputStream(dst);
            if (in == null || out == null) {
                r.delete(dst, null, null);
                return false;
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(dst, done, null, null);
        }
        return true;
    }
}

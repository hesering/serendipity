package com.serendipity.gallery;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** 相册读取权限:33+ 用 READ_MEDIA_IMAGES,34+ 兼容"仅选择部分照片" */
public final class Perm {

    public static final int REQ = 1001;
    /** 只补申请视频权限(Android 13 视频是独立权限) */
    public static final int REQ_VIDEO = 1002;

    private Perm() {
    }

    public static boolean has(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (c.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 34
                    && c.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                    == PackageManager.PERMISSION_GRANTED) {
                return true; // 用户只授权了部分照片,也可以正常浏览
            }
            return false;
        }
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 33+ 视频是单独的一项授权;没给就只显示图片 */
    public static boolean canReadVideo(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            return c.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 单独要视频权限。
     * 老用户(从只申请图片权限的版本升上来)只会被授过 READ_MEDIA_IMAGES,
     * 这时再申请 READ_MEDIA_VIDEO 系统会弹一次新的授权框。
     */
    public static void requestVideo(Activity a) {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        a.requestPermissions(new String[]{Manifest.permission.READ_MEDIA_VIDEO}, REQ_VIDEO);
    }

    public static void request(Activity a) {
        if (Build.VERSION.SDK_INT >= 34) {
            a.requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
            }, REQ);
        } else if (Build.VERSION.SDK_INT >= 33) {
            a.requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO
            }, REQ);
        } else {
            a.requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE
            }, REQ);
        }
    }
}

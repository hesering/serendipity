package com.serendipity.gallery;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** 极简偏好存储(目前只有网格列数) */
public final class Prefs {

    private static final String NAME = "serendipity";

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int columns(Context c) {
        return Math.max(1, Math.min(5, sp(c).getInt("columns", 2)));
    }

    public static void setColumns(Context c, int n) {
        sp(c).edit().putInt("columns", Math.max(1, Math.min(5, n))).apply();
    }

    public static int sortMode(Context c) {
        return Sorter.clamp(sp(c).getInt("sort_mode", Sorter.DATE_DESC));
    }

    public static void setSortMode(Context c, int mode) {
        sp(c).edit().putInt("sort_mode", Sorter.clamp(mode)).apply();
    }

    // ------------------------------------------------ 排序:相册列表 vs 相册内

    /** 主界面相册列表的排序方式(原来的"排序方式",名字不变) */
    public static int sortInAlbum(Context c) {
        return Sorter.clamp(sp(c).getInt("sort_in_album", Sorter.DATE_DESC));
    }

    /** 设置"相册内"的默认排序 —— 一次套用到所有相册 */
    public static void setSortInAlbum(Context c, int mode) {
        sp(c).edit().putInt("sort_in_album", Sorter.clamp(mode)).apply();
    }

    /** 某个相册单独设的排序;-1 = 跟随默认 */
    public static int sortInAlbumFor(Context c, long albumId) {
        return sp(c).getInt("sort_album_" + albumId, -1);
    }

    public static void setSortInAlbumFor(Context c, long albumId, int mode) {
        if (mode < 0) {
            sp(c).edit().remove("sort_album_" + albumId).apply();
        } else {
            sp(c).edit().putInt("sort_album_" + albumId, Sorter.clamp(mode)).apply();
        }
    }

    /** 把"单独设过的相册"全部清掉(统一批量套用默认排序时用) */
    public static void clearAlbumSorts(Context c) {
        try {
            SharedPreferences.Editor e = sp(c).edit();
            for (String k : sp(c).getAll().keySet()) {
                if (k.startsWith("sort_album_")) {
                    e.remove(k);
                }
            }
            e.apply();
        } catch (Throwable ignored) {
        }
    }

    /** 被隐藏的相册(bucketId 字符串集合) */
    public static Set<String> hiddenBuckets(Context c) {
        try {
            Set<String> s = sp(c).getStringSet("hidden_buckets", null);
            return s == null ? new HashSet<String>() : new HashSet<String>(s);
        } catch (Throwable t) {
            return new HashSet<String>();
        }
    }

    public static boolean isHidden(Context c, long bucketId) {
        return hiddenBuckets(c).contains(String.valueOf(bucketId));
    }

    public static void setHidden(Context c, long bucketId, boolean hidden) {
        Set<String> s = hiddenBuckets(c);
        if (hidden) {
            s.add(String.valueOf(bucketId));
        } else {
            s.remove(String.valueOf(bucketId));
        }
        sp(c).edit().putStringSet("hidden_buckets", s).apply();
    }

    /** 默认:外滑 = 每行张数 +1(缩略图变小)。true 则反过来。 */
    public static boolean pinchInvert(Context c) {
        return sp(c).getBoolean("pinch_invert", false);
    }

    public static void setPinchInvert(Context c, boolean b) {
        sp(c).edit().putBoolean("pinch_invert", b).apply();
    }

    /** 自定义相册顺序:bucketId 用逗号连起来 */
    public static String albumOrder(Context c) {
        return sp(c).getString("album_order", "");
    }

    public static void setAlbumOrder(Context c, String csv) {
        sp(c).edit().putString("album_order", csv == null ? "" : csv).apply();
    }

    /** 某个相册的自定义封面(存的是条目 key,如 i123 / v45) */
    public static String coverKey(Context c, long bucketId) {
        return sp(c).getString("cover_" + bucketId, null);
    }

    public static void setCoverKey(Context c, long bucketId, String key) {
        if (key == null) {
            sp(c).edit().remove("cover_" + bucketId).apply();
        } else {
            sp(c).edit().putString("cover_" + bucketId, key).apply();
        }
    }

    /** 是否在相册里同时显示视频(默认开) */
    public static boolean showVideos(Context c) {
        return sp(c).getBoolean("show_videos", true);
    }

    public static void setShowVideos(Context c, boolean b) {
        sp(c).edit().putBoolean("show_videos", b).apply();
    }

    public static int albumColumns(Context c) {
        return Math.max(1, Math.min(3, sp(c).getInt("album_columns", 2)));
    }

    public static void setAlbumColumns(Context c, int n) {
        sp(c).edit().putInt("album_columns", Math.max(1, Math.min(3, n))).apply();
    }

    // ------------------------------------------------------------------ Like

    private static final String K_LIKE = "liked_keys";

    public static boolean isLiked(Context c, String key) {
        return sp(c).getStringSet(K_LIKE, new java.util.HashSet<String>()).contains(key);
    }

    public static void setLiked(Context c, String key, boolean liked) {
        // getStringSet 返回的集合不能直接改,必须拷一份
        java.util.Set<String> set = new java.util.HashSet<>(
                sp(c).getStringSet(K_LIKE, new java.util.HashSet<String>()));
        if (liked) {
            set.add(key);
        } else {
            set.remove(key);
        }
        sp(c).edit().putStringSet(K_LIKE, set).apply();
    }

    public static java.util.Set<String> likedKeys(Context c) {
        return new java.util.HashSet<>(
                sp(c).getStringSet(K_LIKE, new java.util.HashSet<String>()));
    }
}

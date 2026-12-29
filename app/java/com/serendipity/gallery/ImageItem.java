package com.serendipity.gallery;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

/** 一条媒体条目(图片或视频)的元数据(只保存索引信息,不持有 Bitmap) */
public class ImageItem {
    public long id;
    public long bucketId;
    public String name = "";
    public String bucketName = "";
    public long dateAdded;
    public long size;
    public int width;
    public int height;
    public String mime = "";
    public String relativePath = "";

    /** 视频时长(毫秒),仅视频有效 */
    public long durationMs;
    /** 是不是视频 */
    public boolean isVideo;
    /**
     * 完整的 content:// 地址。
     * 图片和视频在 MediaStore 里是两个不同的 collection,所以不能再用 id 拼,
     * 这里直接记住索引时拿到的那个 Uri。
     */
    public Uri contentUri;

    public Uri uri() {
        if (contentUri != null) {
            return contentUri;
        }
        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
    }

    /** 用来做列表 diff / 缓存的唯一键(图片和视频的 id 会重复) */
    public String key() {
        return (isVideo ? "v" : "i") + id;
    }
}

package com.serendipity.gallery;

import java.util.ArrayList;

/** 一个相册(文件夹) */
public class Album {
    public long id;
    public String name = "";
    public final ArrayList<ImageItem> images = new ArrayList<>();
    /** 用户指定的封面;null 表示用第一张 */
    public ImageItem customCover;

    public ImageItem cover() {
        if (customCover != null) {
            return customCover;
        }
        return images.isEmpty() ? null : images.get(0);
    }
}

package com.serendipity.gallery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

/** 排序模式与比较器 */
public final class Sorter {

    public static final int DATE_DESC = 0;
    public static final int DATE_ASC = 1;
    public static final int NAME_ASC = 2;
    public static final int NAME_DESC = 3;
    public static final int SIZE_DESC = 4;
    public static final int SIZE_ASC = 5;
    /** 相册专用:自己拖动定的顺序(照片仍然按日期/名称/大小排) */
    public static final int CUSTOM = 6;

    public static final String[] LABELS = {
            "日期 · 新→旧", "日期 · 旧→新", "名称 · A→Z", "名称 · Z→A", "大小 · 大→小", "大小 · 小→大"
    };
    /** 相册页用的排序选项(多一个"自定义") */
    public static final String[] ALBUM_LABELS = {
            "日期 · 新→旧", "日期 · 旧→新", "名称 · A→Z", "名称 · Z→A", "大小 · 大→小", "大小 · 小→大",
            "自定义顺序(长按拖动)"
    };

    private Sorter() {
    }

    public static int clamp(int mode) {
        return mode < 0 || mode > CUSTOM ? DATE_DESC : mode;
    }

    public static Comparator<ImageItem> imageComparator(final int mode) {
        return new Comparator<ImageItem>() {
            @Override
            public int compare(ImageItem a, ImageItem b) {
                switch (mode) {
                    case DATE_ASC:
                        return Long.compare(a.dateAdded, b.dateAdded);
                    case NAME_ASC:
                        return a.name.compareToIgnoreCase(b.name);
                    case NAME_DESC:
                        return b.name.compareToIgnoreCase(a.name);
                    case SIZE_DESC:
                        return Long.compare(b.size, a.size);
                    case SIZE_ASC:
                        return Long.compare(a.size, b.size);
                    case DATE_DESC:
                    default:
                        return Long.compare(b.dateAdded, a.dateAdded);
                }
            }
        };
    }

    public static void sortImages(ArrayList<ImageItem> list, int mode) {
        try {
            Collections.sort(list, imageComparator(clamp(mode)));
        } catch (Throwable ignored) {
        }
    }

    /** 按用户拖出来的顺序排列;不在 order 里的(新相册)排到最后 */
    public static void sortAlbumsCustom(ArrayList<Album> albums, String orderCsv) {
        try {
            final java.util.HashMap<Long, Integer> rank = new java.util.HashMap<Long, Integer>();
            if (orderCsv != null && !orderCsv.isEmpty()) {
                String[] parts = orderCsv.split(",");
                for (int i = 0; i < parts.length; i++) {
                    try {
                        rank.put(Long.parseLong(parts[i].trim()), i);
                    } catch (Throwable ignored) {
                    }
                }
            }
            Collections.sort(albums, new Comparator<Album>() {
                @Override
                public int compare(Album a, Album b) {
                    Integer ra = rank.get(a.id), rb = rank.get(b.id);
                    int va = ra == null ? Integer.MAX_VALUE : ra;
                    int vb = rb == null ? Integer.MAX_VALUE : rb;
                    if (va != vb) {
                        return va < vb ? -1 : 1;
                    }
                    return 0;   // 都还没定顺序:保持原顺序
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 把当前相册顺序导出成 "id,id,id" */
    public static String orderCsv(ArrayList<Album> albums) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < albums.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(albums.get(i).id);
        }
        return sb.toString();
    }

    public static void sortAlbums(ArrayList<Album> albums, int mode) {
        try {
            if (mode == NAME_ASC || mode == NAME_DESC) {
                Collections.sort(albums, new Comparator<Album>() {
                    @Override
                    public int compare(Album a, Album b) {
                        return a.name.compareToIgnoreCase(b.name);
                    }
                });
                if (mode == NAME_DESC) {
                    Collections.reverse(albums);
                }
            } else {
                final boolean asc = mode == DATE_ASC;
                Collections.sort(albums, new Comparator<Album>() {
                    @Override
                    public int compare(Album a, Album b) {
                        ImageItem ca = a.cover(), cb = b.cover();
                        long da = ca == null ? 0 : ca.dateAdded;
                        long db = cb == null ? 0 : cb.dateAdded;
                        return asc ? Long.compare(da, db) : Long.compare(db, da);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }
}

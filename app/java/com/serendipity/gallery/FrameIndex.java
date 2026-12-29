package com.serendipity.gallery;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

/**
 * 视频帧索引:把"毫秒世界"换成"帧世界"。
 *
 * MediaPlayer 只认毫秒(seekTo(msec)),所以界面上的"±1 帧"以前只能拿 1000/fps 估一个步长 ——
 * 碰到可变帧率(VFR,手机录屏、部分相机都是)或者没有帧率元数据的文件就不准了。
 *
 * 这里换成数据层的做法:用 MediaExtractor 把视频轨**走一遍**(只 advance,不解码),
 * 记下每一帧真实的 PTS(µs)和它是不是关键帧。有了这张表:
 *   - "±1 帧" 就是表里前后一项,绝对精确,VFR 也正确
 *   - 能显示"第 N 帧 / 共 M 帧",而不是一个猜出来的毫秒数
 *   - 切 A-B 片段时知道 A 之前最近的关键帧在哪(视频只能从关键帧开始切)
 *
 * 成本:1 小时 30fps ≈ 10.8 万帧,内存约 0.9MB,遍历几十到几百毫秒。放后台线程做。
 */
public final class FrameIndex {

    /** 每一帧的显示时间,单位微秒 */
    public final long[] pts;
    /** 对应帧是否关键帧(I 帧) */
    public final boolean[] sync;
    public final int count;

    private FrameIndex(long[] p, boolean[] s, int n) {
        pts = p;
        sync = s;
        count = n;
    }

    public static FrameIndex build(Context c, Uri uri) {
        MediaExtractor ex = new MediaExtractor();
        long[] pts = new long[2048];
        boolean[] sync = new boolean[2048];
        int n = 0;
        try {
            ex.setDataSource(c, uri, null);
            int vi = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    vi = i;
                    break;
                }
            }
            if (vi < 0) {
                return null;
            }
            ex.selectTrack(vi);
            ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            while (true) {
                long t = ex.getSampleTime();
                if (t < 0) {
                    break;
                }
                if (n == pts.length) {
                    int cap = Math.min(pts.length * 2, 4_000_000);
                    long[] p2 = new long[cap];
                    boolean[] s2 = new boolean[cap];
                    System.arraycopy(pts, 0, p2, 0, n);
                    System.arraycopy(sync, 0, s2, 0, n);
                    pts = p2;
                    sync = s2;
                    if (n >= cap) {
                        break;   // 帧数超上限(约 4 万秒的素材),不再往上加
                    }
                }
                pts[n] = t;
                sync[n] = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                n++;
                if (!ex.advance()) {
                    break;
                }
            }
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
        if (n <= 0) {
            return null;
        }
        return new FrameIndex(pts, sync, n);
    }

    public long ptsUs(int i) {
        if (i < 0) {
            i = 0;
        }
        if (i >= count) {
            i = count - 1;
        }
        return pts[i];
    }

    public long ms(int i) {
        return ptsUs(i) / 1000L;
    }

    /** 离 us 最近的那一帧(二分) */
    public int nearest(long us) {
        if (count == 0) {
            return 0;
        }
        int lo = 0, hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (pts[mid] < us) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        // lo 是第一个 >= us 的帧,和前一个比谁更近
        if (lo > 0 && Math.abs(pts[lo - 1] - us) <= Math.abs(pts[lo] - us)) {
            return lo - 1;
        }
        return lo;
    }

    /** i 这一帧之前(含)最近的关键帧 */
    public int syncAtOrBefore(int i) {
        for (int k = Math.min(i, count - 1); k >= 0; k--) {
            if (sync[k]) {
                return k;
            }
        }
        return 0;
    }

    /** 是否是第一个关键帧之后的第一帧(切片段要能当起点) */
    public boolean isSync(int i) {
        return i >= 0 && i < count && sync[i];
    }

    /** 平均帧率(按首尾两帧算) */
    public float avgFps() {
        if (count < 2) {
            return 30f;
        }
        long span = pts[count - 1] - pts[0];
        if (span <= 0) {
            return 30f;
        }
        return (count - 1) * 1_000_000f / span;
    }
}

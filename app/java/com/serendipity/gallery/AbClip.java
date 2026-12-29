package com.serendipity.gallery;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * 把 A-B 这一段**真正切成一个 mp4 文件**(不重新编码,只搬样本)。
 *
 * 为什么必须这么做:
 *   MediaPlayer 的循环只能整段循环,想"只在 A-B 之间循环"以前只能靠轮询位置 + seek 回去,
 *   那样每次循环都会:停顿 100~400ms、黑一帧、声音断一下 —— 练舞/看动作时最难受的就是这个。
 *
 *   切成独立片段之后,对这个小文件 setLooping(true),循环是由解码器内部完成的,
 *   **没有 seek,没有停顿,音频不断**。
 *
 * 代价与限制:
 *   - 第一次(每次改了 A/B)要花 0.5~2 秒生成,纯 IO 拷贝,画质零损失
 *   - 视频轨只能从**关键帧**开始切,所以片段的真实起点可能比 A 早(最多一个 GOP,通常 1 秒内);
 *     这个偏移由 VframeIndex.syncAtOrBefore() 算出来,界面会如实告诉你
 *   - 音频可以精确切
 */
public final class AbClip {

    /** 片段缓存目录(系统清缓存会一起清掉,无所谓) */
    public static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "ab");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 清掉之前生成的片段,只留一个 */
    public static void clearCache(Context c) {
        File[] fs = cacheDir(c).listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * @param startUs 想要的起点(µs)
     * @param endUs   想要的终点(µs)
     * @param name    文件名(不含扩展名)
     * @return 生成的片段路径;失败返回 null
     */
    public static String create(Context c, Uri uri, long startUs, long endUs, String name) {
        if (endUs <= startUs) {
            return null;
        }
        clearCache(c);
        File out = new File(cacheDir(c), name + ".mp4");
        return write(c, uri, startUs, endUs, out, null) ? out.getAbsolutePath() : null;
    }

    /**
     * 同 {@link #create} ,但写到指定文件 —— 视频剪辑导出用这个。
     *
     * @param actualStartUs 可选:回填"实际起点"(对齐到关键帧之后的那个时间点),单位 µs
     * @return 是否成功
     */
    public static boolean write(Context c, Uri uri, long startUs, long endUs, File out,
                                long[] actualStartUs) {
        if (out == null || endUs <= startUs) {
            return false;
        }
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean started = false;
        try {
            ex.setDataSource(c, uri, null);

            int vTrack = -1, aTrack = -1;
            MediaFormat vFormat = null, aFormat = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) {
                    continue;
                }
                if (mime.startsWith("video/") && vTrack < 0) {
                    vTrack = i;
                    vFormat = f;
                } else if (mime.startsWith("audio/") && aTrack < 0) {
                    aTrack = i;
                    aFormat = f;
                }
            }
            if (vTrack < 0 || vFormat == null) {
                return false;
            }

            mux = new MediaMuxer(out.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            // 旋转信息必须带过去,不然切出来的片段方向会不对
            try {
                if (vFormat.containsKey("rotation-degrees")) {
                    mux.setOrientationHint(vFormat.getInteger("rotation-degrees"));
                }
            } catch (Throwable ignored) {
            }

            int vOut = mux.addTrack(vFormat);
            int aOut = -1;
            if (aTrack >= 0 && aFormat != null) {
                try {
                    aOut = mux.addTrack(aFormat);
                } catch (Throwable ignored) {
                    aOut = -1;
                }
            }
            mux.start();
            started = true;

            ex.selectTrack(vTrack);
            if (aTrack >= 0 && aOut >= 0) {
                ex.selectTrack(aTrack);
            }
            // 视频从这个时间点之前最近的关键帧开始
            ex.seekTo(Math.max(0, startUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            ByteBuffer buf = ByteBuffer.allocateDirect(1 << 20);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long baseUs = -1;      // 第一个写出去的视频样本的时间,作为片段的 0 点
            long wrote = 0;

            while (true) {
                int track = ex.getSampleTrackIndex();
                if (track < 0) {
                    break;
                }
                long t = ex.getSampleTime();
                if (t < 0 || t > endUs) {
                    break;
                }
                int need = -1;
                if (Build.VERSION.SDK_INT >= 28) {
                    long n = ex.getSampleSize();
                    need = (int) Math.min(Integer.MAX_VALUE, n);
                }
                if (need > buf.capacity()) {
                    buf = ByteBuffer.allocateDirect(need + 4096);
                }
                int size = ex.readSampleData(buf, 0);
                if (size < 0) {
                    break;
                }
                int flags = ex.getSampleFlags();

                if (baseUs < 0) {
                    // 起点必须是关键帧,否则这个片段一开头就是花屏
                    if (track == vTrack && (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        baseUs = t;
                    }
                }
                if (baseUs >= 0 && t >= baseUs) {
                    boolean write = false;
                    if (track == vTrack) {
                        info.set(0, size, t - baseUs, flags);
                        mux.writeSampleData(vOut, buf, info);
                        write = true;
                    } else if (aOut >= 0 && track == aTrack) {
                        // 音频每一帧都可随机访问,统一标成关键帧
                        info.set(0, size, t - baseUs, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                        mux.writeSampleData(aOut, buf, info);
                        write = true;
                    }
                    if (write) {
                        wrote++;
                    }
                }
                if (!ex.advance()) {
                    break;
                }
            }

            if (baseUs < 0 || wrote <= 1) {
                return false;
            }
            mux.stop();
            started = false;
            if (actualStartUs != null && actualStartUs.length > 0) {
                actualStartUs[0] = baseUs;
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (started && mux != null) {
                    mux.stop();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (mux != null) {
                    mux.release();
                }
            } catch (Throwable ignored) {
            }
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }
}

package com.serendipity.gallery;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 视频裁剪(要改画面尺寸,只能重新编码)。
 *
 * 管线:
 *   MediaExtractor → MediaCodec 解码 → SurfaceTexture → GL 只画裁剪区 → MediaCodec 编码 → MediaMuxer
 *   音频:样本直接搬,不重新编码
 *
 * 几个关键决定:
 *   - 输出保持原视频的 rotation-degrees,所以 GL 里**不做旋转**,只做"裁一块 + 缩放到输出"。
 *     用户画的裁剪框是"显示坐标",进 GL 之前按 rotation 换算回"原始帧坐标"。
 *   - 输出尺寸 = 裁剪区在原始帧里的像素尺寸(不额外缩放),画质损失最小。
 *   - 编码用 H.264,码率按裁剪面积比例从原码率折算(不拍脑袋给个定值)。
 *   - 时间戳用 EGL_ANDROID_presentation_time 直接喂给编码器,音视频同步照原片。
 */
public final class VideoCrop {

    public interface Cb {
        void onProgress(float pct);
    }

    /** 点一下进度遮罩就来取消(转码很慢,别让人干等) */
    public static volatile boolean cancelled;

    /** @return 成功与否 */
    public static boolean transcode(Context ctx, Uri uri, long startUs, long endUs,
                                    float left, float top, float right, float bottom,
                                    long[] actualStartUs, File out, Cb progress) {
        if (out == null || endUs <= startUs) {
            return false;
        }
        return new Worker(ctx, uri, startUs, endUs, left, top, right, bottom,
                out, actualStartUs, progress).run();
    }

    // ------------------------------------------------------------------

    private static final class Worker {

        private final Context ctx;
        private final Uri uri;
        private final long inStartUs;
        private final long inEndUs;
        private final float cl, ct, cr, cb;
        private final File outFile;
        private final long[] actualStartUs;
        private final Cb progress;

        private final Object frameLock = new Object();
        private boolean frameAvailable;

        private MediaExtractor vEx;
        private MediaExtractor aEx;
        private MediaCodec dec, enc;
        private MediaMuxer mux;
        private int muxVideoTrack = -1, muxAudioTrack = -1;
        private boolean muxStarted;

        private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
        private EGLContext eglCtx = EGL14.EGL_NO_CONTEXT;
        private EGLSurface eglSurf = EGL14.EGL_NO_SURFACE;
        private Surface encSurface;
        private SurfaceTexture st;
        private Surface decSurface;
        private int texId;
        private int prog, aPos, aTex, uTexM, sTex;
        private FloatBuffer posBuf, texBuf;
        private final float[] texMatrix = new float[16];

        private long baseUs = -1;
        private long durationPlan = 1;
        private int muxW = 16, muxH = 16;
        private EGLConfig eglCfg;

        Worker(Context ctx, Uri uri, long s, long e, float cl, float ct, float cr, float cb,
               File out, long[] actualStartUs, Cb progress) {
            this.ctx = ctx;
            this.uri = uri;
            this.inStartUs = s;
            this.inEndUs = e;
            this.cl = cl;
            this.ct = ct;
            this.cr = cr;
            this.cb = cb;
            this.outFile = out;
            this.actualStartUs = actualStartUs;
            this.progress = progress;
        }

        boolean run() {
            boolean ok = false;
            try {
                vEx = new MediaExtractor();
                vEx.setDataSource(ctx, uri, null);
                int vIdx = -1;
                MediaFormat inFmt = null;
                for (int i = 0; i < vEx.getTrackCount(); i++) {
                    MediaFormat f = vEx.getTrackFormat(i);
                    String m = f.getString(MediaFormat.KEY_MIME);
                    if (m != null && m.startsWith("video/")) {
                        vIdx = i;
                        inFmt = f;
                        break;
                    }
                }
                if (vIdx < 0 || inFmt == null) {
                    return false;
                }
                vEx.selectTrack(vIdx);
                String decMime = inFmt.getString(MediaFormat.KEY_MIME);
                int rawW = inFmt.getInteger(MediaFormat.KEY_WIDTH);
                int rawH = inFmt.getInteger(MediaFormat.KEY_HEIGHT);
                int rotation = 0;
                try {
                    if (inFmt.containsKey("rotation-degrees")) {
                        rotation = inFmt.getInteger("rotation-degrees");
                    }
                } catch (Throwable ignored) {
                }
                int srcBitrate = 8_000_000;
                try {
                    if (inFmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        srcBitrate = inFmt.getInteger(MediaFormat.KEY_BIT_RATE);
                    }
                } catch (Throwable ignored) {
                }
                int fps = 30;
                try {
                    if (inFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = Math.max(1, inFmt.getInteger(MediaFormat.KEY_FRAME_RATE));
                    }
                } catch (Throwable ignored) {
                }

                // ---- 显示坐标 → 原始帧(纹理)坐标 ----
                // 显示空间: x 右, y 向下;纹理空间: x 右, y 向上。
                // rotation 表示"把原始帧顺时针转多少度才是正的"。
                float[] corners = mapRect(cl, ct, cr, cb, rotation);
                float cx0 = corners[0], cy0 = corners[1], cx1 = corners[2], cy1 = corners[3];
                float[] texOrder = new float[]{
                        cx0, cy0,   // 左下
                        cx1, cy0,   // 右下
                        cx0, cy1,   // 左上
                        cx1, cy1    // 右上
                };

                int outW = even(Math.round(Math.abs(cx1 - cx0) * rawW));
                int outH = even(Math.round(Math.abs(cy1 - cy0) * rawH));
                if (outW < 16 || outH < 16) {
                    return false;
                }
                float areaRatio = (Math.abs(cx1 - cx0) * Math.abs(cy1 - cy0));
                int bitrate = Math.max(1_500_000, Math.min(40_000_000,
                        (int) (srcBitrate * Math.max(0.15f, areaRatio) * 1.15f)));

                muxW = outW;
                muxH = outH;

                // ---- 编码器 ----
                MediaFormat encFmt = MediaFormat.createVideoFormat("video/avc", outW, outH);
                encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                encFmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                encFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                enc = MediaCodec.createEncoderByType("video/avc");
                enc.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encSurface = enc.createInputSurface();
                enc.start();

                // ---- EGL:直接开在编码器的输入 Surface 上(不需要 pbuffer) ----
                if (!setupEglContext() || !setupEglWindow(encSurface)) {
                    return false;
                }
                if (!genTexture() || !buildProgram()) {
                    return false;
                }

                // ---- 解码器 → SurfaceTexture ----
                st = new SurfaceTexture(texId);
                st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
                    @Override
                    public void onFrameAvailable(SurfaceTexture tt) {
                        synchronized (frameLock) {
                            frameAvailable = true;
                            frameLock.notifyAll();
                        }
                    }
                });
                st.setDefaultBufferSize(rawW, rawH);
                decSurface = new Surface(st);
                st.getTransformMatrix(texMatrix);

                dec = MediaCodec.createDecoderByType(decMime);
                dec.configure(inFmt, decSurface, null, 0);
                dec.start();

                // ---- 封装器 ----
                mux = new MediaMuxer(outFile.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                mux.setOrientationHint(rotation);
                MediaFormat aFormat = findAudioFormat();
                if (aFormat != null) {
                    try {
                        muxAudioTrack = mux.addTrack(aFormat);
                    } catch (Throwable ignored) {
                        muxAudioTrack = -1;
                    }
                }

                durationPlan = Math.max(1, inEndUs - inStartUs);

                // ---- 主循环:解码 → 画 → 编码 ----
                vEx.seekTo(Math.max(0, inStartUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inputDone = false, outputDone = false;
                while (!outputDone) {
                    if (cancelled) {
                        return false;
                    }
                    if (!inputDone) {
                        int inIdx = dec.dequeueInputBuffer(10_000);
                        if (inIdx >= 0) {
                            ByteBuffer ib = dec.getInputBuffer(inIdx);
                            int size = ib == null ? -1 : vEx.readSampleData(ib, 0);
                            if (size < 0) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                dec.queueInputBuffer(inIdx, 0, size, vEx.getSampleTime(), 0);
                                vEx.advance();
                            }
                        }
                    }
                    int outIdx = dec.dequeueOutputBuffer(info, 10_000);
                    if (outIdx >= 0) {
                        long pts = info.presentationTimeUs;
                        // 已经越过终点就收工。以前是"继续把整段解码完但不画",
                        // 结果进度卡在 98% 半天不动 —— 剪一段 10 秒的片子要把后面 4 分钟也解完。
                        if (info.size != 0 && pts > inEndUs) {
                            dec.releaseOutputBuffer(outIdx, false);
                            outputDone = true;
                            inputDone = true;
                            continue;
                        }
                        boolean render = info.size != 0 && pts >= inStartUs && pts <= inEndUs;
                        dec.releaseOutputBuffer(outIdx, render);
                        if (render) {
                            if (baseUs < 0) {
                                baseUs = pts;
                                if (actualStartUs != null && actualStartUs.length > 0) {
                                    actualStartUs[0] = baseUs;
                                }
                            }
                            if (!drawFrame(pts, texOrder)) {
                                return false;
                            }
                            drainEncoder(false);
                            if (progress != null) {
                                progress.onProgress(Math.min(0.98f,
                                        (pts - inStartUs) / (float) durationPlan));
                            }
                        }
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true;
                        }
                    }
                }
                drainEncoder(true);

                // ---- 音频:原样搬(必须在 mux.stop() 之前写完) ----
                if (muxAudioTrack >= 0 && baseUs >= 0) {
                    copyAudio();
                }
                if (muxStarted) {
                    mux.stop();
                    muxStarted = false;
                }
                if (progress != null) {
                    progress.onProgress(1f);
                }
                ok = true;
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                releaseAll();
                if (!ok) {
                    try {
                        outFile.delete();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        // ---------------- 显示坐标 → 纹理坐标 ----------------

        /**
         * 裁剪框是"用户看到的画面"坐标(x 向右, y 向下, 0..1)。
         * 纹理是"原始帧"坐标(x 向右, y 向上)。
         * rotation 表示原始帧顺时针转多少度才是正的,所以要把显示坐标逆着转回去。
         */
        private static float[] mapRect(float l, float t, float r, float b, int rotation) {
            // 四个角(显示坐标,y 向上)
            float[] dx = {l, r, l, r};
            float[] dy = {1 - b, 1 - b, 1 - t, 1 - t};
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                float x = dx[i], y = dy[i];
                float tx, ty;
                switch (rotation) {
                    case 90:
                        tx = 1 - y;
                        ty = x;
                        break;
                    case 180:
                        tx = 1 - x;
                        ty = 1 - y;
                        break;
                    case 270:
                        tx = y;
                        ty = 1 - x;
                        break;
                    default:
                        tx = x;
                        ty = y;
                        break;
                }
                minX = Math.min(minX, tx);
                minY = Math.min(minY, ty);
                maxX = Math.max(maxX, tx);
                maxY = Math.max(maxY, ty);
            }
            return new float[]{minX, minY, maxX, maxY};
        }

        private static int even(int v) {
            return Math.max(2, v - (v & 1));
        }

        // ---------------- GL ----------------

        private boolean setupEglContext() {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) {
                return false;
            }
            eglCfg = pickConfig();
            if (eglCfg == null) {
                return false;
            }
            int[] ctxAttr = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            eglCtx = EGL14.eglCreateContext(dpy, eglCfg, EGL14.EGL_NO_CONTEXT, ctxAttr, 0);
            return eglCtx != EGL14.EGL_NO_CONTEXT;
        }

        private boolean genTexture() {
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            texId = tex[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            return true;
        }

        private EGLConfig pickConfig() {
            int[] withRecordable = {
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
                    EGL14.EGL_NONE};
            EGLConfig[] out = new EGLConfig[1];
            int[] n = new int[1];
            if (EGL14.eglChooseConfig(dpy, withRecordable, 0, out, 0, 1, n, 0)
                    && n[0] > 0 && out[0] != null) {
                return out[0];
            }
            int[] plain = {
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_NONE};
            if (EGL14.eglChooseConfig(dpy, plain, 0, out, 0, 1, n, 0)
                    && n[0] > 0 && out[0] != null) {
                return out[0];
            }
            return null;
        }

        private boolean setupEglWindow(Surface s) {
            try {
                if (eglSurf != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(dpy, eglSurf);
                }
            } catch (Throwable ignored) {
            }
            int[] attr = {EGL14.EGL_NONE};
            if (eglCfg == null) {
                return false;
            }
            eglSurf = EGL14.eglCreateWindowSurface(dpy, eglCfg, s, attr, 0);
            if (eglSurf == EGL14.EGL_NO_SURFACE) {
                return false;
            }
            return EGL14.eglMakeCurrent(dpy, eglSurf, eglSurf, eglCtx);
        }

        private boolean buildProgram() {
            String vs = "attribute vec4 aPos;\n"
                    + "attribute vec2 aTex;\n"
                    + "uniform mat4 uTexM;\n"
                    + "varying vec2 vTex;\n"
                    + "void main(){ gl_Position = aPos;"
                    + " vTex = (uTexM * vec4(aTex, 0.0, 1.0)).xy; }";
            String fs = "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "varying vec2 vTex;\n"
                    + "uniform samplerExternalOES sTex;\n"
                    + "void main(){ gl_FragColor = texture2D(sTex, vTex); }";
            int v = compile(GLES20.GL_VERTEX_SHADER, vs);
            int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
            if (v == 0 || f == 0) {
                return false;
            }
            prog = GLES20.glCreateProgram();
            GLES20.glAttachShader(prog, v);
            GLES20.glAttachShader(prog, f);
            GLES20.glLinkProgram(prog);
            int[] st = new int[1];
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, st, 0);
            if (st[0] == 0) {
                return false;
            }
            aPos = GLES20.glGetAttribLocation(prog, "aPos");
            aTex = GLES20.glGetAttribLocation(prog, "aTex");
            uTexM = GLES20.glGetUniformLocation(prog, "uTexM");
            sTex = GLES20.glGetUniformLocation(prog, "sTex");

            float[] p = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
            posBuf = ByteBuffer.allocateDirect(p.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            posBuf.put(p).position(0);
            texBuf = ByteBuffer.allocateDirect(8 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            return true;
        }

        private static int compile(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            int[] ok = new int[1];
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
            return ok[0] == 0 ? 0 : s;
        }

        private boolean drawFrame(long ptsUs, float[] texOrder) {
            long deadline = System.currentTimeMillis() + 2000;
            synchronized (frameLock) {
                while (!frameAvailable) {
                    long wait = deadline - System.currentTimeMillis();
                    if (wait <= 0) {
                        return false;
                    }
                    try {
                        frameLock.wait(wait);
                    } catch (InterruptedException ie) {
                        return false;
                    }
                }
                frameAvailable = false;
            }
            st.updateTexImage();
            st.getTransformMatrix(texMatrix);

            GLES20.glViewport(0, 0, Math.max(1, muxW), Math.max(1, muxH));
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(prog);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
            GLES20.glUniform1i(sTex, 0);
            GLES20.glUniformMatrix4fv(uTexM, 1, false, texMatrix, 0);

            texBuf.position(0);
            texBuf.put(texOrder);
            texBuf.position(0);

            GLES20.glEnableVertexAttribArray(aPos);
            posBuf.position(0);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(aPos);
            GLES20.glDisableVertexAttribArray(aTex);

            EGLExt.eglPresentationTimeANDROID(dpy, eglSurf, Math.max(0, ptsUs - baseUs) * 1000L);
            return EGL14.eglSwapBuffers(dpy, eglSurf);
        }


        // ---------------- 编码器输出 → 封装 ----------------

        private void drainEncoder(boolean endOfStream) {
            if (endOfStream) {
                try {
                    enc.signalEndOfInputStream();
                } catch (Throwable ignored) {
                }
            }
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = System.currentTimeMillis() + 8000;
            while (true) {
                int idx = enc.dequeueOutputBuffer(info, endOfStream ? 10_000 : 0);
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) {
                        return;
                    }
                    if (System.currentTimeMillis() > deadline) {
                        return;   // 别在这儿死等
                    }
                    continue;
                }
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat ef = enc.getOutputFormat();
                    if (!muxStarted) {
                        muxVideoTrack = mux.addTrack(ef);
                        mux.start();
                        muxStarted = true;
                    }
                    continue;
                }
                if (idx < 0) {
                    continue;
                }
                ByteBuffer ob = enc.getOutputBuffer(idx);
                if (ob != null && info.size > 0
                        && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        && muxStarted && muxVideoTrack >= 0) {
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    info.presentationTimeUs = Math.max(0, info.presentationTimeUs);
                    mux.writeSampleData(muxVideoTrack, ob, info);
                }
                enc.releaseOutputBuffer(idx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }
            }
        }

        // ---------------- 音频 ----------------

        private MediaFormat findAudioFormat() {
            try {
                aEx = new MediaExtractor();
                aEx.setDataSource(ctx, uri, null);
                for (int i = 0; i < aEx.getTrackCount(); i++) {
                    MediaFormat f = aEx.getTrackFormat(i);
                    String m = f.getString(MediaFormat.KEY_MIME);
                    if (m != null && m.startsWith("audio/")) {
                        aEx.selectTrack(i);
                        return f;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private void copyAudio() {
            try {
                if (aEx == null || !muxStarted) {
                    return;
                }
                aEx.seekTo(Math.max(0, baseUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                ByteBuffer buf = ByteBuffer.allocateDirect(256 * 1024);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (true) {
                    long t = aEx.getSampleTime();
                    if (t < 0 || t > inEndUs) {
                        break;
                    }
                    long need = aEx.getSampleSize();
                    if (need + 1024 > buf.capacity()) {
                        buf = ByteBuffer.allocateDirect((int) need + 4096);
                    }
                    int size = aEx.readSampleData(buf, 0);
                    if (size < 0) {
                        break;
                    }
                    if (t >= baseUs) {
                        info.set(0, size, t - baseUs, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                        buf.position(0);
                        buf.limit(size);
                        mux.writeSampleData(muxAudioTrack, buf, info);
                    }
                    if (!aEx.advance()) {
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // ---------------- 清理 ----------------

        private void releaseAll() {
            try {
                if (dec != null) {
                    dec.stop();
                    dec.release();
                    dec = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (enc != null) {
                    enc.stop();
                    enc.release();
                    enc = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (mux != null) {
                    if (muxStarted) {
                        mux.stop();
                    }
                    mux.release();
                    mux = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (decSurface != null) {
                    decSurface.release();
                    decSurface = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (st != null) {
                    st.release();
                    st = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (encSurface != null) {
                    encSurface.release();
                    encSurface = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (dpy != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT);
                    if (eglSurf != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(dpy, eglSurf);
                    }
                    if (eglCtx != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(dpy, eglCtx);
                    }
                    EGL14.eglTerminate(dpy);
                }
            } catch (Throwable ignored) {
            }
            try {
                if (vEx != null) {
                    vEx.release();
                    vEx = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (aEx != null) {
                    aEx.release();
                    aEx = null;
                }
            } catch (Throwable ignored) {
            }
        }
    }
}

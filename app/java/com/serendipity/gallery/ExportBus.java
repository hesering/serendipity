package com.serendipity.gallery;

import java.lang.ref.WeakReference;

/**
 * 「后台导出」完成后的进程内通知。
 *
 * 没走 BroadcastReceiver,也不需要通知权限:剪辑页 finish 之后,导出线程跑完直接回调网格页刷新。
 */
public final class ExportBus {

    public interface L {
        void onExportDone(boolean ok);
    }

    private static WeakReference<L> ref;
    public static volatile long finishedAt;
    public static volatile boolean lastOk;

    private ExportBus() {
    }

    public static void setListener(L l) {
        ref = l == null ? null : new WeakReference<L>(l);
    }

    public static void notifyDone(boolean ok) {
        lastOk = ok;
        finishedAt = System.currentTimeMillis();
        L l = ref == null ? null : ref.get();
        if (l != null) {
            try {
                l.onExportDone(ok);
            } catch (Throwable ignored) {
            }
        }
    }
}

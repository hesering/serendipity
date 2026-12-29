package com.serendipity.gallery;

import android.app.Application;
import android.content.Intent;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * 自用版崩溃兜底:
 * 任何线程未捕获的异常都不再让 App 直接消失,而是把堆栈显示在一个页面上。
 * 这样"点一下就跳回桌面"这种问题,能立刻看到真正的原因(截图即可)。
 */
public class SerendipityApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                String trace;
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    trace = "线程: " + t.getName() + "\n\n" + sw.toString();
                } catch (Throwable ignored) {
                    trace = String.valueOf(e);
                }
                try {
                    Intent i = new Intent(SerendipityApp.this, CrashActivity.class);
                    i.putExtra("trace", trace);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TASK
                            | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(i);
                } catch (Throwable ignored) {
                }
                // 故意不再交给系统默认处理:让错误页留在屏幕上,而不是直接退出
            }
        });
    }
}

package com.serendipity.gallery;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 出错时显示的页面:把堆栈直接摆在屏幕上,截图就能定位问题 */
public class CrashActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final String trace = getIntent().getStringExtra("trace");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 22), Ui.dp(this, 18), Ui.dp(this, 14));

        TextView title = Ui.text(this, 20, Ui.TEXT, true);
        title.setText("Serendipity 出错了");
        root.addView(title);

        TextView tip = Ui.text(this, 12.5f, Ui.SUB, false);
        tip.setText("下面是出错的位置。截这张图发给我就能直接定位。");
        tip.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 12));
        root.addView(tip);

        ScrollView sc = new ScrollView(this);
        TextView code = Ui.text(this, 10, 0xFFE6E6EA, false);
        code.setText(trace == null ? "(没有堆栈信息)" : trace);
        code.setTypeface(android.graphics.Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        code.setLineSpacing(Ui.dpf(this, 2), 1f);
        sc.addView(code);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 12), 0, 0);

        TextView copy = Ui.text(this, 13.5f, Ui.ACCENT, true);
        copy.setText("复制错误信息");
        copy.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9));
        copy.setBackground(Ui.rippleRound(0x33FFFFFF, Ui.dpf(this, 18)));
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    ClipboardManager cm = (ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("serendipity-crash", trace));
                    Toast.makeText(CrashActivity.this, "已复制", Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
        row.addView(copy);

        TextView close = Ui.text(this, 13.5f, 0xFFFFFFFF, true);
        close.setText("关掉 Serendipity");
        close.setPadding(Ui.dp(this, 16), Ui.dp(this, 9), Ui.dp(this, 16), Ui.dp(this, 9));
        close.setBackground(Ui.rippleRound(0x40FFFFFF, Ui.dpf(this, 18)));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 10);
        row.addView(close, clp);

        root.addView(row);
        setContentView(root);
    }
}

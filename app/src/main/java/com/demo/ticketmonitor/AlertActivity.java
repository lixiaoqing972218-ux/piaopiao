package com.demo.ticketmonitor;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 锁屏全屏提醒界面：由通知的 FullScreenIntent 唤醒。
 * 关键能力：锁屏之上显示 + 自动点亮屏幕 + 类似来电的弹窗效果。
 */
public class AlertActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 锁屏之上显示 + 点亮屏幕（API 27 起用 Activity 方法，低版本用 Window flag）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Intent i = getIntent();
        String title = i.getStringExtra("title");
        String text = i.getStringExtra("text");
        if (title == null) title = "发现余票！";
        if (text == null) text = "";

        // 纯代码构建界面，避免引入额外布局资源，降低编译风险
        int pad = 64;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(android.view.Gravity.CENTER);
        root.setBackgroundColor(0xFFF7F9FC);
        root.setPadding(pad, pad, pad, pad);

        TextView icon = new TextView(this);
        icon.setText("🎫");
        icon.setTextSize(72);
        icon.setGravity(android.view.Gravity.CENTER);
        root.addView(icon);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(26);
        tvTitle.setTextColor(0xFF1A73E8);
        tvTitle.setGravity(android.view.Gravity.CENTER);
        tvTitle.setPadding(0, 40, 0, 24);
        root.addView(tvTitle);

        TextView tvText = new TextView(this);
        tvText.setText(text);
        tvText.setTextSize(18);
        tvText.setTextColor(0xFF333333);
        tvText.setGravity(android.view.Gravity.CENTER);
        tvText.setPadding(0, 0, 0, 72);
        root.addView(tvText);

        Button btnOpen = new Button(this);
        btnOpen.setText("打开 App 查看");
        btnOpen.setOnClickListener(v -> {
            Intent main = new Intent(this, MainActivity.class);
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(main);
            finish();
        });
        root.addView(btnOpen);

        Button btnClose = new Button(this);
        btnClose.setText("知道了");
        btnClose.setOnClickListener(v -> finish());
        root.addView(btnClose);

        setContentView(root);
    }

    /** 按返回键即关闭提醒页 */
    @Override
    public void onBackPressed() {
        finish();
    }
}

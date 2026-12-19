package com.demo.ticketmonitor;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 正式版主界面：用 WebView 承载一套复刻小程序视觉的页面。
 * - UI / 数据渲染全部在 assets 里的 HTML+CSS+JS 完成
 * - 原生只负责：WebView 容器、JS 桥接、保活服务、通知、权限
 * - 后台保活（MonitorService / BootReceiver）完全保留
 */
public class MainActivity extends Activity {

    private WebView webView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 通知渠道要在发通知前创建
        NotificationHelper.createChannels(this);

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);

        // JS 桥接：暴露 window.Android
        webView.addJavascriptInterface(new JsBridge(this, webView), "Android");
        webView.setWebViewClient(new WebViewClient());
        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);

        // 首次进入先申请通知权限（Android 13+）
        requestNotificationPermissionIfNeeded();
    }

    /** 返回键优先交给页面内部路由；在首页则由 JS 调 backOrExit 决定 */
    @Override
    public void onBackPressed() {
        webView.evaluateJavascript(
                "(function(){return window.App && typeof App.onBack==='function' ? App.onBack() : 'false';})()",
                value -> {
                    // App.onBack 在首页会调用原生 backOrExit，这里无需再 finish
                });
    }

    /** Android 13+ 发通知必须先拿到运行时权限 */
    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }
}

package com.termux.app.viewer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.preference.PreferenceManager;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.termux.R;
import com.termux.app.compat.AndroidUrlLauncher;
import com.termux.app.compat.PendingUrlQueue;
import com.termux.app.compat.UrlPolicy;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.Collections;
import java.util.UUID;

/** Displays web links explicitly opened from Settings or the terminal UI. */
public final class WebLinkActivity extends Activity {
    public static final String MODE_KEY = "web_link_mode";
    private static final String IN_APP = "embedded";
    private static final String REQUEST = "request";
    private static final String DEV_PROFILE = "termux-dev-preview";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PendingUrlQueue PENDING = new PendingUrlQueue();
    private static String pendingId;

    private URI initial;
    private WebView webView;

    /** CLI and authentication launches retain the existing browser and callback flow. */
    public static AndroidUrlLauncher.Status openFromUserAction(Activity activity, String url) {
        if (!UrlPolicy.isWebUrl(url)) return AndroidUrlLauncher.Status.INVALID_URI;
        URI candidate = WebLinkPolicy.embeddedUrl(url);
        if (!IN_APP.equals(PreferenceManager.getDefaultSharedPreferences(activity).getString(MODE_KEY, null)) ||
            candidate == null || (WebLinkPolicy.isLoopback(candidate) && Build.VERSION.SDK_INT < 26))
            return AndroidUrlLauncher.open(activity, url);

        // Keep the address (which may include a token) out of the Intent and saved state.
        PENDING.poll(android.os.SystemClock.elapsedRealtime());
        if (!PENDING.offer(url, null, false, android.os.SystemClock.elapsedRealtime()))
            return AndroidUrlLauncher.Status.UNAVAILABLE;
        String id = UUID.randomUUID().toString();
        pendingId = id;
        MAIN.postDelayed(() -> clearPending(id), 30_000);
        try {
            activity.startActivity(new Intent(activity, WebLinkActivity.class).putExtra(REQUEST, id));
            return AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED;
        } catch (RuntimeException e) {
            clearPending(id);
            return AndroidUrlLauncher.open(activity, url);
        }
    }

    private static String clearPending(String id) {
        if (id == null || !id.equals(pendingId)) return null;
        pendingId = null;
        return PENDING.poll(android.os.SystemClock.elapsedRealtime());
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(null);
        initial = WebLinkPolicy.embeddedUrl(clearPending(getIntent().getStringExtra(REQUEST)));
        if (initial == null) {
            finish();
            return;
        }
        setTitle(initial.getHost());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        Button browser = new Button(this, null, android.R.attr.borderlessButtonStyle);
        browser.setText(R.string.service_viewer_browser);
        browser.setOnClickListener(view -> openInBrowser());
        bar.addView(browser);
        Button close = new Button(this, null, android.R.attr.borderlessButtonStyle);
        close.setText(R.string.service_viewer_close);
        close.setOnClickListener(view -> finish());
        bar.addView(close);
        root.addView(bar);
        setContentView(root);

        try {
            // A cookie is host-scoped, not port-scoped. Keep local dev servers out of the
            // authenticated Workspace viewer's default WebView profile.
            if (WebLinkPolicy.isLoopback(initial)) {
                if (Build.VERSION.SDK_INT >= 26 && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    webView = new WebView(this);
                    WebViewCompat.setProfile(webView, DEV_PROFILE);
                } else {
                    Toast.makeText(this, R.string.web_link_loopback_unavailable, Toast.LENGTH_LONG).show();
                    return;
                }
            } else {
                webView = new WebView(this);
            }
            webView.setSaveEnabled(false);
            ViewerWebSettings.configure(webView);
            webView.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    if (WebLinkPolicy.allowRequest(initial, request.getUrl().toString(), request.isForMainFrame()))
                        return null;
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                        Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
                }

                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (!request.isForMainFrame()) return false;
                    return blockNavigation(request.getUrl().toString());
                }

                @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    // Before API 24 the callback cannot distinguish the frame or user gesture.
                    return blockNavigation(url);
                }

                @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                    if (blockNavigation(url)) view.stopLoading();
                }
            });
            root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            webView.loadUrl(initial.toString());
        } catch (RuntimeException unavailable) {
            Toast.makeText(this, R.string.service_viewer_no_webview, Toast.LENGTH_LONG).show();
        }
    }

    private boolean blockNavigation(String url) {
        if (WebLinkPolicy.sameOrigin(initial, url)) return false;
        Toast.makeText(this, R.string.web_link_navigation_blocked, Toast.LENGTH_SHORT).show();
        return true;
    }

    private void openInBrowser() {
        String current = webView == null ? null : webView.getUrl();
        String url = WebLinkPolicy.sameOrigin(initial, current) ? current : initial.toString();
        if (AndroidUrlLauncher.open(this, url) != AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED)
            Toast.makeText(this, R.string.service_viewer_no_browser, Toast.LENGTH_LONG).show();
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
            webView.destroy();
        }
        super.onDestroy();
    }
}

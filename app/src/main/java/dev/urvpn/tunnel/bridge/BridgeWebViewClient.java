package dev.urvpn.tunnel.bridge;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.List;

/**
 * Loads only the pages {@link BridgePolicy} allows, and keeps the JS bridge away from every
 * other page: when a navigation leaves the allowed set the interface is removed before the new
 * page's scripts run, and links to other sites open in the browser instead. SSL errors are
 * never overridden.
 */
public class BridgeWebViewClient extends WebViewClient {
    public interface ExternalOpener {
        void openExternal(Uri uri);
    }

    private final List<String> allowedOrigins;
    private final ExternalOpener opener;

    public BridgeWebViewClient(List<String> allowedOrigins, ExternalOpener opener) {
        this.allowedOrigins = allowedOrigins;
        this.opener = opener;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        if (request == null || request.getUrl() == null) return true;
        Uri uri = request.getUrl();
        if (BridgePolicy.isAllowed(uri.toString(), allowedOrigins)) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        if (request.isRedirect() || !request.hasGesture()) {
            // script-driven navigation to another site: refuse, do not hand it anywhere
            return true;
        }
        if (scheme.equals("http") || scheme.equals("https")) {
            if (opener != null) opener.openExternal(uri);
        }
        return true;
    }

    @Override
    public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
        if (BridgePolicy.isAllowed(url, allowedOrigins)) {
            if (view.getSettings().getJavaScriptEnabled()) {
                // the fragment attaches UrBridge before loading; nothing to do here
            }
        } else {
            view.removeJavascriptInterface(UrBridge.NAME);
            view.stopLoading();
        }
    }

    @Override
    public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
        handler.cancel();
    }

    @Override
    public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
        // The page shows its own message; a failed load must not leave the bridge attached to
        // a page that is not the allowed one.
        if (!BridgePolicy.isAllowed(failingUrl, allowedOrigins)) {
            view.removeJavascriptInterface(UrBridge.NAME);
        }
    }

    /** Builds the WebView: no file/content access, no mixed content, bridge only for allowed pages. */
    public static void configure(WebView webView, UrBridge bridge, List<String> allowedOrigins, Context context) {
        android.webkit.WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setDomStorageEnabled(false);
        s.setGeolocationEnabled(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSafeBrowsingEnabled(true);
        try {
            webView.removeJavascriptInterface("searchBoxJavaBridge_");
            webView.removeJavascriptInterface("accessibility");
            webView.removeJavascriptInterface("accessibilityTraversal");
        } catch (Throwable ignored) {}
        webView.addJavascriptInterface(bridge, UrBridge.NAME);
    }

    /** The client to install on the WebView (call {@link #configure} first). */
    public static BridgeWebViewClient clientFor(List<String> allowedOrigins, Context context) {
        return new BridgeWebViewClient(allowedOrigins, uri -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, uri);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
            } catch (Throwable ignored) {}
        });
    }
}

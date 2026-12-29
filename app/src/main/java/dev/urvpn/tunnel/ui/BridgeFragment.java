package dev.urvpn.tunnel.ui;

import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.content.Intent;
import android.net.Uri;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import java.util.List;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.bridge.BridgePolicy;
import dev.urvpn.tunnel.bridge.BridgeWebViewClient;
import dev.urvpn.tunnel.bridge.UrBridge;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelState;

/** The bundled demo page for the JS bridge, in a hardened WebView. */
public final class BridgeFragment extends Fragment implements TunnelController.Listener {
    private TunnelController controller;
    private WebView webView;
    private TextView status;
    private boolean rendererGone;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_bridge, container, false);
        controller = TunnelController.get(requireContext());
        status = v.findViewById(R.id.bridge_status);
        webView = v.findViewById(R.id.webview);
        View disabled = v.findViewById(R.id.bridge_disabled);
        v.findViewById(R.id.bridge_reload).setOnClickListener(view -> {
            if (rendererGone) rebuildWebView(v);
            load();
        });
        if (!controller.prefs().bridgeEnabled()) {
            webView.setVisibility(View.GONE);
            disabled.setVisibility(View.VISIBLE);
        } else {
            setupWebView();
            load();
        }
        render(controller.state());
        return v;
    }

    private List<String> allowedOrigins;

    private void setupWebView() {
        allowedOrigins = BridgePolicy.parseOrigins(controller.prefs().bridgeOrigins());
        BridgeWebViewClient.configure(webView, new UrBridge(controller, controller.prefs()), allowedOrigins, requireContext());
        webView.setWebChromeClient(new android.webkit.WebChromeClient());
        webView.setWebViewClient(new BridgeWebViewClient(allowedOrigins, uri -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, uri);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable ignored) {}
        }) {
            @Override
            public void onPageFinished(WebView view, String url) {
                pushState(controller.state());
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The renderer died (low memory): drop the WebView instead of crashing the app.
                rendererGone = true;
                View root = getView();
                if (root != null) rebuildWebView(root);
                return true;
            }
        });
    }

    private void rebuildWebView(View root) {
        rendererGone = false;
        ViewGroup parent = null;
        int index = -1;
        try {
            if (webView != null) {
                ViewParent vp = webView.getParent();
                if (vp instanceof ViewGroup) {
                    parent = (ViewGroup) vp;
                    index = parent.indexOfChild(webView);
                }
                webView.removeJavascriptInterface(UrBridge.NAME);
                webView.loadUrl("about:blank");
                if (parent != null) parent.removeView(webView);
                webView.destroy();
            }
        } catch (Throwable ignored) {}
        if (parent == null) return;
        webView = new WebView(requireContext());
        webView.setId(R.id.webview);
        parent.addView(webView, Math.max(index, 0), new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setupWebView();
        load();
    }

    private void load() {
        if (webView == null) return;
        try {
            webView.loadUrl("file:///android_asset/bridge.html");
        } catch (Throwable ignored) {}
    }

    @Override
    public void onStart() {
        super.onStart();
        controller.addListener(this);
    }

    @Override
    public void onStop() {
        controller.removeListener(this);
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        if (webView != null) {
            try {
                webView.removeJavascriptInterface(UrBridge.NAME);
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Throwable ignored) {}
            webView = null;
        }
        super.onDestroyView();
    }

    @Override
    public void onState(TunnelState s) {
        if (getView() == null) return;
        render(s);
        pushState(s);
    }

    private void render(TunnelState s) {
        if (status == null) return;
        status.setText(s.isConnected()
                ? getString(R.string.bridge_status_connected, s.exitIp.isEmpty() ? "…" : s.exitIp)
                : getString(R.string.bridge_status_disconnected));
    }

    /** Tells the page the state changed; the page may define window.UrTunnel.onState(json). */
    private void pushState(TunnelState s) {
        if (webView == null || rendererGone) return;
        try {
            String json = s.toJson().toString();
            String js = "(function(){try{if(window.UrTunnel&&window.UrTunnel.onState){window.UrTunnel.onState(" + json + ");}}catch(e){}})();";
            webView.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }
}

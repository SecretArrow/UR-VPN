package dev.urvpn.tunnel.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import dev.urvpn.tunnel.R;
import dev.urvpn.tunnel.core.TunnelController;
import dev.urvpn.tunnel.core.TunnelHttp;
import dev.urvpn.tunnel.core.TunnelState;
import dev.urvpn.tunnel.util.BytesFormat;

/**
 * The native URL tester: builds an HTTP/1.1 request in Java and sends it through the tunnel
 * (TunnelController → TunnelHttp over the SDK socket). Fail-closed: with no connected tunnel
 * the request fails and the error is shown inline — it never uses the device's own connection.
 */
public final class FetchFragment extends Fragment implements TunnelController.Listener {
    private static final String[] METHODS = {"GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"};

    private TunnelController controller;
    private TextInputEditText urlInput;
    private TextInputEditText headersInput;
    private TextInputEditText bodyInput;
    private View bodyLayout;
    private Spinner methodSpinner;
    private MaterialButton goButton;
    private MaterialButton ipButton;
    private TextView state;
    private TextView resultMeta;
    private TextView resultHeaders;
    private TextView resultBody;
    private boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_fetch, container, false);
        controller = TunnelController.get(requireContext());
        urlInput = v.findViewById(R.id.fetch_url);
        headersInput = v.findViewById(R.id.fetch_headers_input);
        bodyInput = v.findViewById(R.id.fetch_body_input);
        bodyLayout = v.findViewById(R.id.fetch_body_layout);
        methodSpinner = v.findViewById(R.id.fetch_method);
        goButton = v.findViewById(R.id.fetch_go);
        ipButton = v.findViewById(R.id.fetch_ip);
        state = v.findViewById(R.id.fetch_state);
        resultMeta = v.findViewById(R.id.fetch_result_meta);
        resultHeaders = v.findViewById(R.id.fetch_result_headers);
        resultBody = v.findViewById(R.id.fetch_result_body);

        methodSpinner.setAdapter(new ArrayAdapter<>(requireContext(), android.R.layout.simple_spinner_dropdown_item, METHODS));
        methodSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                String m = METHODS[position];
                boolean hasBody = !m.equals("GET") && !m.equals("HEAD") && !m.equals("OPTIONS");
                bodyLayout.setVisibility(hasBody ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        goButton.setOnClickListener(view -> send(false));
        ipButton.setOnClickListener(view -> {
            urlInput.setText("https://api.ipify.org?format=json");
            methodSpinner.setSelection(0);
            send(false);
        });
        render(controller.state());
        return v;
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
    public void onState(TunnelState s) {
        View root = getView();
        if (root == null) return;
        try {
            render(s);
        } catch (Throwable ignored) {}
    }

    private void render(TunnelState s) {
        boolean connected = s.isConnected();
        goButton.setEnabled(connected && !running);
        ipButton.setEnabled(connected && !running);
        state.setText(connected
                ? getString(R.string.fetch_state_connected, s.exitIp.isEmpty() ? "…" : s.exitIp)
                : getString(R.string.fetch_state_disconnected));
        state.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), connected ? R.color.connected : R.color.warn));
    }

    private void send(boolean quiet) {
        if (running) return;
        TunnelState s = controller.state();
        if (!s.isConnected()) {
            showResult(getString(R.string.fetch_state_disconnected), "", getString(R.string.fetch_failed_gagal, "tunnel_not_connected"));
            return;
        }
        String url = urlInput.getText() == null ? "" : urlInput.getText().toString().trim();
        if (url.isEmpty()) {
            showResult("", "", getString(R.string.fetch_failed_gagal, "url kosong"));
            return;
        }
        TunnelHttp.Request r = new TunnelHttp.Request();
        r.url = url;
        r.method = METHODS[methodSpinner.getSelectedItemPosition()];
        r.allowPrivateTargets = controller.prefs().allowPrivateTargets();
        r.timeoutMillis = controller.prefs().fetchTimeoutSeconds() * 1000L;
        r.maxBodyBytes = controller.prefs().maxBodyKb() * 1024L;
        String headers = headersInput.getText() == null ? "" : headersInput.getText().toString();
        for (String line : headers.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (!name.isEmpty() && !value.isEmpty()) r.headers.put(name, value);
        }
        boolean hasBody = !r.method.equals("GET") && !r.method.equals("HEAD") && !r.method.equals("OPTIONS");
        if (hasBody) {
            String body = bodyInput.getText() == null ? "" : bodyInput.getText().toString();
            if (!body.isEmpty()) {
                r.body = body.getBytes(StandardCharsets.UTF_8);
                r.headers.put("Content-Type", "application/json; charset=utf-8");
            }
        }
        setRunning(true);
        final long started = android.os.SystemClock.elapsedRealtime();
        controller.fetch(r, (response, error) -> main.post(() -> {
            setRunning(false);
            if (getView() == null) return;
            if (error != null) {
                showResult("", "", getString(R.string.fetch_failed_gagal, error.getMessage() == null ? "error" : error.getMessage()));
                return;
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            StringBuilder meta = new StringBuilder();
            meta.append("HTTP ").append(response.code).append(response.message.isEmpty() ? "" : " " + response.message);
            meta.append("  ·  ").append(elapsed).append(" ms");
            if (response.truncated) meta.append("  ·  ").append(getString(R.string.fetch_truncated));
            if (!response.finalUrl.isEmpty() && !response.finalUrl.equals(url)) meta.append("\n→ ").append(response.finalUrl);
            StringBuilder hs = new StringBuilder();
            for (java.util.Map.Entry<String, List<String>> e : response.headers.entrySet()) {
                hs.append(e.getKey()).append(": ").append(String.join(", ", e.getValue())).append('\n');
            }
            String bodyText = response.body.length == 0 ? "" : response.bodyText();
            showResult(meta.toString(), hs.toString(),
                    bodyText.isEmpty() && response.body.length > 0
                            ? BytesFormat.format(response.body.length) + " " + getString(R.string.fetch_binary)
                            : bodyText);
        }));
    }
    }

    private void setRunning(boolean value) {
        running = value;
        goButton.setEnabled(!value && controller.state().isConnected());
        ipButton.setEnabled(!value && controller.state().isConnected());
        goButton.setText(value ? getString(R.string.fetch_running) : getString(R.string.fetch_go));
    }

    private void showResult(String meta, String headers, String body) {
        resultMeta.setText(meta);
        resultHeaders.setText(headers);
        resultBody.setText(body);
    }
}

package dev.urvpn.tunnel;

import java.io.InputStream;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.URL;

/**
 * A stand-alone fetcher the live test runs as the shell user through {@code app_process}, with
 * this test package's apk on the class path. The shell user is not exempt from the device VPN
 * the way the app itself is, so its sockets go through the tunnel: the address this probe
 * reports is the address the phone's other apps would use. Optionally through an HTTP proxy
 * with credentials (the hotspot proxy). Prints the status line and the body.
 */
public final class ShellProbe {
    private ShellProbe() {}

    public static void main(String[] args) {
        try {
            if (args.length < 1) {
                System.out.println("usage: url [proxyHost proxyPort user password]");
                return;
            }
            URL url = new URL(args[0]);
            HttpURLConnection c;
            if (args.length >= 5) {
                Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(args[1], Integer.parseInt(args[2])));
                final String user = args[3];
                final String pass = args[4];
                Authenticator.setDefault(new Authenticator() {
                    @Override protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(user, pass.toCharArray());
                    }
                });
                c = (HttpURLConnection) url.openConnection(proxy);
            } else {
                c = (HttpURLConnection) url.openConnection();
            }
            c.setConnectTimeout(15_000);
            c.setReadTimeout(15_000);
            c.setRequestProperty("User-Agent", "UrVpnProbe/1.0");
            int code = c.getResponseCode();
            System.out.println("HTTP " + code);
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) System.out.write(buffer, 0, n);
                in.close();
            }
            System.out.flush();
        } catch (Throwable t) {
            System.out.println("PROBE-ERROR " + t);
        }
    }
}

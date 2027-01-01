package dev.urvpn.tunnel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A stand-alone fetcher the live test runs as the shell user through {@code app_process}, with
 * this test package's apk on the class path. The shell user is not exempt from the device VPN
 * the way the app itself is, so its sockets go through the tunnel: the address this probe
 * reports is the address the phone's other apps would use. Optionally through an HTTP proxy
 * with credentials (the hotspot proxy). Prints the status line and the body.
 *
 * Through the proxy, the CONNECT carries the credentials from the start and the TLS session is
 * made over that socket: the SDK's proxy closes every connection after its response, a 407
 * included, which {@code HttpURLConnection}'s retry on the same connection cannot survive.
 * A browser or curl on a tethered computer answers the 407 on a new connection the same way.
 */
public final class ShellProbe {
    private ShellProbe() {}

    public static void main(String[] args) {
        try {
            if (args.length >= 2 && "--bind".equals(args[0])) {
                // the root-tethering probe: the request leaves from the tether interface's own
                // address, exactly the packets a tethered client's arrive as
                System.out.print(bound(args[1], new URL(args[2])));
                System.out.flush();
                return;
            }
            if (args.length < 1) {
                System.out.println("usage: [--bind address] url [proxyHost proxyPort user password]");
                return;
            }
            URL url = new URL(args[0]);
            String result;
            if (args.length >= 5) {
                result = throughProxy(url, args[1], Integer.parseInt(args[2]), args[3], args[4]);
            } else {
                result = direct(url);
            }
            System.out.print(result);
            System.out.flush();
        } catch (Throwable t) {
            System.out.println("PROBE-ERROR " + t);
        }
    }

    /** A fetch whose socket is bound to the given local address, TLS-wrapped for https. */
    private static String bound(String bind, URL url) throws IOException {
        String host = url.getHost();
        boolean tls = "https".equals(url.getProtocol());
        int port = url.getPort() < 0 ? (tls ? 443 : 80) : url.getPort();
        Socket socket = new Socket();
        socket.bind(new InetSocketAddress(bind, 0));
        socket.connect(new InetSocketAddress(host, port), 15_000);
        socket.setSoTimeout(20_000);
        OutputStream out;
        InputStream in;
        if (tls) {
            SSLSocket s = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(socket, host, port, true);
            s.setSoTimeout(20_000);
            s.startHandshake();
            out = s.getOutputStream();
            in = s.getInputStream();
        } else {
            out = socket.getOutputStream();
            in = socket.getInputStream();
        }
        out.write(("GET " + (url.getPath().isEmpty() ? "/" : url.getPath())
                + (url.getQuery() == null ? "" : "?" + url.getQuery()) + " HTTP/1.1\r\n"
                + "Host: " + host + "\r\n"
                + "User-Agent: UrVpnProbe/1.0\r\n"
                + "Accept: */*\r\n"
                + "Connection: close\r\n"
                + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String head = headers(in);
        String first = head.isEmpty() ? "" : head.split("\r\n")[0];
        int code = -1;
        try {
            code = Integer.parseInt(first.split(" ")[1]);
        } catch (Throwable ignored) {
            // reported as the status line below
        }
        return "HTTP " + code + "\n" + read(in, 64 * 1024);
    }

    private static String direct(URL url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", "UrVpnProbe/1.0");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        return "HTTP " + code + "\n" + read(in, 64 * 1024);
    }

    /** CONNECTs through the proxy with the credentials, then fetches the url over TLS on that socket. */
    private static String throughProxy(URL url, String proxyHost, int proxyPort, String user, String pass)
            throws IOException {
        String host = url.getHost();
        int port = url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
        String authority = host + ":" + port;
        String basic = Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(proxyHost, proxyPort), 15_000);
        socket.setSoTimeout(20_000);
        OutputStream out = socket.getOutputStream();
        out.write(("CONNECT " + authority + " HTTP/1.1\r\n"
                + "Host: " + authority + "\r\n"
                + "Proxy-Authorization: Basic " + basic + "\r\n"
                + "Proxy-Connection: keep-alive\r\n"
                + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String connect = headers(socket.getInputStream());
        String status = connect.isEmpty() ? "" : connect.split("\r\n")[0];
        if (!status.startsWith("HTTP/1.1 200") && !status.startsWith("HTTP/1.0 200")) {
            socket.close();
            return "PROXY-CONNECT " + status;
        }
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket tls = (SSLSocket) factory.createSocket(socket, host, port, true);
        tls.setSoTimeout(20_000);
        tls.startHandshake();
        OutputStream tlsOut = tls.getOutputStream();
        tlsOut.write(("GET " + (url.getPath().isEmpty() ? "/" : url.getPath())
                + (url.getQuery() == null ? "" : "?" + url.getQuery()) + " HTTP/1.1\r\n"
                + "Host: " + authority + "\r\n"
                + "User-Agent: UrVpnProbe/1.0\r\n"
                + "Accept: */*\r\n"
                + "Connection: close\r\n"
                + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        tlsOut.flush();
        InputStream in = tls.getInputStream();
        String head = headers(in);
        String first = head.isEmpty() ? "" : head.split("\r\n")[0];
        int code = -1;
        try {
            code = Integer.parseInt(first.split(" ")[1]);
        } catch (Throwable ignored) {
            // reported as the status line below
        }
        return "HTTP " + code + "\n" + read(in, 64 * 1024);
    }

    /** The response's head, up to the empty line; the stream is left at the body. */
    private static String headers(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int tail = 0;
        int b;
        while ((b = in.read()) != -1 && buffer.size() < 16 * 1024) {
            buffer.write(b);
            tail = (tail << 8) | b;
            if (tail == 0x0d0a0d0a) break;
        }
        return new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static String read(InputStream in, int limit) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) > 0 && buffer.size() < limit) buffer.write(chunk, 0, n);
        in.close();
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }
}

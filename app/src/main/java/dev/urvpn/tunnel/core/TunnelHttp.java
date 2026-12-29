package dev.urvpn.tunnel.core;

import com.bringyour.sdk.Socket;
import com.bringyour.sdk.SocketRead;
import com.bringyour.sdk.SocketTLSOptions;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * A small, strict HTTP/1.1 client that runs over a URnetwork SDK socket, so an http(s) request
 * leaves through the tunnel and never through the device's own connection. TLS verification is
 * done by the SDK against the host name (always on). HTTP/2 is not negotiated: the request is
 * HTTP/1.1 over TLS, which every public server accepts.
 *
 * The parsing half ({@link #readResponse}) is pure and unit-tested; the transport is a
 * {@link SocketSource} so the same code is testable over any stream.
 */
public final class TunnelHttp {
    private TunnelHttp() {}

    public static final int MAX_REDIRECTS = 5;
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_LINE = 16 * 1024;

    /** Opens a tunnel socket to "host:port" (the SDK's OpenSocket). */
    public interface SocketSource {
        Socket open(String address, boolean tls, String host, long timeoutMillis) throws Exception;
    }

    public static final class Request {
        public String method = "GET";
        public String url;
        public Map<String, String> headers = new LinkedHashMap<>();
        public byte[] body;
        public long timeoutMillis = 30_000;
        public long maxBodyBytes = 2L * 1024 * 1024;
        public boolean followRedirects = true;
        public boolean allowPrivateTargets = false;
        public String userAgent = "UrVpnTunnel/1.0";
    }

    public static final class Response {
        public int code;
        public String message = "";
        public Map<String, List<String>> headers = new HashMap<>();
        public byte[] body = new byte[0];
        public String finalUrl = "";
        public boolean truncated = false;
        public long elapsedMillis = 0;

        public String header(String name) {
            if (name == null) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }

        public String bodyText() {
            String ct = header("Content-Type").toLowerCase(Locale.ROOT);
            String cs = "utf-8";
            int i = ct.indexOf("charset=");
            if (i >= 0) {
                String rest = ct.substring(i + 8).trim();
                int end = 0;
                while (end < rest.length() && (Character.isLetterOrDigit(rest.charAt(end)) || rest.charAt(end) == '-' || rest.charAt(end) == '_')) end++;
                if (end > 0) cs = rest.substring(0, end);
            }
            try {
                return new String(body, cs);
            } catch (Exception e) {
                return new String(body, StandardCharsets.UTF_8);
            }
        }
    }

    /** Performs the request through the tunnel; throws IOException on any failure. */
    public static Response fetch(Request req, SocketSource sockets) throws IOException {
        long start = System.currentTimeMillis();
        String url = req.url;
        String method = req.method == null ? "GET" : req.method.toUpperCase(Locale.ROOT);
        byte[] body = req.body;
        Map<String, String> headers = req.headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(req.headers);
        Response last = null;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            UrlPolicy.Result u = UrlPolicy.validate(url, req.allowPrivateTargets);
            if (!u.ok) throw new IOException("url_ditolak: " + u.error);
            Response r = exchange(method, u, headers, body, req, sockets);
            r.finalUrl = url;
            last = r;
            if (!req.followRedirects || r.code < 300 || r.code > 399 || r.code == 304) {
                r.elapsedMillis = System.currentTimeMillis() - start;
                return r;
            }
            String loc = r.header("Location");
            if (loc.isEmpty()) {
                r.elapsedMillis = System.currentTimeMillis() - start;
                return r;
            }
            String next = URI.create(url).resolve(loc).toString();
            boolean toGet = r.code == 303 || ((r.code == 301 || r.code == 302) && !method.equals("GET") && !method.equals("HEAD"));
            if (toGet) {
                method = "GET";
                body = null;
            }
            // credentials and cookies never follow a redirect to another origin
            String nextHost = hostOf(next);
            if (!nextHost.equalsIgnoreCase(u.host)) {
                headers.remove("Authorization");
                headers.remove("Cookie");
                headers.remove("Proxy-Authorization");
            }
            url = next;
            if (hop == MAX_REDIRECTS) throw new IOException("terlalu_banyak_redirect");
        }
        if (last != null) last.elapsedMillis = System.currentTimeMillis() - start;
        return last;
    }

    private static String hostOf(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    private static Response exchange(String method, UrlPolicy.Result u, Map<String, String> headers,
                                     byte[] body, Request req, SocketSource sockets) throws IOException {
        boolean tls = u.scheme.equals("https");
        String address = (u.host.contains(":") ? "[" + u.host + "]" : u.host) + ":" + u.port;
        Socket sock;
        try {
            sock = sockets.open(address, tls, u.host, req.timeoutMillis);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("tunel_gagal: " + safe(e));
        }
        boolean ok = false;
        try {
            long deadline = System.currentTimeMillis() + Math.max(1000, req.timeoutMillis);
            try {
                sock.setWriteDeadlineMillis(deadline);
                sock.setReadDeadlineMillis(deadline);
            } catch (Exception ignored) {}
            sock.write(serialize(method, u, headers, body, req));
            Response r = readResponse(new SocketInput(sock, deadline, Math.max(1000, req.timeoutMillis)),
                    req.maxBodyBytes, method.equals("HEAD"));
            ok = true;
            return r;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("tunel_gagal: " + safe(e));
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    static byte[] serialize(String method, UrlPolicy.Result u, Map<String, String> headers, byte[] body, Request req) {
        StringBuilder sb = new StringBuilder(512);
        sb.append(method).append(' ').append(u.target).append(" HTTP/1.1\r\n");
        boolean defaultPort = (u.scheme.equals("https") && u.port == 443) || (u.scheme.equals("http") && u.port == 80);
        sb.append("Host: ").append(u.host.contains(":") ? "[" + u.host + "]" : u.host).append(defaultPort ? "" : ":" + u.port).append("\r\n");
        boolean hasAgent = false, hasAccept = false, hasType = false, hasEncoding = false;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey();
            if (k == null || e.getValue() == null) continue;
            String kl = k.toLowerCase(Locale.ROOT);
            // headers the client owns: a caller cannot smuggle framing or routing
            if (kl.equals("host") || kl.equals("content-length") || kl.equals("connection") || kl.equals("transfer-encoding")
                    || kl.equals("keep-alive") || kl.equals("upgrade") || kl.equals("te") || kl.equals("trailer") || kl.equals("proxy-connection")) continue;
            if (kl.indexOf('\r') >= 0 || kl.indexOf('\n') >= 0 || e.getValue().indexOf('\r') >= 0 || e.getValue().indexOf('\n') >= 0) continue;
            if (kl.equals("user-agent")) hasAgent = true;
            if (kl.equals("accept")) hasAccept = true;
            if (kl.equals("content-type")) hasType = true;
            if (kl.equals("accept-encoding")) hasEncoding = true;
            sb.append(k).append(": ").append(e.getValue()).append("\r\n");
        }
        if (!hasAgent) sb.append("User-Agent: ").append(req.userAgent).append("\r\n");
        if (!hasAccept) sb.append("Accept: */*\r\n");
        if (!hasEncoding) sb.append("Accept-Encoding: gzip\r\n");
        if (body != null && body.length > 0 && !hasType) sb.append("Content-Type: application/octet-stream\r\n");
        sb.append("Connection: close\r\n");
        if (body != null) sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("\r\n");
        byte[] head = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        if (body == null || body.length == 0) return head;
        byte[] out = new byte[head.length + body.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(body, 0, out, head.length, body.length);
        return out;
    }

    // ------------------------------------------------------------------ response parsing (pure)

    /** A bounded line reader over any stream. */
    static final class LineReader {
        private final InputStream in;
        private int readSoFar;

        LineReader(InputStream in) {
            this.in = in;
        }

        /** Reads a CRLF (or LF) terminated line without the terminator; null at a clean EOF before any byte. */
        String line() throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream(128);
            int c;
            while (true) {
                c = in.read();
                if (c < 0) {
                    if (b.size() == 0) return null;
                    break;
                }
                readSoFar++;
                if (readSoFar > MAX_HEADER_BYTES) throw new IOException("header_terlalu_besar");
                if (c == '\n') break;
                if (c != '\r') {
                    if (b.size() >= MAX_LINE) throw new IOException("baris_terlalu_panjang");
                    b.write(c);
                }
            }
            return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }

    /** Reads one response from the stream, per the framing the headers describe. */
    public static Response readResponse(InputStream in, long maxBody, boolean head) throws IOException {
        LineReader lr = new LineReader(in);
        String status = lr.line();
        // tolerate a stray blank line before the status line (RFC 9112 2.2)
        while (status != null && status.isEmpty()) status = lr.line();
        if (status == null) throw new EOFException("respons_kosong");
        Response r = new Response();
        String[] parts = status.split(" ", 3);
        if (parts.length < 2 || !parts[0].startsWith("HTTP/")) throw new IOException("status_tidak_valid");
        try {
            r.code = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw new IOException("status_tidak_valid");
        }
        r.message = parts.length == 3 ? parts[2] : "";
        long contentLength = -1;
        boolean chunked = false;
        while (true) {
            String line = lr.line();
            if (line == null) throw new EOFException("header_belum_selesai");
            if (line.isEmpty()) break;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            List<String> list = r.headers.get(name);
            if (list == null) {
                list = new ArrayList<>();
                r.headers.put(name, list);
            }
            list.add(value);
            String n = name.toLowerCase(Locale.ROOT);
            if (n.equals("content-length") && contentLength < 0) {
                try { contentLength = Long.parseLong(value); } catch (NumberFormatException ignored) {}
            }
            if (n.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
        }
        boolean noBody = head || r.code == 204 || r.code == 304 || (r.code >= 100 && r.code < 200);
        if (noBody) return r;
        if (contentLength > maxBody) throw new IOException("body_terlalu_besar");
        byte[] raw;
        if (chunked) raw = readChunked(lr, in, maxBody, r);
        else if (contentLength >= 0) raw = readExactly(in, contentLength);
        else raw = readUntilEof(in, maxBody, r);
        String enc = r.header("Content-Encoding").toLowerCase(Locale.ROOT);
        if (enc.contains("gzip") || enc.contains("x-gzip") || enc.contains("deflate")) {
            try (InputStream gz = enc.contains("deflate") && !enc.contains("gzip")
                    ? new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(raw))
                    : new GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
                raw = readUntilEof(gz, maxBody, r);
            } catch (IOException e) {
                throw new IOException("gzip_rusak");
            }
        }
        r.body = raw;
        return r;
    }

    private static byte[] readChunked(LineReader lr, InputStream in, long maxBody, Response r) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String line = lr.line();
            if (line == null) throw new EOFException("chunk_belum_selesai");
            int semi = line.indexOf(';');
            String sizeText = (semi >= 0 ? line.substring(0, semi) : line).trim();
            long size;
            try {
                size = Long.parseLong(sizeText, 16);
            } catch (NumberFormatException e) {
                throw new IOException("chunk_tidak_valid");
            }
            if (size < 0) throw new IOException("chunk_tidak_valid");
            if (size == 0) {
                // trailers until the blank line
                while (true) {
                    String t = lr.line();
                    if (t == null || t.isEmpty()) break;
                }
                break;
            }
            if (out.size() + size > maxBody) throw new IOException("body_terlalu_besar");
            byte[] piece = readExactly(in, size);
            out.write(piece, 0, piece.length);
            String crlf = lr.line();
            if (crlf == null) throw new EOFException("chunk_belum_selesai");
        }
        return out.toByteArray();
    }

    private static byte[] readExactly(InputStream in, long n) throws IOException {
        if (n > Integer.MAX_VALUE - 16) throw new IOException("body_terlalu_besar");
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(n, 64 * 1024));
        byte[] buf = new byte[16 * 1024];
        long remaining = n;
        while (remaining > 0) {
            int want = (int) Math.min(buf.length, remaining);
            int got = in.read(buf, 0, want);
            if (got < 0) throw new EOFException("body_terpotong");
            out.write(buf, 0, got);
            remaining -= got;
        }
        return out.toByteArray();
    }

    private static byte[] readUntilEof(InputStream in, long maxBody, Response r) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > maxBody) {
                int keep = (int) Math.max(0, maxBody - out.size());
                out.write(buf, 0, keep);
                r.truncated = true;
                break;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ socket input adapter

    /** The SDK socket as an InputStream with a rolling read deadline. */
    static final class SocketInput extends InputStream {
        private final Socket socket;
        private final long deadline;
        private final long timeout;
        private byte[] pending = new byte[0];
        private int pos;

        SocketInput(Socket socket, long deadline, long timeout) {
            this.socket = socket;
            this.deadline = deadline;
            this.timeout = timeout;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            while (true) {
                int n = read(one, 0, 1);
                if (n < 0) return -1;
                if (n == 1) return one[0] & 255;
            }
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (pos >= pending.length) {
                if (System.currentTimeMillis() > deadline) throw new IOException("timeout");
                SocketRead sr;
                try {
                    long until = Math.min(deadline, System.currentTimeMillis() + timeout);
                    socket.setReadDeadlineMillis(until);
                    sr = socket.read(65535);
                } catch (Exception e) {
                    throw new IOException("tunel_putus: " + safe(e));
                }
                if (sr == null) throw new IOException("tunel_putus");
                pending = sr.getData();
                pos = 0;
                if (pending == null || pending.length == 0) {
                    return sr.getEof() ? -1 : 0;
                }
            }
            int n = Math.min(len, pending.length - pos);
            System.arraycopy(pending, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    private static String safe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }
}

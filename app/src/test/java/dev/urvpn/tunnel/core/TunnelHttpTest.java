package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

public class TunnelHttpTest {
    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test public void contentLengthBody() throws IOException {
        String raw = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\nX-Dup: a\r\nX-Dup: b\r\n\r\nhello";
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes(raw)), 1000, false);
        assertEquals(200, r.code);
        assertEquals("OK", r.message);
        assertEquals("hello", new String(r.body, StandardCharsets.ISO_8859_1));
        assertEquals(2, r.headers.get("X-Dup").size());
        assertEquals("a", r.header("x-dup"));
    }

    @Test public void chunkedBody() throws IOException {
        String raw = "HTTP/1.1 201 Created\r\nTransfer-Encoding: chunked\r\n\r\n5;x=y\r\nhello\r\n6\r\n world\r\n0\r\nTrailer: 1\r\n\r\n";
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes(raw)), 1000, false);
        assertEquals(201, r.code);
        assertEquals("hello world", new String(r.body, StandardCharsets.ISO_8859_1));
    }

    @Test public void gzipBody() throws IOException {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) {
            g.write("compressed".getBytes(StandardCharsets.UTF_8));
        }
        byte[] body = gz.toByteArray();
        String head = "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: " + body.length + "\r\n\r\n";
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(bytes(head));
        all.write(body);
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(all.toByteArray()), 1_000_000, false);
        assertEquals("compressed", r.bodyText());
    }

    @Test public void noBodyForHeadAnd204() throws IOException {
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\n")), 1000, true);
        assertEquals(0, r.body.length);
        r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 204 No Content\r\n\r\n")), 1000, false);
        assertEquals(204, r.code);
        assertEquals(0, r.body.length);
    }

    @Test public void readsUntilEofWithoutLength() throws IOException {
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\n\r\nabc")), 1000, false);
        assertEquals("abc", new String(r.body, StandardCharsets.ISO_8859_1));
    }

    @Test public void truncatesPastLimit() throws IOException {
        InputStream in = new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(5000))) {
            @Override
            public synchronized void reset() {}
        };
        TunnelHttp.Response r = TunnelHttp.readResponse(in, 1000, false);
        assertTrue(r.truncated);
        assertEquals(1000, r.body.length);
    }

    @Test(expected = IOException.class)
    public void refusesOversizedContentLength() throws IOException {
        TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\nContent-Length: 5000\r\n\r\n")), 1000, false);
    }

    @Test(expected = IOException.class)
    public void emptyResponse() throws IOException {
        TunnelHttp.readResponse(new ByteArrayInputStream(new byte[0]), 1000, false);
    }

    @Test(expected = IOException.class)
    public void badStatusLine() throws IOException {
        TunnelHttp.readResponse(new ByteArrayInputStream(bytes("garbage\r\n\r\n")), 1000, false);
    }

    @Test(expected = IOException.class)
    public void truncatedBody() throws IOException {
        TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc")), 1000, false);
    }

    @Test public void toleratesLeadingBlankLine() throws IOException {
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes("\r\nHTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nz")), 1000, false);
        assertEquals(200, r.code);
    }

    @Test public void serializeDropsFramingHeaders() throws Exception {
        UrlPolicy.Result u = UrlPolicy.validate("https://example.com:8443/path?q=1", false);
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "evil");
        headers.put("Content-Length", "999");
        headers.put("Transfer-Encoding", "chunked");
        headers.put("Connection", "keep-alive");
        headers.put("X-Ok", "yes\r\nInjected: 1");
        headers.put("Authorization", "Bearer t");
        TunnelHttp.Request req = new TunnelHttp.Request();
        req.body = "ab".getBytes(StandardCharsets.UTF_8);
        String out = new String(TunnelHttp.serialize("POST", u, headers, req.body, req), StandardCharsets.ISO_8859_1);
        assertTrue(out.startsWith("POST /path?q=1 HTTP/1.1\r\n"));
        assertTrue(out.contains("Host: example.com:8443\r\n"));
        assertTrue(out.contains("Content-Length: 2\r\n"));
        assertTrue(out.contains("Connection: close\r\n"));
        assertTrue(out.contains("Authorization: Bearer t\r\n"));
        assertFalse(out.contains("Transfer-Encoding"));
        assertFalse(out.contains("Host: evil"));
        assertFalse(out.contains("Injected"));
        assertTrue(out.endsWith("\r\n\r\nab"));
    }

    @Test public void bodyTextCharset() throws IOException {
        TunnelHttp.Response r = TunnelHttp.readResponse(new ByteArrayInputStream(bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=ISO-8859-1\r\nContent-Length: 2\r\n\r\n" + new String(new byte[]{(byte) 0xe9}, StandardCharsets.ISO_8859_1) + "x")), 1000, false);
        assertEquals(2, r.body.length);
        assertEquals("é", r.bodyText().substring(0, 1));
    }
}

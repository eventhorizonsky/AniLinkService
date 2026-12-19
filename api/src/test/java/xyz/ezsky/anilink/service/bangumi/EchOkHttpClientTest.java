package xyz.ezsky.anilink.service.bangumi;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EchOkHttpClientTest {

    @Test
    void serializesRawHttpRequestForHelper() throws Exception {
        Request request = new Request.Builder()
                .url("https://api.bgm.tv/v0/test?x=1")
                .header("Accept", "application/json")
                .header("Accept-Encoding", "gzip")
                .post(RequestBody.create("{\"a\":1}", MediaType.parse("application/json")))
                .build();
        String raw = new String(EchOkHttpClient.serialize(request), StandardCharsets.ISO_8859_1);
        assertTrue(raw.startsWith("POST /v0/test?x=1 HTTP/1.1\r\n"), raw);
        assertTrue(raw.contains("\r\nHost: api.bgm.tv\r\n"), raw);
        assertTrue(raw.contains("\r\nAccept: application/json\r\n"), raw);
        assertTrue(raw.contains("\r\nContent-Type: application/json"), raw);
        assertTrue(raw.contains("\r\nContent-Length: 7\r\n"), raw);
        assertTrue(raw.endsWith("\r\nConnection: close\r\n\r\n{\"a\":1}"), raw);
        assertFalse(raw.toLowerCase().contains("accept-encoding"), raw);
    }

    @Test
    void parsesChunkedResponse() throws Exception {
        String raw = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                + "Transfer-Encoding: chunked\r\n\r\n"
                + "4\r\n{\"a\"\r\n2\r\n:1\r\n1\r\n}\r\n0\r\n\r\n";
        EchOkHttpClient.ParsedResponse parsed = EchOkHttpClient.parseResponse(
                raw.getBytes(StandardCharsets.ISO_8859_1));
        assertEquals(200, parsed.code);
        assertEquals("OK", parsed.message);
        assertEquals("{\"a\":1}", new String(parsed.body, StandardCharsets.UTF_8));
        assertEquals("application/json", parsed.firstHeader("Content-Type"));
        assertEquals("7", parsed.firstHeader("Content-Length"));
    }

    @Test
    void parsesPlainResponseAndPreservesStatus() throws Exception {
        String raw = "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: 4\r\n\r\nnope";
        EchOkHttpClient.ParsedResponse parsed = EchOkHttpClient.parseResponse(
                raw.getBytes(StandardCharsets.ISO_8859_1));
        assertEquals(404, parsed.code);
        assertEquals("nope", new String(parsed.body, StandardCharsets.UTF_8));
        assertEquals("4", parsed.firstHeader("Content-Length"));
    }
}

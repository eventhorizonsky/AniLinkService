package xyz.ezsky.anilink.service.bangumi;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

/**
 * 走真正 ECH 的 OkHttp 门面。
 *
 * <p>只覆盖 {@link #newCall(Request)}：请求交给 {@link BangumiEchTransport} 的
 * Rust 助手完成 TLS 1.3 + ECH，响应再还原成 OkHttp {@link Response}。这样
 * {@code BangumiApiService}、图片缓存、诊断等现有调用方无需感知底层差异。</p>
 */
public final class EchOkHttpClient extends OkHttpClient {

    private static final ExecutorService ENQUEUE_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "bangumi-ech-call");
        t.setDaemon(true);
        return t;
    });

    private final BangumiEchTransport transport;
    private final List<String> dohUrls;
    private final long timeoutMs;
    private final boolean followRedirects;

    public EchOkHttpClient(BangumiEchTransport transport, List<String> dohUrls,
                           long timeoutMs, boolean followRedirects) {
        super();
        this.transport = transport;
        this.dohUrls = dohUrls == null ? List.of() : List.copyOf(dohUrls);
        this.timeoutMs = timeoutMs;
        this.followRedirects = followRedirects;
    }

    @Override
    public Call newCall(Request request) {
        return new EchCall(this, request);
    }

    BangumiEchTransport transport() {
        return transport;
    }

    List<String> dohUrls() {
        return dohUrls;
    }

    long timeoutMs() {
        return timeoutMs;
    }

    boolean followsRedirects() {
        return followRedirects;
    }

    private static final class EchCall implements Call {
        private final EchOkHttpClient owner;
        private final Request originalRequest;
        private final AtomicBoolean executed = new AtomicBoolean(false);
        private final AtomicBoolean canceled = new AtomicBoolean(false);
        private volatile Thread runningThread;

        EchCall(EchOkHttpClient owner, Request request) {
            this.owner = owner;
            this.originalRequest = request;
        }

        @Override
        public Request request() {
            return originalRequest;
        }

        @Override
        public Response execute() throws IOException {
            if (!executed.compareAndSet(false, true)) {
                throw new IllegalStateException("Already Executed");
            }
            if (canceled.get()) {
                throw new IOException("Canceled");
            }
            runningThread = Thread.currentThread();
            try {
                return executeWithRedirects(originalRequest);
            } finally {
                runningThread = null;
            }
        }

        private Response executeWithRedirects(Request start) throws IOException {
            Request current = start;
            for (int redirects = 0; redirects <= 20; redirects++) {
                if (canceled.get()) {
                    throw new IOException("Canceled");
                }
                if (!"https".equalsIgnoreCase(current.url().scheme())) {
                    throw new IOException("ECH 方案仅支持 HTTPS 请求");
                }
                Response response = executeOne(current);
                if (!owner.followsRedirects() || !isRedirect(response.code())) {
                    return response;
                }
                String location = response.header("Location");
                if (location == null || location.isBlank()) {
                    return response;
                }
                HttpUrl nextUrl = current.url().resolve(location);
                if (nextUrl == null) {
                    return response;
                }
                Request.Builder next = current.newBuilder().url(nextUrl);
                boolean switchToGet = response.code() == 303
                        || ((response.code() == 301 || response.code() == 302)
                        && "POST".equalsIgnoreCase(current.method()));
                if (switchToGet) {
                    next.method("GET", null);
                    next.removeHeader("Content-Type");
                    next.removeHeader("Content-Length");
                    next.removeHeader("Transfer-Encoding");
                }
                next.removeHeader("Host");
                next.removeHeader("Connection");
                if (!nextUrl.host().equalsIgnoreCase(current.url().host())) {
                    next.removeHeader("Authorization");
                }
                ResponseBody body = response.body();
                if (body != null) {
                    body.close();
                }
                current = next.build();
            }
            throw new IOException("重定向次数过多（>20）");
        }

        private Response executeOne(Request request) throws IOException {
            byte[] rawRequest = serialize(request);
            BangumiEchConfigResolver.Bundle bundle;
            BangumiEchTransport.Result result;
            try {
                bundle = owner.transport().resolveConfig(owner.dohUrls());
                result = owner.transport().execute(request.url().host(), bundle, rawRequest, owner.timeoutMs());
            } catch (BangumiEchTransport.EchHandshakeException first) {
                // 配置可能刚好轮换：强制刷新一次再试；仍失败则原样抛出，绝不降级为明文 SNI。
                bundle = owner.transport().refreshConfig(owner.dohUrls());
                result = owner.transport().execute(request.url().host(), bundle, rawRequest, owner.timeoutMs());
            }
            ParsedResponse parsed = parseResponse(result.responseBytes());
            Headers.Builder headers = new Headers.Builder();
            for (Map.Entry<String, List<String>> entry : parsed.headers.entrySet()) {
                for (String value : entry.getValue()) {
                    headers.add(entry.getKey(), value);
                }
            }
            headers.set("X-AniLink-ECH", result.echStatus());
            String contentType = parsed.firstHeader("Content-Type");
            MediaType mediaType = contentType == null ? null : MediaType.parse(contentType);
            ResponseBody body = ResponseBody.create(parsed.body, mediaType);
            return new Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(parsed.code)
                    .message(parsed.message)
                    .headers(headers.build())
                    .body(body)
                    .build();
        }

        @Override
        public void enqueue(Callback responseCallback) {
            if (!executed.compareAndSet(false, true)) {
                throw new IllegalStateException("Already Executed");
            }
            ENQUEUE_EXECUTOR.execute(() -> {
                try {
                    Response response = executeWithRedirects(originalRequest);
                    responseCallback.onResponse(this, response);
                } catch (IOException e) {
                    responseCallback.onFailure(this, e);
                } catch (Throwable t) {
                    responseCallback.onFailure(this, new IOException(t));
                }
            });
        }

        @Override
        public void cancel() {
            canceled.set(true);
            Thread thread = runningThread;
            if (thread != null) {
                thread.interrupt();
            }
        }

        @Override
        public boolean isExecuted() {
            return executed.get();
        }

        @Override
        public boolean isCanceled() {
            return canceled.get();
        }

        @Override
        public Timeout timeout() {
            return new Timeout().timeout(owner.timeoutMs(), TimeUnit.MILLISECONDS);
        }

        @Override
        public Call clone() {
            return new EchCall(owner, originalRequest);
        }
    }

    // ==================== 请求序列化 ====================

    static byte[] serialize(Request request) throws IOException {
        HttpUrl url = request.url();
        String path = url.encodedPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (url.encodedQuery() != null) {
            path += "?" + url.encodedQuery();
        }
        RequestBody body = request.body();
        byte[] bodyBytes = new byte[0];
        if (body != null) {
            Buffer buffer = new Buffer();
            body.writeTo(buffer);
            bodyBytes = buffer.readByteArray();
        }
        boolean hasHost = false;
        boolean hasContentType = false;
        StringBuilder head = new StringBuilder();
        head.append(request.method()).append(' ').append(path).append(" HTTP/1.1\r\n");
        for (String name : request.headers().names()) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("connection") || lower.equals("accept-encoding")
                    || lower.equals("content-length") || lower.equals("transfer-encoding")) {
                continue;
            }
            if (lower.equals("host")) {
                hasHost = true;
            }
            if (lower.equals("content-type")) {
                hasContentType = true;
            }
            for (String value : request.headers(name)) {
                head.append(name).append(": ").append(value).append("\r\n");
            }
        }
        if (!hasHost) {
            String host = url.host();
            if (url.port() != HttpUrl.defaultPort(url.scheme())) {
                host = host + ":" + url.port();
            }
            head.append("Host: ").append(host).append("\r\n");
        }
        if (body != null) {
            if (!hasContentType && body.contentType() != null) {
                head.append("Content-Type: ").append(body.contentType()).append("\r\n");
            }
            head.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] raw = new byte[headBytes.length + bodyBytes.length];
        System.arraycopy(headBytes, 0, raw, 0, headBytes.length);
        System.arraycopy(bodyBytes, 0, raw, headBytes.length, bodyBytes.length);
        return raw;
    }

    // ==================== 响应解析 ====================

    static ParsedResponse parseResponse(byte[] raw) throws IOException {
        if (raw == null || raw.length == 0) {
            throw new IOException("ECH 助手返回空响应");
        }
        int headerEnd = -1;
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') {
                headerEnd = i;
                break;
            }
        }
        if (headerEnd < 0) {
            throw new IOException("无法解析 HTTP 响应头");
        }
        String headerText = new String(raw, 0, headerEnd, StandardCharsets.ISO_8859_1);
        String[] lines = headerText.split("\r\n");
        if (lines.length == 0) {
            throw new IOException("HTTP 响应缺少状态行");
        }
        String[] statusParts = lines[0].split(" ", 3);
        if (statusParts.length < 2) {
            throw new IOException("HTTP 状态行非法：" + lines[0]);
        }
        int code;
        try {
            code = Integer.parseInt(statusParts[1].trim());
        } catch (NumberFormatException e) {
            throw new IOException("HTTP 状态码非法：" + lines[0]);
        }
        String message = statusParts.length >= 3 ? statusParts[2] : "";
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = lines[i].substring(0, colon).trim();
            String value = lines[i].substring(colon + 1).trim();
            String existingKey = null;
            for (String key : headers.keySet()) {
                if (key.equalsIgnoreCase(name)) {
                    existingKey = key;
                    break;
                }
            }
            if (existingKey == null) {
                existingKey = name;
                headers.put(existingKey, new ArrayList<>());
            }
            headers.get(existingKey).add(value);
        }
        byte[] body = new byte[raw.length - headerEnd - 4];
        System.arraycopy(raw, headerEnd + 4, body, 0, body.length);
        ParsedResponse parsed = new ParsedResponse(code, message, headers, body);
        String transferEncoding = parsed.firstHeader("Transfer-Encoding");
        if (transferEncoding != null && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked")) {
            body = decodeChunked(body);
            parsed.removeHeader("Transfer-Encoding");
            parsed.removeHeader("Content-Length");
        }
        String contentEncoding = parsed.firstHeader("Content-Encoding");
        if (contentEncoding != null && contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")
                && body.length > 0) {
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                body = gzip.readAllBytes();
            }
            parsed.removeHeader("Content-Encoding");
            parsed.removeHeader("Content-Length");
        }
        parsed.body = body;
        if (parsed.firstHeader("Content-Length") == null) {
            parsed.headers.put("Content-Length", List.of(String.valueOf(body.length)));
        } else {
            parsed.headers.put("Content-Length", List.of(String.valueOf(body.length)));
        }
        return parsed;
    }

    private static byte[] decodeChunked(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (true) {
            int lineEnd = indexOfCrlf(data, pos);
            if (lineEnd < 0) {
                throw new IOException("chunked 响应缺少长度行");
            }
            String line = new String(data, pos, lineEnd - pos, StandardCharsets.ISO_8859_1).trim();
            int semicolon = line.indexOf(';');
            if (semicolon >= 0) {
                line = line.substring(0, semicolon);
            }
            int size;
            try {
                size = Integer.parseInt(line.trim(), 16);
            } catch (NumberFormatException e) {
                throw new IOException("chunked 长度非法：" + line);
            }
            pos = lineEnd + 2;
            if (size == 0) {
                break;
            }
            if (pos + size + 2 > data.length) {
                throw new IOException("chunked 响应被截断");
            }
            out.write(data, pos, size);
            pos += size + 2;
        }
        return out.toByteArray();
    }

    private static int indexOfCrlf(byte[] data, int from) {
        for (int i = from; i + 1 < data.length; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    static final class ParsedResponse {
        final int code;
        final String message;
        final Map<String, List<String>> headers;
        byte[] body;

        ParsedResponse(int code, String message, Map<String, List<String>> headers, byte[] body) {
            this.code = code;
            this.message = message;
            this.headers = headers;
            this.body = body;
        }

        String firstHeader(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }
            return null;
        }

        void removeHeader(String name) {
            headers.keySet().removeIf(key -> key.equalsIgnoreCase(name));
        }
    }
}

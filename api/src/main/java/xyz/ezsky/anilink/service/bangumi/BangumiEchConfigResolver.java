package xyz.ezsky.anilink.service.bangumi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.log4j.Log4j2;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 DNS HTTPS (type 65) 记录中获取 Cloudflare 通用 ECHConfigList。
 *
 * <p>ECH 不是 DoH：DoH 只负责把 ECH 配置（HPKE 公钥、public_name 等）安全地取回来，
 * 真正的加密握手由 Rustls 助手完成。这里查询的是 {@code cloudflare-ech.com} 的
 * HTTPS 记录，而不是目标域名——Cloudflare 的通用 ECH 配置适用于其代理的所有域名，
 * 目标域名仅作为内层 SNI 使用。</p>
 *
 * <p>优先使用 RFC 8484 wire-format（{@code ?dns=base64url}，Accept:
 * application/dns-message）；对只提供 JSON API 的端点（例如 AliDNS
 * {@code /resolve}）自动回退到 {@code ?name=&type=HTTPS}。</p>
 */
@Component
@Log4j2
public class BangumiEchConfigResolver {

    /** Cloudflare 通用 ECH 配置所在的主机名。 */
    public static final String ECH_CONFIG_HOST = "cloudflare-ech.com";

    /** 默认 ECH 配置解析端点（RFC 8484 wire-format）。 */
    public static final String DEFAULT_DOH_URL = "https://doh.pub/dns-query";

    /** 默认备用端点：AliDNS 的 JSON API，支持 HTTPS 记录与 ech 字段。 */
    public static final String DEFAULT_DOH_FALLBACKS = "https://dns.alidns.com/resolve";

    /** 配置缓存时间（秒）。Cloudflare 的 ECH 配置轮换不频繁，20 分钟足够及时。 */
    private static final long CACHE_TTL_MS = TimeUnit.MINUTES.toMillis(20);
    /** 失败后的短暂缓存，避免每次请求都反复打 DoH。 */
    private static final long FAILURE_TTL_MS = TimeUnit.SECONDS.toMillis(60);

    private static final Pattern ECH_PARAM = Pattern.compile("(?:^|\\s)ech=\"?([A-Za-z0-9+/=_-]+)\"?");
    private static final Pattern IPV4HINT_PARAM = Pattern.compile("(?:^|\\s)ipv4hint=\"?([0-9.,]+)\"?");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OkHttpClient dohClient = new OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    private volatile Cached cached;

    /**
     * 取当前有效的 ECH 配置。失败时抛出 IOException；不做系统 DNS / 明文回退。
     */
    public Bundle resolve(List<String> dohUrls) throws IOException {
        List<String> endpoints = normalizeEndpoints(dohUrls);
        String key = String.join("|", endpoints);
        Cached current = cached;
        long now = System.currentTimeMillis();
        if (current != null && current.key.equals(key)) {
            if (current.bundle != null && now < current.expiresAt) {
                return current.bundle;
            }
            if (current.bundle == null && now < current.expiresAt) {
                throw new IOException(current.error == null ? "ECH 配置获取失败" : current.error);
            }
        }
        synchronized (this) {
            current = cached;
            now = System.currentTimeMillis();
            if (current != null && current.key.equals(key)) {
                if (current.bundle != null && now < current.expiresAt) {
                    return current.bundle;
                }
                if (current.bundle == null && now < current.expiresAt) {
                    throw new IOException(current.error == null ? "ECH 配置获取失败" : current.error);
                }
            }
            try {
                Bundle bundle = fetch(endpoints);
                cached = new Cached(key, bundle, now + CACHE_TTL_MS, null);
                return bundle;
            } catch (IOException e) {
                cached = new Cached(key, null, now + FAILURE_TTL_MS, e.getMessage());
                throw e;
            }
        }
    }

    /** 忽略缓存强制刷新（ECH 握手失败时使用）。 */
    public synchronized Bundle refresh(List<String> dohUrls) throws IOException {
        List<String> endpoints = normalizeEndpoints(dohUrls);
        String key = String.join("|", endpoints);
        long now = System.currentTimeMillis();
        try {
            Bundle bundle = fetch(endpoints);
            cached = new Cached(key, bundle, now + CACHE_TTL_MS, null);
            return bundle;
        } catch (IOException e) {
            cached = new Cached(key, null, now + FAILURE_TTL_MS, e.getMessage());
            throw e;
        }
    }

    private Bundle fetch(List<String> endpoints) throws IOException {
        if (endpoints.isEmpty()) {
            throw new IOException("未配置 ECH 配置解析端点（DoH）");
        }
        List<String> errors = new ArrayList<>();
        for (String endpoint : endpoints) {
            try {
                Bundle bundle = fetchFromEndpoint(endpoint);
                log.info("ECH 配置获取成功：endpoint={}, configBytes={}, ipv4Hints={}",
                        endpoint, bundle.echConfigList.length, bundle.ipv4Hints);
                return bundle;
            } catch (Exception e) {
                errors.add(endpoint + " → " + e.getMessage());
                log.debug("ECH 配置端点失败：{} → {}", endpoint, e.getMessage());
            }
        }
        throw new IOException("无法获取 ECH 配置：" + String.join("; ", errors));
    }

    private Bundle fetchFromEndpoint(String endpoint) throws IOException {
        byte[] query = buildHttpsQuery(ECH_CONFIG_HOST);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(query);
        String separator = endpoint.contains("?") ? "&" : "?";
        String wireUrl = endpoint + separator + "dns=" + encoded;

        IOException wireError;
        try {
            Request request = new Request.Builder()
                    .url(wireUrl)
                    .header("Accept", "application/dns-message")
                    .header("User-Agent", BangumiHttpClientProvider.userAgent())
                    .get()
                    .build();
            try (Response response = dohClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    Bundle parsed = parseWireResponse(response.body().bytes());
                    if (parsed != null) {
                        return new Bundle(parsed.echConfigList, parsed.ipv4Hints, endpoint);
                    }
                    wireError = new IOException("DoH 响应中没有 ECH 配置");
                } else {
                    wireError = new IOException("HTTP " + response.code());
                }
            }
        } catch (IOException e) {
            wireError = e;
        }

        // 某些端点只接受 POST application/dns-message。
        try {
            Request request = new Request.Builder()
                    .url(endpoint)
                    .header("Accept", "application/dns-message")
                    .header("User-Agent", BangumiHttpClientProvider.userAgent())
                    .post(RequestBody.create(query, MediaType.parse("application/dns-message")))
                    .build();
            try (Response response = dohClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    Bundle parsed = parseWireResponse(response.body().bytes());
                    if (parsed != null) {
                        return new Bundle(parsed.echConfigList, parsed.ipv4Hints, endpoint);
                    }
                }
            }
        } catch (IOException ignored) {
            // 继续尝试 JSON API。
        }

        // 兼容只实现 dns-json 的端点（如 AliDNS /resolve）。
        String jsonUrl = endpoint + separator + "name=" + ECH_CONFIG_HOST + "&type=HTTPS";
        Request request = new Request.Builder()
                .url(jsonUrl)
                .header("Accept", "application/dns-json")
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .get()
                .build();
        try (Response response = dohClient.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException(wireError.getMessage() + "; JSON 回退 HTTP " + response.code());
            }
            String body = response.body().string();
            Bundle parsed = parseJsonResponse(body);
            if (parsed == null) {
                throw new IOException(wireError.getMessage() + "; JSON 响应中没有 ech 字段");
            }
            return new Bundle(parsed.echConfigList, parsed.ipv4Hints, endpoint);
        }
    }

    // ==================== DNS wire 解析 ====================

    static byte[] buildHttpsQuery(String hostname) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU16(out, 0x1234); // ID
        writeU16(out, 0x0100); // RD
        writeU16(out, 1);      // QDCOUNT
        writeU16(out, 0);
        writeU16(out, 0);
        writeU16(out, 0);
        for (String label : hostname.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
        writeU16(out, 65); // HTTPS
        writeU16(out, 1);  // IN
        return out.toByteArray();
    }

    /**
     * 解析 RFC 8484 响应，返回 ECHConfigList 与 ipv4hint。没有 ECH 时返回 null。
     */
    static Bundle parseWireResponse(byte[] data) throws IOException {
        if (data == null || data.length < 12) {
            throw new IOException("DNS 响应过短");
        }
        int qdCount = u16(data, 4);
        int anCount = u16(data, 6);
        int offset = 12;
        for (int i = 0; i < qdCount; i++) {
            offset = skipName(data, offset);
            if (offset + 4 > data.length) {
                throw new IOException("DNS question 越界");
            }
            offset += 4;
        }
        byte[] ech = null;
        Set<String> hints = new LinkedHashSet<>();
        for (int i = 0; i < anCount; i++) {
            offset = skipName(data, offset);
            if (offset + 10 > data.length) {
                throw new IOException("DNS answer 越界");
            }
            int type = u16(data, offset);
            int rdLength = u16(data, offset + 8);
            offset += 10;
            if (offset + rdLength > data.length) {
                throw new IOException("DNS rdata 越界");
            }
            if (type == 65) {
                SvcHttps parsed = parseSvcParams(data, offset, rdLength);
                if (parsed.ech != null && ech == null) {
                    ech = parsed.ech;
                }
                hints.addAll(parsed.ipv4Hints);
            }
            offset += rdLength;
        }
        if (ech == null) {
            return null;
        }
        return new Bundle(ech, new ArrayList<>(hints), null);
    }

    private static SvcHttps parseSvcParams(byte[] data, int start, int length) throws IOException {
        int end = start + length;
        if (length < 3) {
            return new SvcHttps(null, List.of());
        }
        // priority(2) + targetName + SvcParams
        int offset = skipName(data, start + 2);
        byte[] ech = null;
        List<String> hints = new ArrayList<>();
        while (offset + 4 <= end) {
            int key = u16(data, offset);
            int len = u16(data, offset + 2);
            offset += 4;
            if (offset + len > end) {
                break;
            }
            if (key == 5) { // ech
                ech = new byte[len];
                System.arraycopy(data, offset, ech, 0, len);
            } else if (key == 4 && len % 4 == 0) { // ipv4hint
                for (int i = 0; i < len; i += 4) {
                    hints.add((data[offset + i] & 0xff) + "."
                            + (data[offset + i + 1] & 0xff) + "."
                            + (data[offset + i + 2] & 0xff) + "."
                            + (data[offset + i + 3] & 0xff));
                }
            }
            offset += len;
        }
        return new SvcHttps(ech, hints);
    }

    // ==================== DNS JSON 回退解析 ====================

    static Bundle parseJsonResponse(String json) throws IOException {
        JsonNode root = new ObjectMapper().readTree(json);
        if (root.path("Status").asInt(0) != 0) {
            throw new IOException("DoH JSON Status=" + root.path("Status").asInt());
        }
        byte[] ech = null;
        Set<String> hints = new LinkedHashSet<>();
        for (JsonNode answer : root.path("Answer")) {
            if (answer.path("type").asInt() != 65) {
                continue;
            }
            String data = answer.path("data").asText("");
            Matcher m = ECH_PARAM.matcher(data);
            if (m.find() && ech == null) {
                ech = Base64.getDecoder().decode(m.group(1));
            }
            Matcher h = IPV4HINT_PARAM.matcher(data);
            if (h.find()) {
                for (String ip : h.group(1).split(",")) {
                    if (StringUtils.hasText(ip)) {
                        hints.add(ip.trim());
                    }
                }
            }
        }
        if (ech == null) {
            return null;
        }
        return new Bundle(ech, new ArrayList<>(hints), null);
    }

    // ==================== 工具 ====================

    public static List<String> normalizeEndpoints(List<String> raw) {
        List<String> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        for (String item : raw) {
            if (!StringUtils.hasText(item)) {
                continue;
            }
            String url = item.trim();
            if (url.startsWith("//")) {
                url = "https:" + url;
            } else if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "https://" + url;
                if (!url.contains("/dns-query") && !url.contains("/resolve")) {
                    url = url + "/dns-query";
                }
            }
            if (!result.contains(url)) {
                result.add(url);
            }
        }
        return result;
    }

    private static int skipName(byte[] data, int offset) throws IOException {
        int guard = 0;
        while (offset < data.length && guard++ < 256) {
            int len = data[offset] & 0xff;
            if (len == 0) {
                return offset + 1;
            }
            if ((len & 0xc0) == 0xc0) {
                if (offset + 1 >= data.length) {
                    throw new IOException("DNS 名称指针越界");
                }
                return offset + 2;
            }
            if (len > 63) {
                throw new IOException("DNS 标签长度非法: " + len);
            }
            offset += 1 + len;
        }
        throw new IOException("DNS 名称解析越界");
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xff) << 8) | (data[offset + 1] & 0xff);
    }

    private static void writeU16(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xff);
        out.write(value & 0xff);
    }

    private record SvcHttps(byte[] ech, List<String> ipv4Hints) {
    }

    private record Cached(String key, Bundle bundle, long expiresAt, String error) {
    }

    /**
     * ECH 配置包。
     */
    public static final class Bundle {
        private final byte[] echConfigList;
        private final List<String> ipv4Hints;
        private final String dohEndpoint;

        public Bundle(byte[] echConfigList, List<String> ipv4Hints, String dohEndpoint) {
            this.echConfigList = echConfigList == null ? new byte[0] : echConfigList.clone();
            this.ipv4Hints = ipv4Hints == null ? List.of() : List.copyOf(ipv4Hints);
            this.dohEndpoint = dohEndpoint;
        }

        public byte[] echConfigList() {
            return echConfigList.clone();
        }

        public List<String> ipv4Hints() {
            return ipv4Hints;
        }

        public String dohEndpoint() {
            return dohEndpoint;
        }

        public String hex() {
            StringBuilder sb = new StringBuilder(echConfigList.length * 2);
            for (byte b : echConfigList) {
                sb.append(String.format(Locale.ROOT, "%02x", b));
            }
            return sb.toString();
        }
    }
}

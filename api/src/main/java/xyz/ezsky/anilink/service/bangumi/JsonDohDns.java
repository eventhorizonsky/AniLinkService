package xyz.ezsky.anilink.service.bangumi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.log4j.Log4j2;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 基于 JSON DoH 接口的 {@link Dns} 实现，用于绕开被污染的本地 DNS。
 *
 * <p>只接管 Bangumi 相关域名（{@link #TARGETS}），其它域名原样交给系统 DNS，
 * 因此不会影响弹弹、版本检查、RSS 等其它出站请求。</p>
 *
 * <p>实现要点：
 * <ul>
 *   <li><b>零新增依赖</b>：直接请求 RFC 8484 的 JSON 变体
 *       （{@code GET <endpoint>?name=host&type=A}，响应 {@code Accept: application/dns-json}），
 *       Cloudflare / Google / AliDNS / doh.pub / Quad9 均支持；</li>
 *   <li><b>主备端点</b>：按配置顺序逐个尝试，任一成功即返回；</li>
 *   <li><b>bootstrap IP</b>：DoH 端点自身也常常需要解析，可在配置里显式指定
 *       {@code host=ip} 直连，避免"解析 DoH 服务器"这一步重新落回被污染的 DNS；</li>
 *   <li><b>TTL 缓存</b>：取响应中的最小 TTL 并夹在 [60s, 1800s]，过期后重新解析；</li>
 *   <li><b>并发去重</b>：同一域名的并发请求合并为一次查询；</li>
 *   <li><b>兜底</b>：所有端点都失败时回落系统 DNS 并打 WARN —— 宁可继续尝试，也不要让整站失效。</li>
 * </ul>
 */
@Log4j2
public class JsonDohDns implements Dns {

    /** 只对这些域名走 DoH（含子域）；其余一律系统 DNS。 */
    public static final List<String> TARGETS = List.of(
            "bgm.tv",
            "chii.in",
            "lain.bgm.tv",
            "next.bgm.tv",
            "api.bgm.tv"
    );

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A 记录 */
    private static final int TYPE_A = 1;
    /** AAAA 记录 */
    private static final int TYPE_AAAA = 28;

    private static final long MIN_TTL_SECONDS = 60L;
    private static final long MAX_TTL_SECONDS = 1800L;
    /** 单次 DoH 查询的整体超时 */
    private static final long QUERY_TIMEOUT_MS = 5000L;

    /**
     * Cloudflare IPv4 网段（Bangumi 当前托管在 Cloudflare 上）。
     *
     * <p>仅用于**诊断提示**：若某个 DoH 端点返回的 IP 落在全部网段之外，
     * 说明该端点的解析结果可疑（很可能是污染），值得提醒用户换端点。
     * <b>运行时不据此拦截</b> —— 避免 Bangumi 将来迁出 Cloudflare 时误伤。</p>
     */
    private static final long[][] CLOUDFLARE_CIDRS = {
            {cidr("104.16.0.0", 13), 13},
            {cidr("104.24.0.0", 14), 14},
            {cidr("172.64.0.0", 13), 13},
            {cidr("131.0.72.0", 22), 22},
            {cidr("162.158.0.0", 15), 15},
            {cidr("190.93.240.0", 20), 20},
            {cidr("188.114.96.0", 20), 20},
            {cidr("197.234.240.0", 22), 22},
            {cidr("198.41.128.0", 17), 17},
            {cidr("173.245.48.0", 20), 20},
            {cidr("103.21.244.0", 22), 22},
            {cidr("103.22.200.0", 22), 22},
            {cidr("103.31.4.0", 22), 22},
            {cidr("141.101.64.0", 18), 18},
            {cidr("108.162.192.0", 18), 18},
            {cidr("104.26.0.0", 16), 16},
            {cidr("172.67.0.0", 16), 16}
    };

    /** 把 IPv4 字面量转成无符号 32 位整数；非法返回 -1。 */
    private static long cidr(String literal, int prefix) {
        String[] parts = literal.split("\\.");
        if (parts.length != 4) {
            return -1;
        }
        long value = 0;
        for (String part : parts) {
            try {
                value = (value << 8) | (Integer.parseInt(part) & 0xFFL);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return value;
    }

    /**
     * 判断某 IPv4 地址是否属于 Cloudflare 网段。
     *
     * @return true/false；非 IPv4 字面量（含 IPv6）返回 false
     */
    public static boolean isCloudflareIpv4(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String value = ip.trim();
        if (value.indexOf(':') >= 0) {
            // IPv6：不做判断（Bangumi 主要走 IPv4，IPv6 结果不参与可信度评估）
            return false;
        }
        long addr = cidr(value, 0);
        if (addr < 0) {
            return false;
        }
        for (long[] entry : CLOUDFLARE_CIDRS) {
            long net = entry[0];
            int prefix = (int) entry[1];
            if (net < 0) {
                continue;
            }
            long mask = prefix >= 32 ? 0xFFFFFFFFL : ((0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL);
            if ((addr & mask) == (net & mask)) {
                return true;
            }
        }
        return false;
    }

    private final List<String> endpoints;
    private final OkHttpClient dohClient;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<List<InetAddress>>> inflight = new ConcurrentHashMap<>();

    public JsonDohDns(List<String> endpoints, List<String> bootstrapIpSpecs) {
        this.endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        this.dohClient = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .dns(bootstrapDns(bootstrapIpSpecs))
                .build();
    }

    /** 供诊断使用：当前配置的端点。 */
    public List<String> getEndpoints() {
        return endpoints;
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        if (hostname == null || hostname.isBlank()) {
            return Dns.SYSTEM.lookup(hostname);
        }
        String host = hostname.trim().toLowerCase(Locale.ROOT);
        if (!isTarget(host)) {
            return Dns.SYSTEM.lookup(host);
        }

        CacheEntry cached = cache.get(host);
        if (cached != null && !cached.isExpired()) {
            return cached.addresses;
        }

        // 并发去重：同域名同时只发一次查询，其余线程等待同一个 future
        CompletableFuture<List<InetAddress>> mine = new CompletableFuture<>();
        CompletableFuture<List<InetAddress>> existing = inflight.putIfAbsent(host, mine);
        if (existing != null) {
            return awaitInflight(existing, host);
        }

        try {
            List<InetAddress> resolved = resolve(host);
            mine.complete(resolved);
            return resolved;
        } catch (Exception e) {
            mine.completeExceptionally(e);
            log.warn("DoH 解析 {} 失败，回落系统 DNS：{}", host, e.getMessage());
            return Dns.SYSTEM.lookup(host);
        } finally {
            inflight.remove(host, mine);
        }
    }

    private List<InetAddress> awaitInflight(CompletableFuture<List<InetAddress>> future, String host)
            throws UnknownHostException {
        try {
            return future.get(QUERY_TIMEOUT_MS + 1000L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UnknownHostException("DoH 解析被中断: " + host);
        } catch (ExecutionException | TimeoutException e) {
            throw new UnknownHostException("DoH 解析失败: " + host + " (" + e.getMessage() + ")");
        }
    }

    /**
     * 依次尝试各端点解析域名。任一端点返回有效记录即写入缓存并返回。
     */
    private List<InetAddress> resolve(String host) throws IOException {
        if (endpoints.isEmpty()) {
            throw new IOException("未配置 DoH 端点");
        }
        List<String> errors = new ArrayList<>(endpoints.size());
        for (String endpoint : endpoints) {
            try {
                DoHAnswer answer = queryEndpoint(endpoint, host);
                if (answer == null || answer.addresses.isEmpty()) {
                    errors.add(endpoint + " → 无记录");
                    continue;
                }
                cache.put(host, new CacheEntry(answer.addresses, answer.ttlSeconds));
                log.debug("DoH 解析 {} -> {}（{}，TTL {}s）", host, answer.addresses, endpoint, answer.ttlSeconds);
                return answer.addresses;
            } catch (Exception e) {
                errors.add(endpoint + " → " + e.getMessage());
            }
        }
        throw new IOException(String.join("; ", errors));
    }

    /**
     * 查询单个端点。返回 null 表示该端点明确表示"域名不存在"。
     */
    private DoHAnswer queryEndpoint(String endpoint, String host) throws IOException {
        List<InetAddress> addresses = new ArrayList<>(4);
        long ttl = Long.MAX_VALUE;
        boolean anySuccess = false;

        // A + AAAA 两次查询；AAAA 失败不算致命（很多环境没有 IPv6 出口）
        DoHAnswer v4 = queryType(endpoint, host, TYPE_A);
        if (v4 != null) {
            anySuccess = true;
            addresses.addAll(v4.addresses);
            ttl = Math.min(ttl, v4.ttlSeconds);
        }
        try {
            DoHAnswer v6 = queryType(endpoint, host, TYPE_AAAA);
            if (v6 != null && !v6.addresses.isEmpty()) {
                anySuccess = true;
                addresses.addAll(v6.addresses);
                ttl = Math.min(ttl, v6.ttlSeconds);
            }
        } catch (IOException ignored) {
            // AAAA 失败可忽略
        }

        if (!anySuccess) {
            return null;
        }
        if (addresses.isEmpty()) {
            return new DoHAnswer(List.of(), clampTtl(ttl));
        }
        return new DoHAnswer(dedupe(addresses), clampTtl(ttl));
    }

    private DoHAnswer queryType(String endpoint, String host, int type) throws IOException {
        HttpUrl base = HttpUrl.parse(endpoint);
        if (base == null) {
            throw new IOException("DoH 端点地址非法: " + endpoint);
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("name", host)
                .addQueryParameter("type", String.valueOf(type))
                .build();

        Request request = new Request.Builder()
                .url(url)
                .header("Accept", "application/dns-json")
                .header("User-Agent", "AniLinkService/1.0")
                .get()
                .build();

        try (Response response = dohClient.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("HTTP " + response.code());
            }
            JsonNode root = MAPPER.readTree(response.body().string());
            int status = root.path("Status").asInt(0);
            if (status != 0) {
                // NXDOMAIN 等：明确失败，交给上层换端点或回落
                throw new IOException("DNS Status " + status);
            }
            JsonNode answer = root.get("Answer");
            if (answer == null || !answer.isArray() || answer.isEmpty()) {
                return new DoHAnswer(List.of(), MAX_TTL_SECONDS);
            }
            List<InetAddress> result = new ArrayList<>(answer.size());
            long minTtl = Long.MAX_VALUE;
            for (JsonNode record : answer) {
                int recordType = record.path("type").asInt(0);
                if (recordType != type) {
                    // CNAME 等中间记录跳过
                    continue;
                }
                String data = record.path("data").asText("");
                if (data.isBlank()) {
                    continue;
                }
                try {
                    // 传 IP 字面量给 getByName 不会触发 DNS 查询
                    result.add(InetAddress.getByName(data));
                    minTtl = Math.min(minTtl, record.path("TTL").asLong(MAX_TTL_SECONDS));
                } catch (Exception e) {
                    log.debug("DoH 记录无法解析为 IP：{}（{}）", data, e.getMessage());
                }
            }
            return new DoHAnswer(result, clampTtl(minTtl));
        }
    }

    private static long clampTtl(long ttl) {
        if (ttl <= 0 || ttl == Long.MAX_VALUE) {
            return MAX_TTL_SECONDS;
        }
        return Math.max(MIN_TTL_SECONDS, Math.min(MAX_TTL_SECONDS, ttl));
    }

    private static List<InetAddress> dedupe(List<InetAddress> addresses) {
        Set<String> seen = new LinkedHashSet<>();
        List<InetAddress> out = new ArrayList<>(addresses.size());
        for (InetAddress address : addresses) {
            if (seen.add(address.getHostAddress())) {
                out.add(address);
            }
        }
        return out;
    }

    /** 域名是否属于要接管的 Bangumi 域（精确或子域）。 */
    public static boolean isTarget(String hostname) {
        if (hostname == null) {
            return false;
        }
        String host = hostname.toLowerCase(Locale.ROOT);
        for (String target : TARGETS) {
            if (host.equals(target) || host.endsWith("." + target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 构建 DoH 客户端自身的 Dns：命中 bootstrap 表则直连指定 IP，否则系统 DNS。
     *
     * <p>bootstrap 规格形如 {@code cloudflare-dns.com=1.1.1.1,1.0.0.1}，
     * 也接受纯 IP 列表（此时视为不按域名绑定，不做处理）。</p>
     */
    private static Dns bootstrapDns(List<String> specs) {
        Map<String, List<InetAddress>> mapping = new LinkedHashMap<>();
        if (specs != null) {
            for (String spec : specs) {
                if (spec == null || spec.isBlank()) {
                    continue;
                }
                String s = spec.trim();
                int eq = s.indexOf('=');
                if (eq <= 0) {
                    // 纯 IP：无法绑定域名，忽略（仅作提示用途）
                    log.debug("DoH bootstrap 项需为 host=ip 形式，已忽略：{}", s);
                    continue;
                }
                String host = s.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                List<InetAddress> ips = new ArrayList<>();
                for (String ip : s.substring(eq + 1).split(",")) {
                    String v = ip.trim();
                    if (v.isEmpty()) {
                        continue;
                    }
                    try {
                        ips.add(InetAddress.getByName(v));
                    } catch (Exception e) {
                        log.warn("DoH bootstrap IP 非法：{}", v);
                    }
                }
                if (!host.isEmpty() && !ips.isEmpty()) {
                    mapping.put(host, ips);
                }
            }
        }
        if (mapping.isEmpty()) {
            return Dns.SYSTEM;
        }
        return hostname -> {
            List<InetAddress> pinned = mapping.get(hostname == null ? "" : hostname.toLowerCase(Locale.ROOT));
            return pinned != null ? pinned : Dns.SYSTEM.lookup(hostname);
        };
    }

    private static final class CacheEntry {
        private final List<InetAddress> addresses;
        private final long expiresAtMillis;

        private CacheEntry(List<InetAddress> addresses, long ttlSeconds) {
            this.addresses = Collections.unmodifiableList(new ArrayList<>(addresses));
            this.expiresAtMillis = System.currentTimeMillis() + ttlSeconds * 1000L;
        }

        private boolean isExpired() {
            return System.currentTimeMillis() >= expiresAtMillis;
        }
    }

    /** 单个端点一次解析的结果。 */
    private static final class DoHAnswer {
        private final List<InetAddress> addresses;
        private final long ttlSeconds;

        private DoHAnswer(List<InetAddress> addresses, long ttlSeconds) {
            this.addresses = addresses;
            this.ttlSeconds = ttlSeconds;
        }
    }
}

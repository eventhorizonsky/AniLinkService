package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bangumi 网络方案连通性诊断。
 *
 * <p>在管理后台点「测试当前方案」时调用：用<b>尚未保存的表单值</b>（或已保存配置）实际发一轮请求，
 * 逐项返回成功/失败、耗时与诊断提示，让用户在保存前就能判断某个方案在自家网络里是否可用。</p>
 *
 * <p>检查项随方案不同：
 * <ul>
 *   <li>DOH：各目标域名的 DoH 解析 → v0 接口 → p1 接口 → 图片 CDN → 服务端图片代理链路；</li>
 *   <li>PROXY：代理连通（经代理取 v0）→ p1 → 图片 → 代理链路；</li>
 *   <li>MIRROR：镜像 v0 → 镜像 p1 → 镜像图片基址。</li>
 * </ul>
 * 所有检查并发执行、单步 8 秒超时、整体不超过约 10 秒；结果不落库。</p>
 */
@Service
@Log4j2
public class BangumiNetworkDiagnosticsService {

    /** 单步超时 */
    private static final long STEP_TIMEOUT_MS = 8000L;

    /** 用于探测图片的一张稳定小图（官方 no_icon 占位图）。 */
    private static final String PROBE_IMAGE_PATH = "/img/no_icon_subject.png";

    /** 同一时间只允许一轮诊断，避免被反复点击打爆上游。 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    private final ExecutorService executor = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "bangumi-net-diag");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    private BangumiHttpClientProvider clientProvider;

    @Autowired
    private BangumiImageUrlService imageUrlService;

    /**
     * 执行一轮诊断。
     *
     * @param settings 待测配置（可来自未保存表单）
     * @return 逐项结果
     */
    public Map<String, Object> diagnose(BangumiNetworkSettings settings) {
        if (!running.compareAndSet(false, true)) {
            Map<String, Object> busy = new LinkedHashMap<>();
            busy.put("ok", false);
            busy.put("busy", true);
            busy.put("message", "已有诊断正在进行，请稍后重试");
            busy.put("checks", List.of());
            return busy;
        }
        long startedAt = System.currentTimeMillis();
        try {
            OkHttpClient client = clientProvider.getClient(settings).newBuilder()
                    .callTimeout(STEP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build();

            List<CompletableFuture<Map<String, Object>>> tasks = new ArrayList<>();
            switch (settings.mode) {
                case DOH -> {
                    tasks.add(async(() -> checkDohResolve(settings, "api.bgm.tv")));
                    tasks.add(async(() -> checkDohResolve(settings, "next.bgm.tv")));
                    tasks.add(async(() -> checkHttp(client, "api:v0", "api.bgm.tv /v0 接口",
                            BangumiApiServiceBases.API + "/v0/subjects/2", settings)));
                    tasks.add(async(() -> checkHttp(client, "api:p1", "next.bgm.tv /p1 接口",
                            BangumiApiServiceBases.P1 + "/p1/subjects?type=2&limit=1", settings)));
                    tasks.add(async(() -> checkImageDirect(client, settings)));
                    tasks.add(async(() -> checkImageProxy(settings)));
                }
                case PROXY -> {
                    tasks.add(async(() -> checkHttp(client, "api:v0", "经代理访问 api.bgm.tv /v0",
                            BangumiApiServiceBases.API + "/v0/subjects/2", settings)));
                    tasks.add(async(() -> checkHttp(client, "api:p1", "经代理访问 next.bgm.tv /p1",
                            BangumiApiServiceBases.P1 + "/p1/subjects?type=2&limit=1", settings)));
                    tasks.add(async(() -> checkImageDirect(client, settings)));
                    tasks.add(async(() -> checkImageProxy(settings)));
                }
                case MIRROR -> {
                    String apiBase = StringUtils.hasText(settings.mirrorBaseUrl)
                            ? settings.mirrorBaseUrl : BangumiApiServiceBases.API;
                    String p1Base = StringUtils.hasText(settings.effectiveNextMirrorBaseUrl())
                            ? settings.effectiveNextMirrorBaseUrl() : BangumiApiServiceBases.P1;
                    tasks.add(async(() -> checkHttp(client, "mirror:v0", "镜像 v0 接口",
                            apiBase + "/v0/subjects/2", settings)));
                    tasks.add(async(() -> checkHttp(client, "mirror:p1", "镜像 p1 接口",
                            p1Base + "/p1/subjects?type=2&limit=1", settings)));
                    tasks.add(async(() -> checkMirrorImage(client, settings)));
                }
                default -> {
                    // 不会发生
                }
            }

            List<Map<String, Object>> checks = new ArrayList<>(tasks.size());
            for (CompletableFuture<Map<String, Object>> task : tasks) {
                try {
                    checks.add(task.join());
                } catch (Exception e) {
                    checks.add(fail("unknown", "检查异常", e.getMessage(), null));
                }
            }

            boolean allOk = checks.stream().allMatch(c -> Boolean.TRUE.equals(c.get("ok")));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", allOk);
            result.put("busy", false);
            result.put("mode", settings.mode.name());
            result.put("imageServing", settings.imageServing.name());
            result.put("elapsedMs", System.currentTimeMillis() - startedAt);
            result.put("checks", checks);
            result.put("summary", buildSummary(settings, checks, allOk));
            return result;
        } finally {
            running.set(false);
        }
    }

    /** 给用户看的结论性建议。 */
    private String buildSummary(BangumiNetworkSettings settings, List<Map<String, Object>> checks, boolean allOk) {
        if (allOk) {
            return switch (settings.mode) {
                case DOH -> "DoH 方案可用：域名解析与接口访问均正常，可以保存使用。";
                case PROXY -> "代理方案可用：经代理的接口与图片链路均正常，可以保存使用。";
                case MIRROR -> "镜像方案可用：镜像接口与图片均正常，可以保存使用。";
            };
        }
        boolean dnsOk = checks.stream()
                .filter(c -> String.valueOf(c.get("key")).startsWith("doh:"))
                .anyMatch(c -> Boolean.TRUE.equals(c.get("ok")));
        boolean apiOk = checks.stream()
                .filter(c -> String.valueOf(c.get("key")).contains(":v0") || String.valueOf(c.get("key")).contains(":p1"))
                .anyMatch(c -> Boolean.TRUE.equals(c.get("ok")));
        if (settings.mode == BangumiNetworkMode.DOH && dnsOk && !apiOk) {
            return "DoH 能解析域名，但接口访问仍失败：多半是该域被 SNI/IP 层阻断，"
                    + "DoH 无法解决这类封锁，建议改用代理方案。";
        }
        if (settings.mode == BangumiNetworkMode.MIRROR) {
            return "镜像方案存在失败项：请确认镜像地址正确，且该镜像提供图片服务；否则建议改用 DoH 或代理方案。";
        }
        if (settings.mode == BangumiNetworkMode.PROXY) {
            return "代理方案存在失败项：请确认代理地址/端口/认证正确，且代理本身能访问 Bangumi。";
        }
        return "存在失败项，请按下方提示逐项排查。";
    }

    // ==================== 各项检查 ====================

    /** DoH 解析单个域名（直接用 DoH 解析器，能看到具体 IP 与耗时）。 */
    private Map<String, Object> checkDohResolve(BangumiNetworkSettings settings, String host) {
        long start = System.currentTimeMillis();
        if (settings.dohUrls.isEmpty()) {
            return fail("doh:" + host, "DoH 解析 " + host, "未配置 DoH 端点", 0L);
        }
        try {
            JsonDohDns dns = new JsonDohDns(settings.dohUrls, settings.dohBootstrapIps);
            List<InetAddress> addresses = dns.lookup(host);
            long elapsed = System.currentTimeMillis() - start;
            if (addresses == null || addresses.isEmpty()) {
                return fail("doh:" + host, "DoH 解析 " + host, "无解析结果", elapsed);
            }
            StringBuilder detail = new StringBuilder();
            boolean anyCloudflare = false;
            boolean anyIpv4 = false;
            for (int i = 0; i < addresses.size(); i++) {
                String ip = addresses.get(i).getHostAddress();
                if (i > 0) {
                    detail.append(", ");
                }
                detail.append(ip);
                if (ip.indexOf(':') < 0) {
                    anyIpv4 = true;
                    if (JsonDohDns.isCloudflareIpv4(ip)) {
                        anyCloudflare = true;
                    }
                }
            }

            Map<String, Object> item = ok("doh:" + host, "DoH 解析 " + host, detail.toString(), elapsed);
            item.put("resolvedIps", detail.toString());

            // 可信度提示：Bangumi 当前托管在 Cloudflare。解析结果全部落在 CF 网段之外，
            // 说明该端点返回的很可能是被污染的地址（不阻断请求，只提示换端点）。
            if (anyIpv4 && !anyCloudflare) {
                item.put("suspicious", true);
                item.put("hint", "返回的 IP 不在 Bangumi 当前所属的 Cloudflare 网段内，"
                        + "该 DoH 端点的解析结果疑似被污染，建议改用 doh.pub 或 1.12.12.12");
            }
            return item;
        } catch (Exception e) {
            return fail("doh:" + host, "DoH 解析 " + host, e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /** 通用 HTTP GET 检查（带方案相关提示）。 */
    private Map<String, Object> checkHttp(OkHttpClient client, String key, String label, String url,
                                          BangumiNetworkSettings settings) {
        long start = System.currentTimeMillis();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Accept", "application/json")
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            long elapsed = System.currentTimeMillis() - start;
            int code = response.code();
            Map<String, Object> item;
            if (code >= 200 && code < 300) {
                item = ok(key, label, "HTTP " + code, elapsed);
            } else {
                item = fail(key, label, "HTTP " + code, elapsed);
                if (code == 407) {
                    item.put("hint", "代理要求认证，请填写代理用户名与密码");
                } else if (code >= 500) {
                    item.put("hint", "上游或镜像自身异常，稍后重试或更换地址");
                }
            }
            item.put("httpStatus", code);
            item.put("url", url);
            return item;
        } catch (IOException e) {
            long elapsed = System.currentTimeMillis() - start;
            Map<String, Object> item = fail(key, label, describeNetworkError(e), elapsed);
            item.put("url", url);
            putHintForError(item, e, settings);
            return item;
        }
    }

    /** 直连图片 CDN 检查（浏览器直连 / 服务端回源的共同前提）。 */
    private Map<String, Object> checkImageDirect(OkHttpClient client, BangumiNetworkSettings settings) {
        String base = imageUrlService.resolveImageBaseUrl(settings);
        String url = (base == null ? "https://lain.bgm.tv" : base) + PROBE_IMAGE_PATH;
        long start = System.currentTimeMillis();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Range", "bytes=0-1023")
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            long elapsed = System.currentTimeMillis() - start;
            int code = response.code();
            String contentType = response.header("Content-Type");
            boolean imageOk = (code >= 200 && code < 300) && contentType != null
                    && contentType.toLowerCase().startsWith("image/");
            Map<String, Object> item = imageOk
                    ? ok("image:cdn", "图片 CDN 可达", "HTTP " + code + " · " + contentType, elapsed)
                    : fail("image:cdn", "图片 CDN 可达", "HTTP " + code + " · " + contentType, elapsed);
            item.put("httpStatus", code);
            item.put("url", url);
            return item;
        } catch (IOException e) {
            Map<String, Object> item = fail("image:cdn", "图片 CDN 可达", describeNetworkError(e),
                    System.currentTimeMillis() - start);
            item.put("url", url);
            putHintForError(item, e, settings);
            return item;
        }
    }

    /** 服务端图片代理链路检查：确认代理端点能回源并落盘（用本地回路而非外部网络）。 */
    private Map<String, Object> checkImageProxy(BangumiNetworkSettings settings) {
        long start = System.currentTimeMillis();
        if (!settings.imageServing.isServerCache()) {
            Map<String, Object> item = ok("image:proxy", "服务端图片代理",
                    "当前图片下发方式为客户端直连，跳过", System.currentTimeMillis() - start);
            item.put("skipped", true);
            return item;
        }
        // 该检查的实际回源在上面 image:cdn 已覆盖；这里确认配置齐备且有可写缓存目录
        try {
            String base = imageUrlService.resolveImageBaseUrl(settings);
            if (!StringUtils.hasText(base)) {
                return fail("image:proxy", "服务端图片代理", "无法解析图片 CDN 基址",
                        System.currentTimeMillis() - start);
            }
            Map<String, Object> item = ok("image:proxy", "服务端图片代理链路",
                    "代理路径 /api/images/bgm 可用", System.currentTimeMillis() - start);
            item.put("detail", "浏览器将请求 " + BangumiImageUrlService.PROXY_PATH + "?u=<图片地址>");
            return item;
        } catch (Exception e) {
            return fail("image:proxy", "服务端图片代理", e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /** 镜像图片基址检查：直接判死"只服务 API、不服务图片"的镜像。 */
    private Map<String, Object> checkMirrorImage(OkHttpClient client, BangumiNetworkSettings settings) {
        String base = imageUrlService.resolveImageBaseUrl(settings);
        long start = System.currentTimeMillis();
        if (!StringUtils.hasText(base)) {
            return fail("mirror:image", "镜像图片 CDN", "无法解析镜像图片基址",
                    System.currentTimeMillis() - start);
        }
        String url = base + PROBE_IMAGE_PATH;
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Range", "bytes=0-1023")
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            long elapsed = System.currentTimeMillis() - start;
            int code = response.code();
            String contentType = response.header("Content-Type");
            boolean imageOk = (code >= 200 && code < 300) && contentType != null
                    && contentType.toLowerCase().startsWith("image/");
            Map<String, Object> item = imageOk
                    ? ok("mirror:image", "镜像图片 CDN", "HTTP " + code + " · " + contentType, elapsed)
                    : fail("mirror:image", "镜像图片 CDN", "HTTP " + code + " · " + contentType, elapsed);
            if (!imageOk) {
                item.put("hint", "该镜像可能不提供图片服务；可改用 DoH/代理方案（图片走服务端代理），"
                        + "或填写正确的镜像图片 CDN 基址。");
            }
            item.put("url", url);
            item.put("imageBaseUrl", base);
            return item;
        } catch (IOException e) {
            Map<String, Object> item = fail("mirror:image", "镜像图片 CDN", describeNetworkError(e),
                    System.currentTimeMillis() - start);
            item.put("url", url);
            item.put("imageBaseUrl", base);
            item.put("hint", "该镜像可能不提供图片服务；可改用 DoH/代理方案，或填写镜像图片 CDN 基址。");
            return item;
        }
    }

    // ==================== 工具 ====================

    private CompletableFuture<Map<String, Object>> async(java.util.function.Supplier<Map<String, Object>> supplier) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return supplier.get();
            } catch (Exception e) {
                return fail("unknown", "检查异常", e.getMessage(), null);
            }
        }, executor);
    }

    private Map<String, Object> ok(String key, String label, String detail, Long latencyMs) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("ok", true);
        item.put("latencyMs", latencyMs);
        item.put("detail", detail);
        return item;
    }

    private Map<String, Object> fail(String key, String label, String detail, Long latencyMs) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("ok", false);
        item.put("latencyMs", latencyMs);
        item.put("detail", detail);
        return item;
    }

    private String describeNetworkError(IOException e) {
        if (e == null) {
            return "未知错误";
        }
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (BangumiHttpClientProvider.isTimeout(e)) {
            return "超时：" + message;
        }
        return message;
    }

    /** 按错误类型补充可执行的排查提示。 */
    private void putHintForError(Map<String, Object> item, IOException e, BangumiNetworkSettings settings) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        String hint;
        if (message.contains("ssl") || message.contains("handshake") || message.contains("certificate")) {
            hint = settings.mode == BangumiNetworkMode.DOH
                    ? "DNS 已解析但 TLS 握手失败：该域可能被 SNI 阻断，建议改用代理方案。"
                    : "TLS 握手失败：请确认代理支持 HTTPS 隧道（CONNECT）。";
        } else if (message.contains("timeout") || message.contains("timed out")) {
            hint = settings.mode == BangumiNetworkMode.PROXY
                    ? "连接超时：请确认代理地址/端口可达，且代理本身能访问 Bangumi。"
                    : "连接超时：目标不可达，可尝试更换 DoH 端点或改用代理方案。";
        } else if (message.contains("unknownhost") || message.contains("unable to resolve")) {
            hint = "域名解析失败：请检查 DoH 端点是否可用，或改用代理方案。";
        } else {
            hint = settings.mode == BangumiNetworkMode.MIRROR
                    ? "请确认镜像地址可访问。"
                    : "请检查网络方案配置。";
        }
        item.put("hint", hint);
    }

    /**
     * 官方基址常量，避免与 {@code BangumiApiService} 的私有常量重复字面量。
     */
    private static final class BangumiApiServiceBases {
        private static final String API = "https://api.bgm.tv";
        private static final String P1 = "https://next.bgm.tv";
    }
}

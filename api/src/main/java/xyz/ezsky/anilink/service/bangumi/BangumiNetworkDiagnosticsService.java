package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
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
 *   <li>ECH：从 DoH 获取 cloudflare-ech.com 的 ECHConfigList → 真实 TLS 1.3 + ECH 握手并访问
 *       v0 / p1 / 图片 CDN → 服务端图片代理缓存目录；</li>
 *   <li>PROXY：经代理访问 v0 / p1 / 图片 → 缓存目录；</li>
 *   <li>MIRROR：镜像 v0 / p1 → 镜像图片基址。</li>
 * </ul>
 * 所有检查并发执行、单步 15 秒超时；结果不落库。</p>
 */
@Service
@Log4j2
public class BangumiNetworkDiagnosticsService {

    private static final long STEP_TIMEOUT_MS = 15000L;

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

    @Autowired
    private BangumiEchTransport echTransport;

    @Autowired
    private BangumiImageCacheService imageCacheService;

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
            OkHttpClient client = settings.mode == BangumiNetworkMode.ECH
                    ? new EchOkHttpClient(echTransport, settings.echDohUrls, STEP_TIMEOUT_MS, true)
                    : clientProvider.getClient(settings).newBuilder()
                            .callTimeout(STEP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .build();
            List<CompletableFuture<Map<String, Object>>> tasks = new ArrayList<>();
            switch (settings.mode) {
                case ECH -> {
                    tasks.add(async(() -> checkEchConfig(settings)));
                    tasks.add(async(() -> checkHttp(client, "ech:api", "ECH 握手 + v0 接口",
                            BangumiApiServiceBases.API + "/v0/subjects/2", settings)));
                    tasks.add(async(() -> checkHttp(client, "ech:p1", "ECH 握手 + p1 接口",
                            BangumiApiServiceBases.P1 + "/p1/subjects?type=2&limit=1", settings)));
                    tasks.add(async(() -> checkImageDirect(client, settings, "ech:image", "图片 CDN（经 ECH）")));
                    tasks.add(async(() -> checkImageProxy(settings)));
                }
                case PROXY -> {
                    tasks.add(async(() -> checkHttp(client, "proxy:api", "经代理访问 api.bgm.tv /v0",
                            BangumiApiServiceBases.API + "/v0/subjects/2", settings)));
                    tasks.add(async(() -> checkHttp(client, "proxy:p1", "经代理访问 next.bgm.tv /p1",
                            BangumiApiServiceBases.P1 + "/p1/subjects?type=2&limit=1", settings)));
                    tasks.add(async(() -> checkImageDirect(client, settings, "image:cdn", "图片 CDN 可达")));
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

    private String buildSummary(BangumiNetworkSettings settings, List<Map<String, Object>> checks, boolean allOk) {
        if (allOk) {
            return switch (settings.mode) {
                case ECH -> "ECH 方案可用：ECH 配置获取成功，服务端已接受加密握手，接口与图片链路正常。";
                case PROXY -> "代理方案可用：经代理的接口与图片链路均正常，可以保存使用。";
                case MIRROR -> "镜像方案可用：镜像接口与图片均正常，可以保存使用。";
            };
        }
        if (settings.mode == BangumiNetworkMode.ECH) {
            boolean configOk = checks.stream()
                    .filter(c -> "ech:config".equals(c.get("key")))
                    .anyMatch(c -> Boolean.TRUE.equals(c.get("ok")));
            if (!configOk) {
                return "无法获取 ECH 配置：请检查 ECH 配置解析（DoH）端点是否可达；它只负责取 ECHConfigList，不是 ECH 本身。";
            }
            return "ECH 配置已获取，但加密握手或接口访问失败：当前网络可能阻断了 Cloudflare 边缘或 ECH；请改用 HTTP/SOCKS 代理方案。";
        }
        if (settings.mode == BangumiNetworkMode.MIRROR) {
            return "镜像方案存在失败项：请确认镜像地址正确，且该镜像提供图片服务；否则建议改用 ECH 或代理方案。";
        }
        if (settings.mode == BangumiNetworkMode.PROXY) {
            return "代理方案存在失败项：请确认代理地址/端口/认证正确，且代理本身能访问 Bangumi。";
        }
        return "存在失败项，请按下方提示逐项排查。";
    }

    // ==================== 各项检查 ====================

    /** 获取 ECH 配置并展示 ECHConfigList 大小与边缘 IP。 */
    private Map<String, Object> checkEchConfig(BangumiNetworkSettings settings) {
        long start = System.currentTimeMillis();
        try {
            BangumiEchConfigResolver.Bundle bundle = echTransport.resolveConfig(settings.echDohUrls);
            long elapsed = System.currentTimeMillis() - start;
            String detail = "ECHConfigList " + bundle.echConfigList().length + " 字节"
                    + (bundle.ipv4Hints().isEmpty() ? "" : " · 边缘 IP " + String.join(", ", bundle.ipv4Hints()));
            Map<String, Object> item = ok("ech:config", "获取 ECH 配置（cloudflare-ech.com HTTPS 记录）", detail, elapsed);
            item.put("dohEndpoint", bundle.dohEndpoint());
            item.put("configBytes", bundle.echConfigList().length);
            item.put("ipv4Hints", bundle.ipv4Hints());
            return item;
        } catch (Exception e) {
            return fail("ech:config", "获取 ECH 配置（cloudflare-ech.com HTTPS 记录）",
                    e.getMessage(), System.currentTimeMillis() - start);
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
            String echStatus = response.header("X-AniLink-ECH");
            Map<String, Object> item;
            if (code >= 200 && code < 300) {
                if (key.startsWith("ech:") && !BangumiEchTransport.ECH_ACCEPTED.equals(echStatus)) {
                    item = fail(key, label, "HTTP " + code + "，但 ECH 状态为 " + echStatus, elapsed);
                    item.put("hint", "服务端未接受 ECH；请检查 ECH 配置是否过期，或确认网络没有劫持 ECH 握手。");
                } else {
                    item = ok(key, label, (echStatus != null ? "ECH " + echStatus + " · " : "") + "HTTP " + code, elapsed);
                }
            } else {
                item = fail(key, label, "HTTP " + code, elapsed);
                if (code == 407) {
                    item.put("hint", "代理要求认证，请填写代理用户名与密码");
                } else if (code >= 500) {
                    item.put("hint", "上游或镜像自身异常，稍后重试或更换地址");
                }
            }
            item.put("httpStatus", code);
            if (echStatus != null) {
                item.put("echStatus", echStatus);
            }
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

    /** 图片 CDN 检查（浏览器直连 / 服务端回源的共同前提）。 */
    private Map<String, Object> checkImageDirect(OkHttpClient client, BangumiNetworkSettings settings,
                                                 String key, String label) {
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
            String echStatus = response.header("X-AniLink-ECH");
            boolean imageOk = (code >= 200 && code < 300) && contentType != null
                    && contentType.toLowerCase().startsWith("image/")
                    && (!key.startsWith("ech:") || BangumiEchTransport.ECH_ACCEPTED.equals(echStatus));
            String detail = (echStatus != null ? "ECH " + echStatus + " · " : "")
                    + "HTTP " + code + " · " + contentType;
            Map<String, Object> item = imageOk ? ok(key, label, detail, elapsed) : fail(key, label, detail, elapsed);
            item.put("httpStatus", code);
            if (echStatus != null) {
                item.put("echStatus", echStatus);
            }
            item.put("url", url);
            return item;
        } catch (IOException e) {
            Map<String, Object> item = fail(key, label, describeNetworkError(e),
                    System.currentTimeMillis() - start);
            item.put("url", url);
            putHintForError(item, e, settings);
            return item;
        }
    }

    /** 服务端图片代理缓存检查：确认缓存目录可写。 */
    private Map<String, Object> checkImageProxy(BangumiNetworkSettings settings) {
        long start = System.currentTimeMillis();
        if (!settings.imageServing.isServerCache()) {
            Map<String, Object> item = ok("image:proxy", "服务端图片代理缓存",
                    "当前方案由客户端直连图片，跳过", System.currentTimeMillis() - start);
            item.put("skipped", true);
            return item;
        }
        if (!imageCacheService.isCacheDirectoryWritable()) {
            return fail("image:proxy", "服务端图片代理缓存", "缓存目录不可写，请检查 NAS 挂载与目录权限",
                    System.currentTimeMillis() - start);
        }
        Map<String, Object> item = ok("image:proxy", "服务端图片代理缓存",
                "代理路径 " + BangumiImageUrlService.PROXY_PATH + " 可用，缓存目录可写",
                System.currentTimeMillis() - start);
        item.put("detail", "浏览器将请求 " + BangumiImageUrlService.PROXY_PATH + "?u=<图片地址>，回源后落盘到 NAS 缓存目录");
        return item;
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
                item.put("hint", "该镜像可能不提供图片服务；可改用 ECH/代理方案（图片走服务端代理），"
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
            item.put("hint", "该镜像可能不提供图片服务；可改用 ECH/代理方案，或填写镜像图片 CDN 基址。");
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
        if (settings.mode == BangumiNetworkMode.ECH) {
            if (message.contains("未找到 ech 助手")) {
                hint = "请先构建 ech-helper（cargo build --release）或使用自带助手的 Docker 镜像。";
            } else if (message.contains("ech") || message.contains("handshake") || message.contains("certificate")) {
                hint = "ECH 握手失败：请检查 ECH 配置解析端点；若当前网络阻断 Cloudflare 边缘，请改用代理方案。";
            } else if (message.contains("timeout") || message.contains("超时")) {
                hint = "连接超时：当前网络可能无法直达 Cloudflare 边缘，请改用代理方案。";
            } else {
                hint = "请检查 ECH 配置解析端点与本机到 Cloudflare 边缘的连通性。";
            }
        } else if (message.contains("ssl") || message.contains("handshake") || message.contains("certificate")) {
            hint = "TLS 握手失败：请确认代理支持 HTTPS 隧道（CONNECT）。";
        } else if (message.contains("timeout") || message.contains("timed out")) {
            hint = settings.mode == BangumiNetworkMode.PROXY
                    ? "连接超时：请确认代理地址/端口可达，且代理本身能访问 Bangumi。"
                    : "连接超时：目标不可达，请检查镜像地址。";
        } else if (message.contains("unknownhost") || message.contains("unable to resolve")) {
            hint = "域名解析失败：请检查代理或镜像地址。";
        } else {
            hint = settings.mode == BangumiNetworkMode.MIRROR
                    ? "请确认镜像地址可访问。"
                    : "请检查网络方案配置。";
        }
        item.put("hint", hint);
    }

    private static final class BangumiApiServiceBases {
        private static final String API = "https://api.bgm.tv";
        private static final String P1 = "https://next.bgm.tv";
    }
}

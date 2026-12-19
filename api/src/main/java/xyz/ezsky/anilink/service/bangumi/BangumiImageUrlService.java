package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bangumi 图片地址映射：**上游坐标 ↔ 浏览器实际使用的地址**。
 *
 * <p>核心原则：<b>数据库只存上游原始 URL，永不存方案相关地址</b>。
 * 方案切换只在出站（VO 组装）时做一次映射，因此不需要任何"切换镜像后全表改写"的自愈逻辑。</p>
 *
 * <pre>
 * DB:  https://lain.bgm.tv/pic/cover/l/a/b/123.jpg      ← 永远不变
 *   ↓ toClientUrl()
 * SERVER_CACHE   → /api/images/bgm?u=https%3A%2F%2Flain.bgm.tv%2F...（ECH / 代理）
 * CLIENT_DIRECT  → https://lain.&lt;镜像域名&gt;/pic/cover/l/a/b/123.jpg
 * </pre>
 */
@Service
@Log4j2
public class BangumiImageUrlService {

    /** 图片代理端点前缀（服务端缓存模式）。 */
    public static final String PROXY_PATH = "/api/images/bgm";

    /** 官方图片 CDN 主机。 */
    public static final String OFFICIAL_IMAGE_HOST = "lain.bgm.tv";

    /** 官方各主机：即便配置了镜像，也允许把它们当作合法上游（老数据 / 兜底）。 */
    private static final Set<String> OFFICIAL_HOSTS = Set.of(
            "lain.bgm.tv",
            "api.bgm.tv",
            "next.bgm.tv",
            "bgm.tv",
            "chii.in"
    );

    /** 永不走图片代理的主机：弹弹 / 本地 / 本站。 */
    private static final Set<String> FOREIGN_HOSTS = Set.of(
            "assets.anixplayer.net",
            "image.dandanplay.com"
    );

    @Autowired
    private BangumiNetworkSettingsResolver settingsResolver;

    /**
     * 把数据库里的上游图片地址转换为浏览器可用的地址。
     *
     * @param upstreamUrl 数据库中的原始地址（可为协议相对 //host/...）
     * @return 客户端地址；无需/无法处理时原样返回
     */
    public String toClientUrl(String upstreamUrl) {
        if (!StringUtils.hasText(upstreamUrl)) {
            return upstreamUrl;
        }
        String url = normalize(upstreamUrl);
        if (url == null) {
            return upstreamUrl;
        }
        url = canonicalUpstream(url);
        if (!isBangumiImage(url)) {
            // 弹弹 CDN、本地相对路径、data: 等一律不处理
            return upstreamUrl;
        }
        BangumiNetworkSettings settings = settingsResolver.resolve();

        if (settings.imageServing.isServerCache()) {
            return PROXY_PATH + "?u=" + URLEncoder.encode(url, StandardCharsets.UTF_8);
        }
        return rewriteToImageBase(url, settings);
    }

    /**
     * 判断某个上游地址是否属于"归 Bangumi 方案的图片"（即需要被接管）。
     */
    public boolean isBangumiImage(String upstreamUrl) {
        String host = extractHost(upstreamUrl);
        if (host == null) {
            return false;
        }
        if (FOREIGN_HOSTS.contains(host)) {
            return false;
        }
        if (isAllowedHost(host)) {
            return true;
        }
        // 历史版本的自愈逻辑会把镜像主机写进 DB；这些地址的路径仍是 Bangumi
        // 封面路径（/pic、/r、/img）。把它们识别为 Bangumi 图片并在出站时
        // 规范化回官方 lain.bgm.tv，避免升级到 ECH/代理后历史封面漏出缓存。
        return looksLikeBangumiImagePath(upstreamUrl);
    }

    private String canonicalUpstream(String url) {
        String host = extractHost(url);
        if (host == null || FOREIGN_HOSTS.contains(host)) {
            return url;
        }
        boolean official = OFFICIAL_HOSTS.contains(host)
                || host.endsWith(".bgm.tv") || host.endsWith(".chii.in");
        if (official) {
            return url;
        }
        BangumiNetworkSettings settings = settingsResolver.resolve();
        // ECH / 代理方案的回源固定走官方上游，旧镜像配置残留不能把图片带离 ECH 通道。
        if (settings.mode != BangumiNetworkMode.MIRROR) {
            return looksLikeBangumiImagePath(url)
                    ? "https://" + OFFICIAL_IMAGE_HOST + extractPathAndQuery(url) : url;
        }
        if (isAllowedHost(host)) {
            return url;
        }
        if (looksLikeBangumiImagePath(url)) {
            return "https://" + OFFICIAL_IMAGE_HOST + extractPathAndQuery(url);
        }
        return url;
    }

    /**
     * 把历史镜像 URL 规范化回官方上游地址（缓存键 / 预取 / 回源使用）。
     * 对已经是官方或当前镜像的地址原样返回。
     */
    public String toUpstreamUrl(String upstreamUrl) {
        String url = normalize(upstreamUrl);
        if (url == null) {
            return upstreamUrl;
        }
        return canonicalUpstream(url);
    }

    private boolean looksLikeBangumiImagePath(String url) {
        String path = extractPathAndQuery(url);
        return path.startsWith("/pic/") || path.startsWith("/r/") || path.startsWith("/img/");
    }

    /**
     * 主机白名单（同时用于 SSRF 防护）：官方 Bangumi 域 + 当前配置的镜像主机。
     *
     * <p>仅在白名单内的主机才能被 {@code /api/images/bgm} 回源，
     * 避免该端点退化成任意 URL 的开放代理。</p>
     */
    public boolean isAllowedHost(String hostname) {
        if (!StringUtils.hasText(hostname)) {
            return false;
        }
        String host = hostname.trim().toLowerCase(Locale.ROOT);
        if (FOREIGN_HOSTS.contains(host)) {
            return false;
        }
        if (OFFICIAL_HOSTS.contains(host) || host.endsWith(".bgm.tv") || host.endsWith(".chii.in")) {
            return true;
        }
        // ECH / 代理方案的回源通道固定走官方上游；历史残留的镜像配置不能
        // 把图片请求带离 ECH / 代理通道，也不能放宽 SSRF 白名单。
        if (settingsResolver.resolve().mode != BangumiNetworkMode.MIRROR) {
            return false;
        }
        return configuredMirrorHosts().contains(host);
    }

    /** 当前配置涉及的所有镜像主机（api / next / 图片 CDN）。 */
    public Set<String> configuredMirrorHosts() {
        BangumiNetworkSettings settings = settingsResolver.resolve();
        Set<String> hosts = new LinkedHashSet<>();
        addHost(hosts, settings.mirrorBaseUrl);
        addHost(hosts, settings.nextMirrorBaseUrl);
        addHost(hosts, settings.mirrorImageBaseUrl);
        return hosts;
    }

    /**
     * 解析「图片 CDN 基址」，用于 CLIENT_DIRECT 模式下改写地址与诊断探测。
     *
     * <p>优先级：显式配置 → {@code api.x → lain.x} 推导 → 镜像基址主机本身 → 官方 CDN。</p>
     */
    public String resolveImageBaseUrl() {
        BangumiNetworkSettings settings = settingsResolver.resolve();
        return resolveImageBaseUrl(settings);
    }

    public String resolveImageBaseUrl(BangumiNetworkSettings settings) {
        // 服务端代理方案（ECH / 代理）固定从官方图片 CDN 取图；
        // 即使数据库里还留着切方案前的镜像地址，也不能用它做诊断探测或回源。
        if (settings.mode != BangumiNetworkMode.MIRROR) {
            return "https://" + OFFICIAL_IMAGE_HOST;
        }
        if (StringUtils.hasText(settings.mirrorImageBaseUrl)) {
            return settings.mirrorImageBaseUrl;
        }
        String apiBase = settings.mirrorBaseUrl;
        if (!StringUtils.hasText(apiBase)) {
            // 未配置镜像 = 官方直连
            return "https://" + OFFICIAL_IMAGE_HOST;
        }
        String host = extractHost(apiBase);
        if (host == null) {
            return null;
        }
        if (host.startsWith("api.")) {
            // 官方惯例：api.bgm.tv ↔ lain.bgm.tv
            return "https://lain." + host.substring("api.".length());
        }
        return "https://" + host;
    }

    /** 供诊断使用：把上游地址改写到指定图片基址。 */
    public String rewriteToImageBase(String upstreamUrl, BangumiNetworkSettings settings) {
        String url = normalize(upstreamUrl);
        if (url == null) {
            return upstreamUrl;
        }
        String base = resolveImageBaseUrl(settings);
        if (!StringUtils.hasText(base)) {
            return upstreamUrl;
        }
        String path = extractPathAndQuery(url);
        return base + path;
    }

    private void addHost(Set<String> hosts, String baseUrl) {
        String host = extractHost(baseUrl);
        if (host != null) {
            hosts.add(host);
        }
    }

    /** 补全协议、去空白；无法解析返回 null。 */
    private String normalize(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        String value = url.trim();
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            return null;
        }
        return value;
    }

    public String extractHost(String url) {
        String normalized = normalize(url);
        if (normalized == null) {
            return null;
        }
        try {
            String host = URI.create(normalized).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    private String extractPathAndQuery(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getRawPath();
            if (path == null || path.isBlank()) {
                path = "/";
            }
            if (uri.getRawQuery() != null && !uri.getRawQuery().isBlank()) {
                path += "?" + uri.getRawQuery();
            }
            return path;
        } catch (Exception e) {
            return "/";
        }
    }
}

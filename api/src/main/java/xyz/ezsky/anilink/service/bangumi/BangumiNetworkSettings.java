package xyz.ezsky.anilink.service.bangumi;

import java.util.List;
import java.util.Objects;

/**
 * Bangumi 网络 / 图片方案的配置快照。
 *
 * <p>不可变，用于：
 * <ul>
 *   <li>作为 {@link BangumiHttpClientProvider} 的客户端缓存键（{@link #cacheKey()}）；</li>
 *   <li>在诊断接口里表达"用表单里的值测一次，但不保存"。</li>
 * </ul>
 */
public final class BangumiNetworkSettings {

    public final BangumiNetworkMode mode;

    /**
     * ECH 配置解析端点（DoH）。注意：这些端点只用于查询
     * {@code cloudflare-ech.com} 的 HTTPS 记录以取得 ECHConfigList，
     * 不用于解析目标域名，也不等于 ECH 本身。
     */
    public final List<String> echDohUrls;

    /** 代理类型：HTTP / SOCKS。 */
    public final String proxyType;
    public final String proxyHost;
    public final int proxyPort;
    public final String proxyUsername;
    public final String proxyPassword;

    /** api.bgm.tv 镜像基址（末位斜杠已去除，空串表示官方）。 */
    public final String mirrorBaseUrl;
    /** next.bgm.tv 镜像基址。 */
    public final String nextMirrorBaseUrl;
    /** 镜像图片 CDN 基址；空串表示按镜像基址推导。 */
    public final String mirrorImageBaseUrl;

    /**
     * 图片下发方式由网络方案固定决定：ECH / PROXY 走服务端代理并缓存，
     * MIRROR 由客户端直连镜像图片 CDN。
     */
    public final BangumiImageServing imageServing;

    public BangumiNetworkSettings(BangumiNetworkMode mode,
                                  List<String> echDohUrls,
                                  String proxyType,
                                  String proxyHost,
                                  int proxyPort,
                                  String proxyUsername,
                                  String proxyPassword,
                                  String mirrorBaseUrl,
                                  String nextMirrorBaseUrl,
                                  String mirrorImageBaseUrl,
                                  BangumiImageServing imageServing) {
        this.mode = mode == null ? BangumiNetworkMode.MIRROR : mode;
        this.echDohUrls = echDohUrls == null ? List.of() : List.copyOf(echDohUrls);
        this.proxyType = normalizeType(proxyType);
        this.proxyHost = trimToEmpty(proxyHost);
        this.proxyPort = Math.max(0, proxyPort);
        this.proxyUsername = trimToEmpty(proxyUsername);
        this.proxyPassword = proxyPassword == null ? "" : proxyPassword;
        this.mirrorBaseUrl = stripTrailingSlash(mirrorBaseUrl);
        this.nextMirrorBaseUrl = stripTrailingSlash(nextMirrorBaseUrl);
        this.mirrorImageBaseUrl = stripTrailingSlash(mirrorImageBaseUrl);
        this.imageServing = BangumiImageServing.defaultFor(this.mode);
    }

    public boolean isSocks() {
        return "SOCKS".equals(proxyType);
    }

    public boolean isProxyConfigured() {
        return !proxyHost.isBlank() && proxyPort > 0;
    }

    /** next 镜像未配置时回退到 api 镜像，兼容旧的"统一镜像"部署。 */
    public String effectiveNextMirrorBaseUrl() {
        if (!nextMirrorBaseUrl.isBlank()) {
            return nextMirrorBaseUrl;
        }
        return mirrorBaseUrl;
    }

    /**
     * 客户端缓存键：方案 + 所有会影响连接的字段。
     *
     * <p>代理密码只以哈希参与，既避免明文进日志/内存键，又能保证"改密码即换客户端"。</p>
     */
    public String cacheKey() {
        return String.join("|",
                mode.name(),
                String.join(",", echDohUrls),
                proxyType, proxyHost, String.valueOf(proxyPort),
                proxyUsername, passwordFingerprint(),
                mirrorBaseUrl, nextMirrorBaseUrl, mirrorImageBaseUrl,
                imageServing.name());
    }

    private String passwordFingerprint() {
        if (proxyPassword == null || proxyPassword.isEmpty()) {
            return "0";
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(proxyPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (Exception e) {
            return "1";
        }
    }

    private static String normalizeType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "HTTP";
        }
        String v = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return "SOCKS".equals(v) ? "SOCKS" : "HTTP";
    }

    private static String stripTrailingSlash(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    private static String trimToEmpty(String raw) {
        return raw == null ? "" : raw.trim();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BangumiNetworkSettings other)) {
            return false;
        }
        return cacheKey().equals(other.cacheKey())
                && Objects.equals(proxyPassword, other.proxyPassword);
    }

    @Override
    public int hashCode() {
        return Objects.hash(cacheKey(), proxyPassword);
    }
}

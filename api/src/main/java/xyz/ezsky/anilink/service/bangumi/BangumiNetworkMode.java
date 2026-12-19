package xyz.ezsky.anilink.service.bangumi;

import java.util.Locale;

/**
 * Bangumi 网络方案（服务端如何访问 Bangumi）。
 *
 * <p>三选一，互斥：
 * <ul>
 *   <li>{@link #ECH}     —— 真正的 TLS 1.3 Encrypted Client Hello（内层 SNI 加密），
 *       经 Cloudflare 边缘访问官方域名；</li>
 *   <li>{@link #PROXY}   —— HTTP / SOCKS 代理出口（SOCKS 由代理解析 DNS）；</li>
 *   <li>{@link #MIRROR}  —— 请求镜像站基址，不碰官方域名。</li>
 * </ul>
 * 图片下发方式与网络方案解耦，见 {@link BangumiImageServing}。</p>
 */
public enum BangumiNetworkMode {

    ECH,
    PROXY,
    MIRROR;

    /**
     * 解析配置值；无法识别或为空时回落到 {@link #MIRROR}（与升级前的历史行为一致）。
     * 旧配置里的 {@code DOH} 统一迁移为 {@link #ECH}。
     */
    public static BangumiNetworkMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return MIRROR;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if ("DOH".equals(v)) {
            return ECH;
        }
        for (BangumiNetworkMode mode : values()) {
            if (mode.name().equals(v)) {
                return mode;
            }
        }
        return MIRROR;
    }
}

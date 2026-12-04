package xyz.ezsky.anilink.service.bangumi;

import java.util.Locale;

/**
 * Bangumi 图片下发方式（浏览器如何拿到图片），与 {@link BangumiNetworkMode} 正交。
 *
 * <ul>
 *   <li>{@link #SERVER_CACHE}   —— 所有图片经由本站 {@code /api/images/bgm} 代理并落盘缓存；</li>
 *   <li>{@link #CLIENT_DIRECT} —— 浏览器直连上游 / 镜像 CDN。</li>
 * </ul>
 *
 * <p>未显式配置时按网络方案推导：DOH/PROXY 默认服务端缓存，MIRROR 默认客户端直连。</p>
 */
public enum BangumiImageServing {

    SERVER_CACHE,
    CLIENT_DIRECT;

    /** 按网络方案推导默认值。 */
    public static BangumiImageServing defaultFor(BangumiNetworkMode mode) {
        return mode == BangumiNetworkMode.MIRROR ? CLIENT_DIRECT : SERVER_CACHE;
    }

    /** 解析配置值；为空或无法识别时按 {@code mode} 推导默认值。 */
    public static BangumiImageServing parse(String raw, BangumiNetworkMode mode) {
        if (raw == null || raw.isBlank()) {
            return defaultFor(mode);
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        for (BangumiImageServing serving : values()) {
            if (serving.name().equals(v)) {
                return serving;
            }
        }
        return defaultFor(mode);
    }

    public boolean isServerCache() {
        return this == SERVER_CACHE;
    }
}

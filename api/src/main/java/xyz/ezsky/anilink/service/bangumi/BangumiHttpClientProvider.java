package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.Authenticator;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.Route;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.concurrent.TimeUnit;

/**
 * Bangumi 侧唯一的 OkHttp 出口。
 *
 * <p>按当前 {@link BangumiNetworkSettings} 构建并缓存客户端：方案或相关配置变化时自动重建
 * （{@link #cachedKey} 比对），配置保存后也会显式 {@link #invalidate()}。</p>
 *
 * <p>所有访问 Bangumi 的调用（接口代理、图片代理、连通性诊断）都必须从这里取 client，
 * 否则会出现"接口走了代理，图片却直连"的割裂现象。</p>
 */
@Component
@Log4j2
public class BangumiHttpClientProvider {

    private static final String USER_AGENT = "AniLinkService/1.0 (https://github.com/AniLink)";

    @Autowired
    private BangumiNetworkSettingsResolver settingsResolver;

    private volatile CacheEntry cached;

    /** 通用反序列化用的 JSON 请求头，供调用方复用。 */
    public static String userAgent() {
        return USER_AGENT;
    }

    /**
     * 取当前配置对应的客户端（带缓存）。
     */
    public OkHttpClient getClient() {
        return getClient(settingsResolver.resolve());
    }

    /**
     * 取指定配置对应的客户端。
     *
     * <p>用于诊断：可以用"尚未保存的表单值"构建临时客户端，
     * 但只有与当前生效配置完全一致时才复用缓存。</p>
     */
    public OkHttpClient getClient(BangumiNetworkSettings settings) {
        BangumiNetworkSettings effective = settings == null ? settingsResolver.resolve() : settings;
        String key = effective.cacheKey();

        CacheEntry current = cached;
        if (current != null && current.key.equals(key)) {
            return current.client;
        }
        synchronized (this) {
            current = cached;
            if (current != null && current.key.equals(key)) {
                return current.client;
            }
            OkHttpClient client = build(effective);
            cached = new CacheEntry(key, client);
            log.info("Bangumi 出站客户端已构建：mode={}, proxy={}, doh={}",
                    effective.mode,
                    effective.isProxyConfigured() ? effective.proxyType + " " + effective.proxyHost + ":" + effective.proxyPort : "无",
                    effective.dohUrls);
            return client;
        }
    }

    /** 配置变更后调用，强制下次重建。 */
    public void invalidate() {
        synchronized (this) {
            cached = null;
        }
    }

    /**
     * 构建客户端。三种方案互斥：
     * <ul>
     *   <li>DOH：注入 {@link JsonDohDns}，直连；</li>
     *   <li>PROXY：注入 HTTP/SOCKS 代理（SOCKS 由代理侧解析 DNS）；</li>
     *   <li>MIRROR：不注入任何网络特性，走系统默认。</li>
     * </ul>
     */
    private OkHttpClient build(BangumiNetworkSettings settings) {
        OkHttpClient.Builder builder = baseBuilder();

        switch (settings.mode) {
            case DOH -> {
                if (!settings.dohUrls.isEmpty()) {
                    builder.dns(new JsonDohDns(settings.dohUrls, settings.dohBootstrapIps));
                } else {
                    log.warn("Bangumi 方案为 DoH 但未配置端点，将使用系统 DNS");
                }
            }
            case PROXY -> {
                if (settings.isProxyConfigured()) {
                    Proxy.Type type = settings.isSocks() ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
                    builder.proxy(new Proxy(type, new InetSocketAddress(settings.proxyHost, settings.proxyPort)));
                    if (!settings.proxyUsername.isBlank()) {
                        builder.proxyAuthenticator(proxyAuthenticator());
                    }
                } else {
                    log.warn("Bangumi 方案为代理但未配置主机/端口，将直连");
                }
            }
            case MIRROR -> {
                // 镜像站方案：不使用 DoH / 代理，按镜像基址直连
            }
        }

        return builder.build();
    }

    /**
     * 宽松超时的客户端：用于图片这类大对象传输。
     * <p>与 {@link #getClient()} 共享同一套网络方案，只放宽超时。</p>
     */
    public OkHttpClient getImageClient() {
        BangumiNetworkSettings settings = settingsResolver.resolve();
        return getClient(settings).newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    private OkHttpClient.Builder baseBuilder() {
        return new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true);
    }

    /**
     * 代理认证：先不带凭据试一次，收到 407 后再补 Basic 头重试。
     */
    private Authenticator proxyAuthenticator() {
        BangumiNetworkSettings settings = settingsResolver.resolve();
        String credential = Credentials.basic(
                settings.proxyUsername == null ? "" : settings.proxyUsername,
                settings.proxyPassword == null ? "" : settings.proxyPassword);
        return (Route route, Response response) -> {
            if (response.request().header("Proxy-Authorization") != null) {
                return null;   // 已经重试过，放弃
            }
            Request authenticated = response.request().newBuilder()
                    .header("Proxy-Authorization", credential)
                    .build();
            return authenticated;
        };
    }

    /** 便捷方法：带 UA 与 JSON Accept 的请求构建器。 */
    public static Request.Builder jsonRequest(String url) {
        return new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json");
    }

    /** 阻断型 IOException，便于诊断区分网络层与协议层错误。 */
    public static boolean isTimeout(IOException e) {
        String message = e == null || e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return message.contains("timeout") || message.contains("timed out");
    }

    private record CacheEntry(String key, OkHttpClient client) {
    }
}

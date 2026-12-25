package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.Authenticator;
import okhttp3.Credentials;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.Route;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Bangumi 侧唯一的 OkHttp 出口。
 *
 * <p>按当前 {@link BangumiNetworkSettings} 构建并缓存客户端：方案或相关配置变化时自动重建
 * （{@link #cachedKey} 比对），配置保存后也会显式 {@link #invalidate()}。</p>
 *
 * <p>三种方案互斥：
 * <ul>
 *   <li>ECH：{@link EchOkHttpClient}，由 Rust 助手完成 TLS 1.3 + ECH，内层 SNI 加密；</li>
 *   <li>PROXY：标准 OkHttp 经 HTTP / SOCKS 代理；</li>
 *   <li>MIRROR：标准 OkHttp 直连镜像基址。</li>
 * </ul>
 * 所有访问 Bangumi 的调用（接口代理、图片代理、连通性诊断）都必须从这里取 client，
 * 否则会出现"接口走了方案，图片却直连"的割裂现象。</p>
 */
@Component
@Log4j2
public class BangumiHttpClientProvider {

    private static final String USER_AGENT = "AniLinkService/1.0 (https://github.com/AniLink)";

    /**
     * 优先 IPv4：部分镜像同时有 A / AAAA，但 IPv6 线路可能极慢（能连上却卡在传输）。
     * OkHttp 一旦连上 IPv6 就不会再切 IPv4，因此排序而非过滤，IPv6-only 环境仍可用。
     */
    private static final Dns PREFER_IPV4 = hostname -> preferIpv4(Dns.SYSTEM.lookup(hostname));

    @Autowired
    private BangumiNetworkSettingsResolver settingsResolver;

    @Autowired
    private BangumiEchTransport echTransport;

    private volatile CacheEntry cached;

    public static String userAgent() {
        return USER_AGENT;
    }

    /** 取当前配置对应的客户端（带缓存）。 */
    public OkHttpClient getClient() {
        return getClient(settingsResolver.resolve());
    }

    /** 取指定配置对应的客户端；诊断时可用尚未保存的表单值。 */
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
            log.info("Bangumi 出站客户端已构建：mode={}, echDoh={}, proxy={}",
                    effective.mode,
                    effective.echDohUrls,
                    effective.isProxyConfigured()
                            ? effective.proxyType + " " + effective.proxyHost + ":" + effective.proxyPort
                            : "无");
            return client;
        }
    }

    /** 配置变更后调用，强制下次重建。 */
    public void invalidate() {
        synchronized (this) {
            cached = null;
        }
    }

    private OkHttpClient build(BangumiNetworkSettings settings) {
        switch (settings.mode) {
            case ECH:
                return new EchOkHttpClient(echTransport, settings.echDohUrls, 25_000L, true);
            case PROXY:
                return buildProxyClient(settings);
            case MIRROR:
            default:
                return baseBuilder().dns(PREFER_IPV4).build();
        }
    }

    /**
     * 仅使用已配置的 HTTP/SOCKS 代理构建客户端，不受当前主方案影响。
     *
     * <p>用于「ECH 主方案 + 代理作为 legacy 接口快速通道」：部分旧接口（例如官方客户端
     * 使用的收视进度接口）经代理访问明显快于 ECH，同时仍复用用户已保存的代理配置。</p>
     */
    public OkHttpClient getProxyClient() {
        return buildProxyClient(settingsResolver.resolve());
    }

    private OkHttpClient buildProxyClient(BangumiNetworkSettings settings) {
        OkHttpClient.Builder builder = baseBuilder();
        if (settings.isProxyConfigured()) {
            Proxy.Type type = settings.isSocks() ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
            builder.proxy(new Proxy(type, new InetSocketAddress(settings.proxyHost, settings.proxyPort)));
            if (!settings.isSocks() && !settings.proxyUsername.isBlank()) {
                builder.proxyAuthenticator(proxyAuthenticator(settings));
            }
        } else {
            log.warn("Bangumi 代理未配置主机/端口，将直连");
        }
        return builder.build();
    }

    /**
     * 宽松超时的客户端：用于图片这类大对象传输。
     * <p>ECH 方案返回另一个 EchOkHttpClient（助手内部使用 20 秒 I/O 超时）；
     * 代理 / 镜像方案沿用同一网络配置，只放宽 OkHttp 超时。</p>
     */
    public OkHttpClient getImageClient() {
        BangumiNetworkSettings settings = settingsResolver.resolve();
        if (settings.mode == BangumiNetworkMode.ECH) {
            return new EchOkHttpClient(echTransport, settings.echDohUrls, 30_000L, true);
        }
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
     * HTTP 代理认证：先不带凭据试一次，收到 407 后再补 Basic 头重试。
     * 注意使用传入的 settings，而不是再次读库，否则诊断尚未保存的表单密码会失效。
     */
    private Authenticator proxyAuthenticator(BangumiNetworkSettings settings) {
        String credential = Credentials.basic(
                settings.proxyUsername == null ? "" : settings.proxyUsername,
                settings.proxyPassword == null ? "" : settings.proxyPassword);
        return (Route route, Response response) -> {
            if (response.request().header("Proxy-Authorization") != null) {
                return null; // 已经重试过，放弃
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

    /** 判断是否超时，便于诊断区分网络层与协议层错误。 */
    public static boolean isTimeout(IOException e) {
        String message = e == null || e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return message.contains("timeout") || message.contains("timed out") || message.contains("超时");
    }

    /** IPv4 地址排在前面，其余（IPv6）保持原顺序。 */
    static List<InetAddress> preferIpv4(List<InetAddress> addresses) {
        if (addresses == null || addresses.size() < 2) {
            return addresses == null ? List.of() : addresses;
        }
        List<InetAddress> result = new ArrayList<>(addresses.size());
        for (InetAddress address : addresses) {
            if (address instanceof Inet4Address) {
                result.add(address);
            }
        }
        for (InetAddress address : addresses) {
            if (!(address instanceof Inet4Address)) {
                result.add(address);
            }
        }
        return result;
    }

    private record CacheEntry(String key, OkHttpClient client) {
    }
}

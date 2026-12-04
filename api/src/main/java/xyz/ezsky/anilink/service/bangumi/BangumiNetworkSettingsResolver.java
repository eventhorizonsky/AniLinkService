package xyz.ezsky.anilink.service.bangumi;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import xyz.ezsky.anilink.service.SiteConfigService;

import java.util.ArrayList;
import java.util.List;

/**
 * 从站点配置读取 {@link BangumiNetworkSettings} 快照。
 *
 * <p>每次调用都重新读库（SiteConfigRepository 有一级缓存，开销可忽略），
 * 保证管理后台保存后立即生效，不需要重启。</p>
 */
@Component
public class BangumiNetworkSettingsResolver {

    /**
     * 默认 DoH 端点。
     *
     * <p>实测结论（国内网络，针对 Bangumi 域名）：
     * <ul>
     *   <li>{@code doh.pub} / DNSPod（{@code 1.12.12.12} / {@code 120.53.53.53}）返回真实地址；</li>
     *   <li>AliDNS（{@code dns.alidns.com}）虽然 DoH 通道可达，但**上游解析结果被污染**，
     *       会返回与 Bangumi 无关的 IP，因此不能作为首选；</li>
     *   <li>Cloudflare / Google 的 DoH 在国内多数网络不可达，仅作为用户可选项。</li>
     * </ul>
     * 故主端点选 doh.pub，备用为同厂商的 IP 直连端点，AliDNS 保留在最后兜底。</p>
     */
    public static final String DEFAULT_DOH_URL = "https://doh.pub/dns-query";
    /** 默认备用 DoH 端点（DNSPod 同厂商 IP 直连 + AliDNS 兜底）。 */
    public static final String DEFAULT_DOH_FALLBACKS =
            "https://1.12.12.12/dns-query,https://120.53.53.53/dns-query,https://dns.alidns.com/resolve";

    @Autowired
    private SiteConfigService siteConfigService;

    /** 读取当前生效配置。 */
    public BangumiNetworkSettings resolve() {
        BangumiNetworkMode mode = BangumiNetworkMode.parse(siteConfigService.getBangumiNetworkMode());
        BangumiImageServing serving = BangumiImageServing.parse(
                siteConfigService.getBangumiImageServing(), mode);

        return new BangumiNetworkSettings(
                mode,
                parseDohUrls(siteConfigService.getBangumiDohUrl(), siteConfigService.getBangumiDohFallbackUrls()),
                parseList(siteConfigService.getBangumiDohBootstrapIps()),
                siteConfigService.getBangumiProxyType(),
                siteConfigService.getBangumiProxyHost(),
                intOrDefault(siteConfigService.getBangumiProxyPort()),
                siteConfigService.getBangumiProxyUsername(),
                siteConfigService.getBangumiProxyPassword(),
                siteConfigService.getBangumiMirrorBaseUrl(),
                siteConfigService.getBangumiNextMirrorBaseUrl(),
                siteConfigService.getBangumiMirrorImageBaseUrl(),
                serving
        );
    }

    /**
     * 用"表单里尚未保存的值"覆盖已保存配置，供诊断接口使用。
     * 参数为 null 的字段沿用已保存配置。
     */
    public BangumiNetworkSettings resolveWithOverrides(String modeRaw,
                                                      String dohUrl,
                                                      String dohFallbacks,
                                                      String dohBootstrapIps,
                                                      String proxyType,
                                                      String proxyHost,
                                                      Integer proxyPort,
                                                      String proxyUsername,
                                                      String proxyPassword,
                                                      String mirrorBaseUrl,
                                                      String nextMirrorBaseUrl,
                                                      String mirrorImageBaseUrl,
                                                      String imageServingRaw) {
        BangumiNetworkSettings saved = resolve();

        BangumiNetworkMode mode = modeRaw == null ? saved.mode : BangumiNetworkMode.parse(modeRaw);
        BangumiImageServing serving = imageServingRaw == null
                ? (mode == saved.mode ? saved.imageServing : BangumiImageServing.defaultFor(mode))
                : BangumiImageServing.parse(imageServingRaw, mode);

        String effectiveDohUrl = dohUrl == null ? null : dohUrl;
        String effectiveFallbacks = dohFallbacks == null ? null : dohFallbacks;

        List<String> dohUrls;
        if (effectiveDohUrl == null && effectiveFallbacks == null) {
            dohUrls = saved.dohUrls;
        } else {
            String primary = effectiveDohUrl != null ? effectiveDohUrl : String.join(",", saved.dohUrls);
            dohUrls = parseDohUrls(primary, effectiveFallbacks);
        }

        return new BangumiNetworkSettings(
                mode,
                dohUrls,
                dohBootstrapIps == null ? saved.dohBootstrapIps : parseList(dohBootstrapIps),
                proxyType == null ? saved.proxyType : proxyType,
                proxyHost == null ? saved.proxyHost : proxyHost,
                proxyPort == null ? saved.proxyPort : Math.max(0, proxyPort),
                proxyUsername == null ? saved.proxyUsername : proxyUsername,
                proxyPassword == null ? saved.proxyPassword : proxyPassword,
                mirrorBaseUrl == null ? saved.mirrorBaseUrl : mirrorBaseUrl,
                nextMirrorBaseUrl == null ? saved.nextMirrorBaseUrl : nextMirrorBaseUrl,
                mirrorImageBaseUrl == null ? saved.mirrorImageBaseUrl : mirrorImageBaseUrl,
                serving
        );
    }

    /**
     * 组装 DoH 端点列表：主端点在前，备用端点在后，去重去空。
     */
    public static List<String> parseDohUrls(String primary, String fallbacks) {
        List<String> result = new ArrayList<>(4);
        addEndpoint(result, primary);
        if (StringUtils.hasText(fallbacks)) {
            for (String item : fallbacks.split("[,\\s]+")) {
                addEndpoint(result, item);
            }
        }
        return result;
    }

    private static void addEndpoint(List<String> result, String raw) {
        if (!StringUtils.hasText(raw)) {
            return;
        }
        String url = raw.trim();
        if (url.startsWith("//")) {
            url = "https:" + url;
        } else if (!url.startsWith("http://") && !url.startsWith("https://")) {
            // 允许只填主机名，默认补 https 与标准路径
            url = "https://" + url;
            if (!url.contains("/dns-query") && !url.contains("/resolve")) {
                url = url + "/dns-query";
            }
        }
        if (!result.contains(url)) {
            result.add(url);
        }
    }

    private static List<String> parseList(String raw) {
        List<String> result = new ArrayList<>(4);
        if (!StringUtils.hasText(raw)) {
            return result;
        }
        for (String item : raw.split("[,\\s]+")) {
            String v = item.trim();
            if (!v.isEmpty() && !result.contains(v)) {
                result.add(v);
            }
        }
        return result;
    }

    private static int intOrDefault(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}

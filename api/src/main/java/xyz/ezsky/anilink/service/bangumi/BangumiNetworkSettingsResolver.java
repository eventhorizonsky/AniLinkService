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

    /** 默认 ECH 配置解析端点（DoH wire-format）。 */
    public static final String DEFAULT_DOH_URL = BangumiEchConfigResolver.DEFAULT_DOH_URL;
    /** 默认备用端点（AliDNS JSON API，支持 HTTPS 记录）。 */
    public static final String DEFAULT_DOH_FALLBACKS = BangumiEchConfigResolver.DEFAULT_DOH_FALLBACKS;

    @Autowired
    private SiteConfigService siteConfigService;

    /** 读取当前生效配置。 */
    public BangumiNetworkSettings resolve() {
        BangumiNetworkMode mode = BangumiNetworkMode.parse(siteConfigService.getBangumiNetworkMode());
        return new BangumiNetworkSettings(
                mode,
                parseDohUrls(siteConfigService.getBangumiEchDohUrl(), siteConfigService.getBangumiEchDohFallbackUrls()),
                siteConfigService.getBangumiProxyType(),
                siteConfigService.getBangumiProxyHost(),
                intOrDefault(siteConfigService.getBangumiProxyPort()),
                siteConfigService.getBangumiProxyUsername(),
                siteConfigService.getBangumiProxyPassword(),
                siteConfigService.getBangumiMirrorBaseUrl(),
                siteConfigService.getBangumiNextMirrorBaseUrl(),
                siteConfigService.getBangumiMirrorImageBaseUrl(),
                BangumiImageServing.defaultFor(mode)
        );
    }

    /**
     * 用"表单里尚未保存的值"覆盖已保存配置，供诊断接口使用。
     * 参数为 null 的字段沿用已保存配置。
     */
    public BangumiNetworkSettings resolveWithOverrides(String modeRaw,
                                                      String echDohUrl,
                                                      String echDohFallbacks,
                                                      String proxyType,
                                                      String proxyHost,
                                                      Integer proxyPort,
                                                      String proxyUsername,
                                                      String proxyPassword,
                                                      String mirrorBaseUrl,
                                                      String nextMirrorBaseUrl,
                                                      String mirrorImageBaseUrl) {
        BangumiNetworkSettings saved = resolve();

        BangumiNetworkMode mode = modeRaw == null ? saved.mode : BangumiNetworkMode.parse(modeRaw);
        List<String> echDohUrls;
        if (echDohUrl == null && echDohFallbacks == null) {
            echDohUrls = saved.echDohUrls;
        } else {
            String primary = echDohUrl != null ? echDohUrl : String.join(",", saved.echDohUrls);
            echDohUrls = parseDohUrls(primary, echDohFallbacks);
        }

        return new BangumiNetworkSettings(
                mode,
                echDohUrls,
                proxyType == null ? saved.proxyType : proxyType,
                proxyHost == null ? saved.proxyHost : proxyHost,
                proxyPort == null ? saved.proxyPort : Math.max(0, proxyPort),
                proxyUsername == null ? saved.proxyUsername : proxyUsername,
                proxyPassword == null ? saved.proxyPassword : proxyPassword,
                mirrorBaseUrl == null ? saved.mirrorBaseUrl : mirrorBaseUrl,
                nextMirrorBaseUrl == null ? saved.nextMirrorBaseUrl : nextMirrorBaseUrl,
                mirrorImageBaseUrl == null ? saved.mirrorImageBaseUrl : mirrorImageBaseUrl,
                BangumiImageServing.defaultFor(mode)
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
            url = "https://" + url;
            if (!url.contains("/dns-query") && !url.contains("/resolve")) {
                url = url + "/dns-query";
            }
        }
        if (!result.contains(url)) {
            result.add(url);
        }
    }

    private static int intOrDefault(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}

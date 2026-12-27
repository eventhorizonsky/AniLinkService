package xyz.ezsky.anilink.service.bangumi;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bangumi 图片地址映射规则测试。
 *
 * <p>锁住三条核心不变量：
 * <ol>
 *   <li>SERVER_CACHE 下任何 Bangumi 图片都被改写成 {@code /api/images/bgm?u=...}；</li>
 *   <li>CLIENT_DIRECT 下主机被替换为镜像 / 官方图片 CDN，路径与查询保持不变；</li>
 *   <li>非 Bangumi 图片（弹弹 CDN、本地路径、data:）永不被改写。</li>
 * </ol>
 */
class BangumiImageUrlMappingTest {

    /** 用真实 settings 打桩的轻量测试替身。 */
    private BangumiImageUrlService service(BangumiNetworkMode mode,
                                           BangumiImageServing serving,
                                           String mirrorBase,
                                           String mirrorImageBase) {
        BangumiNetworkSettings settings = new BangumiNetworkSettings(
                mode, List.of(), "HTTP", "", 0, "", "",
                mirrorBase, mirrorBase, mirrorImageBase, serving);
        BangumiNetworkSettingsResolver resolver = new BangumiNetworkSettingsResolver() {
            @Override
            public BangumiNetworkSettings resolve() {
                return settings;
            }
        };
        BangumiImageUrlService svc = new BangumiImageUrlService();
        // 直接注入字段，避免为了一个纯函数逻辑拉起整个 Spring 上下文
        try {
            var field = BangumiImageUrlService.class.getDeclaredField("settingsResolver");
            field.setAccessible(true);
            field.set(svc, resolver);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return svc;
    }

    @Test
    void serverCacheWrapsBangumiImageIntoProxyPath() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.ECH, BangumiImageServing.SERVER_CACHE, "", "");
        String out = svc.toClientUrl("https://lain.bgm.tv/pic/cover/l/a/b/123.jpg");
        assertNotNull(out);
        assertTrue(out.startsWith(BangumiImageUrlService.PROXY_PATH + "?u="), out);
        assertTrue(out.contains("lain.bgm.tv"), out);
    }

    @Test
    void clientDirectRewritesHostButKeepsPathAndQuery() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.MIRROR, BangumiImageServing.CLIENT_DIRECT,
                "https://api.bangumi.pro", "");
        // api.bangumi.pro -> lain.bangumi.pro（官方惯例推导）
        assertEquals("https://lain.bangumi.pro/r/400/pic.jpg?size=large",
                svc.toClientUrl("https://lain.bgm.tv/r/400/pic.jpg?size=large"));
    }

    @Test
    void explicitImageBaseWinsOverConvention() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.MIRROR, BangumiImageServing.CLIENT_DIRECT,
                "https://api.bangumi.pro", "https://img.example.org");
        assertEquals("https://img.example.org/pic/cover/l/1.jpg",
                svc.toClientUrl("https://lain.bgm.tv/pic/cover/l/1.jpg"));
    }

    @Test
    void noMirrorFallsBackToOfficialCdn() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.MIRROR, BangumiImageServing.CLIENT_DIRECT, "", "");
        assertEquals("https://lain.bgm.tv/pic/cover/l/1.jpg",
                svc.toClientUrl("https://lain.bgm.tv/pic/cover/l/1.jpg"));
    }

    @Test
    void foreignAndRelativeUrlsAreLeftUntouched() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.ECH, BangumiImageServing.SERVER_CACHE, "", "");
        String dandan = "https://assets.anixplayer.net/image/poster/medium/1.jpg";
        String relative = "/images/local.png";
        String dataUrl = "data:image/png;base64,AAAA";
        assertEquals(dandan, svc.toClientUrl(dandan));
        assertEquals(relative, svc.toClientUrl(relative));
        assertEquals(dataUrl, svc.toClientUrl(dataUrl));
    }

    @Test
    void protocolRelativeUrlIsNormalized() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.ECH, BangumiImageServing.SERVER_CACHE, "", "");
        String out = svc.toClientUrl("//lain.bgm.tv/pic/cover/l/1.jpg");
        assertTrue(out.startsWith(BangumiImageUrlService.PROXY_PATH + "?u="), out);
    }

    @Test
    void legacyMirrorImageUrlIsCanonicalizedBackToOfficialCdn() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.ECH, BangumiImageServing.SERVER_CACHE, "", "");
        String out = svc.toClientUrl("https://old.mirror.example/pic/cover/l/1.jpg");
        assertTrue(out.startsWith(BangumiImageUrlService.PROXY_PATH + "?u="), out);
        assertTrue(out.contains("lain.bgm.tv"), out);
    }

    @Test
    void echModeIgnoresLeftoverMirrorConfigForImageUpstream() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.ECH, BangumiImageServing.SERVER_CACHE,
                "https://api.oldmirror.example", "");
        String out = svc.toClientUrl("https://api.oldmirror.example/pic/cover/l/1.jpg");
        assertTrue(out.startsWith(BangumiImageUrlService.PROXY_PATH + "?u="), out);
        assertTrue(out.contains("lain.bgm.tv"), out);
        BangumiNetworkSettings mirrored = new BangumiNetworkSettings(
                BangumiNetworkMode.ECH, List.of(), "HTTP", "", 0, "", "",
                "https://api.oldmirror.example", "https://api.oldmirror.example",
                "https://img.oldmirror.example", BangumiImageServing.SERVER_CACHE);
        assertEquals("https://lain.bgm.tv", svc.resolveImageBaseUrl(mirrored));
        assertFalse(svc.isAllowedHost("api.oldmirror.example"));
    }

    @Test
    void allowedHostCoversOfficialAndConfiguredMirrorOnly() {
        BangumiImageUrlService svc = service(BangumiNetworkMode.MIRROR, BangumiImageServing.CLIENT_DIRECT,
                "https://api.bangumi.pro", "");
        assertTrue(svc.isAllowedHost("lain.bgm.tv"));
        assertTrue(svc.isAllowedHost("api.bgm.tv"));
        assertTrue(svc.isAllowedHost("bgm.tv"));
        assertTrue(svc.isAllowedHost("api.bangumi.pro"));
        assertFalse(svc.isAllowedHost("example.com"));
        assertFalse(svc.isAllowedHost("assets.anixplayer.net"));
        assertFalse(svc.isAllowedHost("127.0.0.1"));
    }
}

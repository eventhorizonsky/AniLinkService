package xyz.ezsky.anilink.service.bangumi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import xyz.ezsky.anilink.AniLinkServiceApplication;
import xyz.ezsky.anilink.model.dto.UpdateSiteConfigRequest;
import xyz.ezsky.anilink.service.SiteConfigService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 ECH 诊断链路测试（默认跳过，需 ANILINK_ECH_LIVE_TEST=1 且已构建助手）。
 */
@SpringBootTest(classes = AniLinkServiceApplication.class)
@EnabledIfEnvironmentVariable(named = "ANILINK_ECH_LIVE_TEST", matches = "1")
class BangumiNetworkDiagnosticsLiveTest {

    @Autowired
    private BangumiNetworkDiagnosticsService diagnosticsService;

    @Autowired
    private SiteConfigService siteConfigService;

    @Autowired
    private BangumiImageCacheService imageCacheService;

    @Autowired
    private BangumiImageUrlService imageUrlService;

    @Test
    @SuppressWarnings("unchecked")
    void echDiagnosticsAcceptEncryptedHandshake() {
        BangumiNetworkSettings settings = new BangumiNetworkSettings(
                BangumiNetworkMode.ECH,
                List.of(BangumiEchConfigResolver.DEFAULT_DOH_URL, BangumiEchConfigResolver.DEFAULT_DOH_FALLBACKS),
                "HTTP", "", 0, "", "", "", "", "", BangumiImageServing.SERVER_CACHE);
        Map<String, Object> result = diagnosticsService.diagnose(settings);
        System.out.println("ECH diagnostics: " + result);
        assertEquals(Boolean.TRUE, result.get("ok"), String.valueOf(result));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        assertTrue(checks.stream().anyMatch(c -> "ech:config".equals(c.get("key")) && Boolean.TRUE.equals(c.get("ok"))));
        for (String key : List.of("ech:api", "ech:p1", "ech:image")) {
            Map<String, Object> check = checks.stream()
                    .filter(c -> key.equals(c.get("key")))
                    .findFirst().orElseThrow();
            assertEquals(Boolean.TRUE, check.get("ok"), check.toString());
            assertEquals(BangumiEchTransport.ECH_ACCEPTED, check.get("echStatus"), check.toString());
        }
    }

    @Test
    void echModeRoutesImagesThroughServerCacheAndWritesToNasDirectory() throws Exception {
        String originalMode = siteConfigService.getBangumiNetworkMode();
        UpdateSiteConfigRequest enable = new UpdateSiteConfigRequest();
        enable.setBangumiNetworkMode("ECH");
        siteConfigService.updateSiteConfig(enable);
        try {
            String upstream = "https://lain.bgm.tv/img/no_icon_subject.png";
            String clientUrl = imageUrlService.toClientUrl(upstream);
            assertTrue(clientUrl.startsWith(BangumiImageUrlService.PROXY_PATH + "?u="), clientUrl);

            Optional<Path> stored = imageCacheService.fetchAndStore(upstream);
            assertTrue(stored.isPresent(), "图片应通过 ECH 回源并落盘");
            assertTrue(Files.size(stored.get()) > 0);
            assertTrue(stored.get().toAbsolutePath().normalize()
                            .startsWith(imageCacheService.getCacheRoot()),
                    "缓存文件必须位于 NAS 缓存目录：" + stored.get());
            assertTrue(imageCacheService.findFresh(upstream).isPresent());
        } finally {
            UpdateSiteConfigRequest restore = new UpdateSiteConfigRequest();
            restore.setBangumiNetworkMode(originalMode);
            siteConfigService.updateSiteConfig(restore);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void echDiagnosticsIgnoreStaleMirrorConfig() {
        // 复现真实升级场景：此前配过镜像，切到 ECH 后镜像配置仍在库里。
        BangumiNetworkSettings settings = new BangumiNetworkSettings(
                BangumiNetworkMode.ECH,
                List.of(BangumiEchConfigResolver.DEFAULT_DOH_URL),
                "HTTP", "", 0, "", "",
                "https://api.bangumi.pro", "https://next.bangumi.pro", "",
                BangumiImageServing.SERVER_CACHE);
        Map<String, Object> result = diagnosticsService.diagnose(settings);
        assertEquals(Boolean.TRUE, result.get("ok"), String.valueOf(result));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        Map<String, Object> image = checks.stream()
                .filter(c -> "ech:image".equals(c.get("key")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, image.get("ok"), image.toString());
        assertTrue(String.valueOf(image.get("url")).startsWith("https://lain.bgm.tv/"),
                image.toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void mirrorDiagnosticsDeriveNextAndImageFromApiHost() {
        // 高级设置折叠：Next 与图片 CDN 为空，应分别复用 API 地址与 lain.<域名>。
        BangumiNetworkSettings settings = new BangumiNetworkSettings(
                BangumiNetworkMode.MIRROR, List.of(), "HTTP", "", 0, "", "",
                "https://api.agm.lat", "", "", BangumiImageServing.CLIENT_DIRECT);
        Map<String, Object> result = diagnosticsService.diagnose(settings);
        assertEquals(Boolean.TRUE, result.get("ok"), String.valueOf(result));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) result.get("checks");
        Map<String, Object> p1 = checks.stream()
                .filter(c -> "mirror:p1".equals(c.get("key")))
                .findFirst().orElseThrow();
        Map<String, Object> image = checks.stream()
                .filter(c -> "mirror:image".equals(c.get("key")))
                .findFirst().orElseThrow();
        assertTrue(String.valueOf(p1.get("url")).startsWith("https://api.agm.lat/"), p1.toString());
        assertTrue(String.valueOf(image.get("url")).startsWith("https://lain.agm.lat/"), image.toString());
    }
}

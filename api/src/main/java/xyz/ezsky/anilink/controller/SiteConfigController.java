package xyz.ezsky.anilink.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import cn.dev33.satoken.annotation.SaCheckRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import xyz.ezsky.anilink.model.dto.BangumiNetworkTestRequest;
import xyz.ezsky.anilink.model.dto.TestEmailRequest;
import xyz.ezsky.anilink.model.dto.UpdateSiteConfigRequest;
import xyz.ezsky.anilink.model.vo.SiteConfigVO;
import xyz.ezsky.anilink.model.vo.ApiResponseVO;
import xyz.ezsky.anilink.service.EmailService;
import xyz.ezsky.anilink.service.ResourceDownloadService;
import xyz.ezsky.anilink.service.SiteConfigService;
import xyz.ezsky.anilink.service.bangumi.BangumiImageCacheService;
import xyz.ezsky.anilink.service.bangumi.BangumiImageUrlService;
import xyz.ezsky.anilink.service.bangumi.BangumiNetworkDiagnosticsService;
import xyz.ezsky.anilink.service.bangumi.BangumiNetworkSettings;
import xyz.ezsky.anilink.service.bangumi.BangumiNetworkSettingsResolver;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 站点配置控制器
 */
@RestController
@RequestMapping("/api/site/")
@Tag(name = "站点配置", description = "站点配置相关接口")
public class SiteConfigController {
    
    @Autowired
    private SiteConfigService siteConfigService;

    @Autowired
    private BangumiNetworkSettingsResolver bangumiNetworkSettingsResolver;

    @Autowired
    private BangumiNetworkDiagnosticsService bangumiNetworkDiagnosticsService;

    @Autowired
    private BangumiImageCacheService bangumiImageCacheService;

    @Autowired
    private BangumiImageUrlService bangumiImageUrlService;

    @Autowired
    private EmailService emailService;

    @Autowired
    private ResourceDownloadService resourceDownloadService;
    
    /**
     * 获取站点配置信息
     */
    @GetMapping("config")
    @Operation(summary = "获取站点配置", description = "获取站点名称、描述、URL等配置信息")
    public ApiResponseVO<SiteConfigVO> getSiteConfig() {
        SiteConfigVO config = siteConfigService.getSiteConfig();
        return ApiResponseVO.success(config, "获取站点配置成功");
    }
    
    /**
     * 更新站点配置
     */
    @PutMapping("config")
    @SaCheckRole("super-admin")
    @Operation(summary = "更新站点配置", description = "更新站点名称、描述、URL等配置信息")
    public ApiResponseVO<String> updateSiteConfig(@RequestBody UpdateSiteConfigRequest request) {
        siteConfigService.updateSiteConfig(request);
        if (request.getResourceDownloadLimitKbps() != null || request.getResourceUploadLimitKbps() != null) {
            resourceDownloadService.refreshGlobalRateLimit();
        }
        return ApiResponseVO.success("更新成功", "站点配置已更新");
    }

    /**
     * 测试 Bangumi 网络方案连通性。
     *
     * <p>用表单里尚未保存的值实际发一轮请求，逐项返回成功/失败、耗时与排查提示，
     * 让管理员在保存前就能确认某个方案在本机网络里是否可用。</p>
     */
    @PostMapping("bangumi-network/test")
    @SaCheckRole("super-admin")
    @Operation(summary = "测试 Bangumi 网络方案",
            description = "按传入（或已保存）的方案配置实际发起连通性检查：DoH 解析、v0/p1 接口、图片 CDN、图片代理链路。结果不落库")
    public ApiResponseVO<Map<String, Object>> testBangumiNetwork(
            @RequestBody(required = false) BangumiNetworkTestRequest request) {
        BangumiNetworkSettings settings = request == null
                ? bangumiNetworkSettingsResolver.resolve()
                : bangumiNetworkSettingsResolver.resolveWithOverrides(
                        request.getBangumiNetworkMode(),
                        request.getBangumiDohUrl(),
                        request.getBangumiDohFallbackUrls(),
                        request.getBangumiDohBootstrapIps(),
                        request.getBangumiProxyType(),
                        request.getBangumiProxyHost(),
                        request.getBangumiProxyPort(),
                        request.getBangumiProxyUsername(),
                        request.getBangumiProxyPassword(),
                        request.getBangumiMirrorBaseUrl(),
                        request.getBangumiNextMirrorBaseUrl(),
                        request.getBangumiMirrorImageBaseUrl(),
                        request.getBangumiImageServing());

        Map<String, Object> result = bangumiNetworkDiagnosticsService.diagnose(settings);
        boolean ok = Boolean.TRUE.equals(result.get("ok"));
        return new ApiResponseVO<>(200, ok ? "全部检查通过" : "存在失败项", result);
    }

    /**
     * Bangumi 图片缓存状态
     */
    @GetMapping("bangumi-images/stats")
    @SaCheckRole("super-admin")
    @Operation(summary = "获取 Bangumi 图片缓存状态",
            description = "返回本地图片缓存的文件数、总字节数、缓存目录与当前图片下发方式")
    public ApiResponseVO<Map<String, Object>> getBangumiImageStats() {
        long[] stats = bangumiImageCacheService.stats();
        BangumiNetworkSettings settings = bangumiNetworkSettingsResolver.resolve();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileCount", stats[0]);
        payload.put("totalBytes", stats[1]);
        payload.put("cacheDir", bangumiImageCacheService.getCacheRoot().toString());
        payload.put("imageServing", settings.imageServing.name());
        payload.put("imageBaseUrl", bangumiImageUrlService.resolveImageBaseUrl(settings));
        return ApiResponseVO.success(payload);
    }

    /**
     * 清空 Bangumi 图片缓存
     */
    @PostMapping("bangumi-images/clear")
    @SaCheckRole("super-admin")
    @Operation(summary = "清空 Bangumi 图片缓存",
            description = "删除本地所有已缓存的 Bangumi 图片文件。清空后图片会重新回源，不影响数据库中的封面地址")
    public ApiResponseVO<Map<String, Object>> clearBangumiImageCache() {
        long deleted = bangumiImageCacheService.clearAll();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("deleted", deleted);
        return ApiResponseVO.success(payload, "已清理 " + deleted + " 个缓存文件");
    }

    /**
     * 测试 SMTP 邮件发送
     */
    @PostMapping("test-email")
    @SaCheckRole("super-admin")
    @Operation(summary = "发送测试邮件", description = "使用当前 SMTP 配置发送测试邮件")
    public ApiResponseVO<String> sendTestEmail(@RequestBody TestEmailRequest request) {
        if (request.getToEmail() == null || request.getToEmail().isBlank()) {
            return ApiResponseVO.fail(400, "请填写收件邮箱");
        }
        emailService.sendTestEmail(request.getToEmail());
        return ApiResponseVO.success("ok", "测试邮件发送成功");
    }
}

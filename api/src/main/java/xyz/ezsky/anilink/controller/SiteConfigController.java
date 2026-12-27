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
import xyz.ezsky.anilink.model.vo.ResourceSearchHealthVO;
import xyz.ezsky.anilink.service.EmailService;
import xyz.ezsky.anilink.service.ResourceDownloadService;
import xyz.ezsky.anilink.service.ResourceSearchProxyService;
import xyz.ezsky.anilink.service.SiteConfigService;
import xyz.ezsky.anilink.service.bangumi.BangumiImageCacheService;
import xyz.ezsky.anilink.service.bangumi.BangumiImagePrefetchService;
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
    private BangumiImagePrefetchService bangumiImagePrefetchService;

    @Autowired
    private BangumiImageUrlService bangumiImageUrlService;

    @Autowired
    private EmailService emailService;

    @Autowired
    private ResourceDownloadService resourceDownloadService;

    @Autowired
    private ResourceSearchProxyService resourceSearchProxyService;
    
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
        if (Boolean.TRUE.equals(request.getAutoFillEnabled())) {
            String baseUrl = siteConfigService.getResourceNodeBaseUrl();
            if (baseUrl == null || baseUrl.isBlank()) {
                return ApiResponseVO.fail(400,
                        "启用自动补全前，请先在「下载中心 → 设置」中填写资源搜索节点地址并测试连接");
            }
            ResourceSearchHealthVO health = resourceSearchProxyService.getHealth(true);
            if (health == null || !health.isAvailable()) {
                String reason = health == null || health.getMessage() == null
                        ? "资源搜索节点连接失败" : health.getMessage();
                return ApiResponseVO.fail(400,
                        "资源搜索接口当前不可用，无法启用自动补全：" + reason + "。请先在「下载中心 → 设置」中修复并测试连接");
            }
        }
        siteConfigService.updateSiteConfig(request);
        if (request.getResourceDownloadLimitKbps() != null || request.getResourceUploadLimitKbps() != null) {
            resourceDownloadService.refreshGlobalRateLimit();
        }
        if (request.getResourceNodeBaseUrl() != null
                || request.getResourceNodeProxyHost() != null
                || request.getResourceNodeProxyPort() != null) {
            resourceSearchProxyService.invalidateHealth();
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
            description = "按传入（或已保存）的方案配置实际发起连通性检查：ECH 配置解析与握手、v0/p1 接口、图片 CDN 与代理缓存。结果不落库")
    public ApiResponseVO<Map<String, Object>> testBangumiNetwork(
            @RequestBody(required = false) BangumiNetworkTestRequest request) {
        BangumiNetworkSettings settings = request == null
                ? bangumiNetworkSettingsResolver.resolve()
                : bangumiNetworkSettingsResolver.resolveWithOverrides(
                        request.getBangumiNetworkMode(),
                        request.getBangumiEchDohUrl(),
                        request.getBangumiEchDohFallbackUrls(),
                        request.getBangumiProxyType(),
                        request.getBangumiProxyHost(),
                        request.getBangumiProxyPort(),
                        request.getBangumiProxyUsername(),
                        request.getBangumiProxyPassword(),
                        request.getBangumiMirrorBaseUrl(),
                        request.getBangumiNextMirrorBaseUrl(),
                        request.getBangumiMirrorImageBaseUrl());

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
            description = "返回本地图片缓存的文件数、总字节数、缓存目录、命中率、容量上限与当前图片下发方式")
    public ApiResponseVO<Map<String, Object>> getBangumiImageStats() {
        Map<String, Object> payload = bangumiImageCacheService.stats();
        BangumiNetworkSettings settings = bangumiNetworkSettingsResolver.resolve();
        payload.put("imageServing", settings.imageServing.name());
        payload.put("imageBaseUrl", bangumiImageUrlService.resolveImageBaseUrl(settings));
        payload.put("hotImageCount", bangumiImagePrefetchService.countHotImages());
        payload.put("prefetchRunning", bangumiImagePrefetchService.isRunning());
        return ApiResponseVO.success(payload);
    }

    /**
     * 启动封面预热（异步）
     */
    @PostMapping("bangumi-images/prefetch")
    @SaCheckRole("super-admin")
    @Operation(summary = "启动 Bangumi 封面预热",
            description = "把追番与已入库番剧的封面批量抓进本地缓存（异步执行）。已缓存且新鲜的会跳过")
    public ApiResponseVO<Map<String, Object>> startBangumiImagePrefetch() {
        boolean started = bangumiImagePrefetchService.startPrefetchAsync();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("started", started);
        if (!started) {
            return ApiResponseVO.fail(409, "已有一轮预热正在进行，请稍后查看进度");
        }
        return ApiResponseVO.success(payload, "预热已启动，正在后台抓取");
    }

    /**
     * 查询封面预热进度
     */
    @GetMapping("bangumi-images/prefetch/status")
    @SaCheckRole("super-admin")
    @Operation(summary = "查询 Bangumi 封面预热进度")
    public ApiResponseVO<Map<String, Object>> getBangumiImagePrefetchStatus() {
        BangumiImagePrefetchService.Progress p = bangumiImagePrefetchService.getProgress();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("state", p.state);
        payload.put("total", p.total);
        payload.put("done", p.done);
        payload.put("skipped", p.skipped);
        payload.put("message", p.message);
        payload.put("startedAt", p.startedAt);
        payload.put("finishedAt", p.finishedAt);
        payload.put("hotImageCount", bangumiImagePrefetchService.countHotImages());
        return ApiResponseVO.success(payload);
    }

    /**
     * 清空 Bangumi 图片缓存
     */
    @PostMapping("bangumi-images/clear")
    @SaCheckRole("super-admin")
    @Operation(summary = "清空 Bangumi 图片缓存",
            description = "删除本地所有已缓存的 Bangumi 图片文件与元数据。清空后图片会重新回源，不影响数据库中的封面地址")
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

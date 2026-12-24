package xyz.ezsky.anilink.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import xyz.ezsky.anilink.model.vo.SiteConfigVO;
import xyz.ezsky.anilink.model.dto.SetSiteConfigRequest;
import xyz.ezsky.anilink.model.dto.UpdateSiteConfigRequest;
import xyz.ezsky.anilink.model.entity.SiteConfig;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.repository.SiteConfigRepository;
import xyz.ezsky.anilink.repository.UserRepository;
import xyz.ezsky.anilink.service.autofill.AutoFillPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 站点配置服务
 */
@Service
public class SiteConfigService {
    
    @Autowired
    private SiteConfigRepository siteConfigRepository;
    
    @Autowired
    private UserRepository userRepository;
    
    @Autowired
    private UserService userService;

    /**
     * Bangumi 出站客户端提供者。
     *
     * <p>用 {@code @Lazy} 注入以打破 bean 循环：
     * SiteConfigService → provider → settingsResolver → SiteConfigService。
     * 这里只在保存配置时调用 {@code invalidate()}，延迟代理完全够用。</p>
     */
    @org.springframework.context.annotation.Lazy
    @Autowired
    private xyz.ezsky.anilink.service.bangumi.BangumiHttpClientProvider bangumiHttpClientProvider;
    
    // 配置键常量
    private static final String SITE_NAME = "site_name";
    private static final String SITE_DESCRIPTION = "site_description";
    private static final String SITE_URL = "site_url";
    private static final String INSTALLED = "installed";
    private static final String DANDAN_APP_ID = "dandan_app_id";
    private static final String DANDAN_APP_SECRET = "dandan_app_secret";
    private static final String DANDAN_BASE_URL = "dandan_base_url";
    private static final String RESOURCE_NODE_BASE_URL = "resource_node_base_url";
    private static final String RESOURCE_DOWNLOAD_TEMP_DIR = "resource_download_temp_dir";
    private static final String RESOURCE_DOWNLOAD_MAX_CONCURRENCY = "resource_download_max_concurrency";
    private static final String RESOURCE_DOWNLOAD_LIMIT_KBPS = "resource_download_limit_kbps";
    private static final String RESOURCE_UPLOAD_LIMIT_KBPS = "resource_upload_limit_kbps";
    private static final String RESOURCE_SEED_TIME_SECONDS = "resource_seed_time_seconds";
    private static final String RESOURCE_DOWNLOAD_STALL_TIMEOUT_SECONDS = "resource_download_stall_timeout_seconds";
    private static final String RESOURCE_CUSTOM_TRACKERS = "resource_custom_trackers";
    private static final String RESOURCE_TRACKER_LIST_URL = "resource_tracker_list_url";
    private static final String RESOURCE_NODE_PROXY_HOST = "resource_node_proxy_host";
    private static final String RESOURCE_NODE_PROXY_PORT = "resource_node_proxy_port";
    private static final String RSS_PROXY_HOST = "rss_proxy_host";
    private static final String RSS_PROXY_PORT = "rss_proxy_port";
    private static final String BANGUMI_MIRROR_BASE_URL = "bangumi_mirror_base_url";
    private static final String BANGUMI_NEXT_MIRROR_BASE_URL = "bangumi_next_mirror_base_url";
    // ===== Bangumi 网络方案（三选一） =====
    private static final String BANGUMI_NETWORK_MODE = "bangumi_network_mode";
    private static final String BANGUMI_ECH_DOH_URL = "bangumi_ech_doh_url";
    private static final String BANGUMI_ECH_DOH_FALLBACK_URLS = "bangumi_ech_doh_fallback_urls";
    // 旧版 DoH 方案的配置键，仅用于升级时读取并迁移
    private static final String LEGACY_BANGUMI_DOH_URL = "bangumi_doh_url";
    private static final String LEGACY_BANGUMI_DOH_FALLBACK_URLS = "bangumi_doh_fallback_urls";
    private static final String BANGUMI_PROXY_TYPE = "bangumi_proxy_type";
    private static final String BANGUMI_PROXY_HOST = "bangumi_proxy_host";
    private static final String BANGUMI_PROXY_PORT = "bangumi_proxy_port";
    private static final String BANGUMI_PROXY_USERNAME = "bangumi_proxy_username";
    private static final String BANGUMI_PROXY_PASSWORD = "bangumi_proxy_password";
    private static final String BANGUMI_MIRROR_IMAGE_BASE_URL = "bangumi_mirror_image_base_url";
    private static final String AUTH_REGISTER_ENABLED = "auth_register_enabled";
    private static final String REMOTE_ACCESS_ENABLED = "remote_access_enabled";
    private static final String REMOTE_ACCESS_TOKEN_REQUIRED = "remote_access_token_required";
    private static final String REMOTE_ACCESS_REQUIRED_ROLE = "remote_access_required_role";
    private static final String SMTP_HOST = "smtp_host";
    private static final String SMTP_PORT = "smtp_port";
    private static final String SMTP_USERNAME = "smtp_username";
    private static final String SMTP_PASSWORD = "smtp_password";
    private static final String SMTP_FROM_EMAIL = "smtp_from_email";
    private static final String SMTP_FROM_NAME = "smtp_from_name";
    private static final String SMTP_SSL_ENABLED = "smtp_ssl_enabled";
    private static final String SMTP_STARTTLS_ENABLED = "smtp_starttls_enabled";
    private static final String MAIL_CODE_EXPIRE_SECONDS = "mail_code_expire_seconds";
    private static final String MAIL_SEND_COOLDOWN_SECONDS = "mail_send_cooldown_seconds";
    private static final String MAIL_SEND_DAILY_LIMIT_PER_IP = "mail_send_daily_limit_per_ip";
    private static final String MAIL_SEND_DAILY_LIMIT_PER_EMAIL = "mail_send_daily_limit_per_email";
    private static final String REGISTER_DAILY_LIMIT_PER_IP = "register_daily_limit_per_ip";
    private static final String THUMBNAIL_PLAYBACK_ENABLED = "thumbnail_playback_enabled";
    private static final String AUTO_FILL_ENABLED = "auto_fill_enabled";
    private static final String AUTO_FILL_MIN_ROLE = "auto_fill_min_role";
    private static final String AUTO_FILL_LIBRARY_ID = "auto_fill_library_id";
    private static final String AUTO_FILL_MIN_RESOLUTION = "auto_fill_min_resolution";
    private static final String AUTO_FILL_SUBTITLE_LANGUAGES = "auto_fill_subtitle_languages";
    private static final String AUTO_FILL_SUBTITLE_MODES = "auto_fill_subtitle_modes";
    private static final String AUTO_FILL_PREFERRED_SUBGROUPS = "auto_fill_preferred_subgroups";
    private static final String AUTO_FILL_EXCLUDED_SUBGROUPS = "auto_fill_excluded_subgroups";
    private static final String AUTO_FILL_ALLOW_MULTI_SEASON_PACK = "auto_fill_allow_multi_season_pack";
    private static final String AUTO_FILL_CHECK_INTERVAL_MINUTES = "auto_fill_check_interval_minutes";
    private static final String AUTO_FILL_EXCLUDE_AIRING = "auto_fill_exclude_airing";
    private static final String AUTO_FILL_MAX_DOWNLOAD_SIZE_GB = "auto_fill_max_download_size_gb";
    private static final String AUTO_FILL_ALLOW_QUALITY_FALLBACK = "auto_fill_allow_quality_fallback";
    private static final String SCHEDULED_TASK_ENABLED_PREFIX = "scheduled_task_enabled.";
    private static final String DEFAULT_DANDAN_BASE_URL = "https://api.dandanplay.net";

    // 简单内存缓存，避免每次请求都访问数据库
    private volatile String cachedDandanAppId;
    private volatile String cachedDandanAppSecret;
    
    /**
     * 站点配置中的对外访问 URL（用于 MCP、远程访问等拼接链接；可能为空）
     */
    public Optional<String> getConfiguredSiteUrlOptional() {
        return siteConfigRepository.findByConfigKey(SITE_URL)
                .map(SiteConfig::getConfigValue)
                .filter(s -> s != null && !s.isBlank());
    }

    /**
     * 获取站点配置
     */
    public SiteConfigVO getSiteConfig() {
        SiteConfigVO vo = new SiteConfigVO();
        
        // 获取站点名称
        siteConfigRepository.findByConfigKey(SITE_NAME)
            .ifPresent(config -> vo.setSiteName(config.getConfigValue()));
        
        // 获取站点描述
        siteConfigRepository.findByConfigKey(SITE_DESCRIPTION)
            .ifPresent(config -> vo.setSiteDescription(config.getConfigValue()));
        
        // 获取站点URL
        siteConfigRepository.findByConfigKey(SITE_URL)
            .ifPresent(config -> vo.setSiteUrl(config.getConfigValue()));
        
        // 检查是否已安装
        Optional<SiteConfig> installedConfig = siteConfigRepository.findByConfigKey(INSTALLED);
        vo.setInstalled(installedConfig.isPresent() && "true".equals(installedConfig.get().getConfigValue()));

        // Dandan 配置
        siteConfigRepository.findByConfigKey(DANDAN_APP_ID)
            .ifPresent(config -> vo.setDandanAppId(config.getConfigValue()));
        String dandanAppSecret = getConfigValue(DANDAN_APP_SECRET);
        vo.setDandanAppSecretConfigured(dandanAppSecret != null && !dandanAppSecret.isBlank());
        vo.setDandanBaseUrl(getDandanBaseUrl());
        siteConfigRepository.findByConfigKey(RESOURCE_NODE_BASE_URL)
            .ifPresent(config -> vo.setResourceNodeBaseUrl(config.getConfigValue()));
        siteConfigRepository.findByConfigKey(RESOURCE_DOWNLOAD_TEMP_DIR)
            .ifPresent(config -> vo.setResourceDownloadTempDir(config.getConfigValue()));
        vo.setResourceDownloadMaxConcurrency(getResourceDownloadMaxConcurrency());
        vo.setResourceDownloadLimitKbps(getResourceDownloadLimitKbps());
        vo.setResourceUploadLimitKbps(getResourceUploadLimitKbps());
        vo.setResourceSeedTimeSeconds(getResourceSeedTimeSeconds());
        vo.setResourceDownloadStallTimeoutSeconds(getResourceDownloadStallTimeoutSeconds());
        vo.setResourceCustomTrackers(getResourceCustomTrackers());
        vo.setResourceTrackerListUrl(getResourceTrackerListUrl());
        vo.setResourceNodeProxyHost(getResourceNodeProxyHost());
        vo.setResourceNodeProxyPort(getResourceNodeProxyPort());
        vo.setRssProxyHost(getRssProxyHost());
        vo.setRssProxyPort(getRssProxyPort());
        vo.setBangumiMirrorBaseUrl(getBangumiMirrorBaseUrl());
        vo.setBangumiNextMirrorBaseUrl(getBangumiNextMirrorBaseUrl());
        vo.setBangumiMirrorImageBaseUrl(getBangumiMirrorImageBaseUrl());
        vo.setBangumiNetworkMode(getBangumiNetworkMode());
        vo.setBangumiImageServing(getBangumiImageServing());
        vo.setBangumiEchDohUrl(getBangumiEchDohUrl());
        vo.setBangumiEchDohFallbackUrls(getBangumiEchDohFallbackUrls());
        vo.setBangumiProxyType(getBangumiProxyType());
        vo.setBangumiProxyHost(getBangumiProxyHost());
        vo.setBangumiProxyPort(getBangumiProxyPort());
        vo.setBangumiProxyUsername(getBangumiProxyUsername());
        String bangumiProxyPassword = getConfigValue(BANGUMI_PROXY_PASSWORD);
        vo.setBangumiProxyPasswordConfigured(bangumiProxyPassword != null && !bangumiProxyPassword.isBlank());

        vo.setAuthRegisterEnabled(isRegisterEnabled());
        vo.setRemoteAccessEnabled(isRemoteAccessEnabled());
        vo.setRemoteAccessTokenRequired(isRemoteAccessTokenRequired());
        vo.setRemoteAccessRequiredRole(getRemoteAccessRequiredRole());
        vo.setSmtpHost(getConfigValue(SMTP_HOST));
        vo.setSmtpPort(parseInt(getConfigValue(SMTP_PORT), null));
        vo.setSmtpUsername(getConfigValue(SMTP_USERNAME));
        vo.setSmtpFromEmail(getConfigValue(SMTP_FROM_EMAIL));
        vo.setSmtpFromName(getConfigValue(SMTP_FROM_NAME));
        vo.setSmtpSslEnabled(getBooleanConfig(SMTP_SSL_ENABLED, true));
        vo.setSmtpStarttlsEnabled(getBooleanConfig(SMTP_STARTTLS_ENABLED, false));
        String smtpPassword = getConfigValue(SMTP_PASSWORD);
        vo.setSmtpPasswordConfigured(smtpPassword != null && !smtpPassword.isBlank());

        vo.setThumbnailPlaybackEnabled(isThumbnailPlaybackEnabled());

        vo.setAutoFillEnabled(isAutoFillEnabled());
        vo.setAutoFillMinRole(getAutoFillMinRole());
        vo.setAutoFillLibraryId(getAutoFillLibraryId());
        vo.setAutoFillMinResolution(getAutoFillMinResolution());
        vo.setAutoFillSubtitleLanguages(getAutoFillSubtitleLanguages());
        vo.setAutoFillSubtitleModes(getAutoFillSubtitleModes());
        vo.setAutoFillPreferredSubgroups(getAutoFillPreferredSubgroups());
        vo.setAutoFillExcludedSubgroups(getAutoFillExcludedSubgroups());
        vo.setAutoFillAllowMultiSeasonPack(isAutoFillAllowMultiSeasonPack());
        vo.setAutoFillCheckIntervalMinutes(getAutoFillCheckIntervalMinutes());
        vo.setAutoFillExcludeAiring(isAutoFillExcludeAiring());
        vo.setAutoFillMaxDownloadSizeGb(getAutoFillMaxDownloadSizeGb());
        vo.setAutoFillAllowQualityFallback(isAutoFillAllowQualityFallback());
        
        return vo;
    }
    
    /**
     * 设置站点配置和管理员账号（初始化用）
     */
    public void setSiteConfig(SetSiteConfigRequest request) {
        // 设置站点名称
        saveOrUpdateConfig(SITE_NAME, request.getSiteName(), "站点名称");
        
        // 设置站点描述
        saveOrUpdateConfig(SITE_DESCRIPTION, request.getSiteDescription(), "站点描述");
        
        // 设置站点URL
        saveOrUpdateConfig(SITE_URL, request.getSiteUrl(), "站点URL");
        
        // 设置已安装标记
        saveOrUpdateConfig(INSTALLED, "true", "安装标记");
        
        // 创建管理员账号
        userService.createAdminUser(request.getAdminUsername(), request.getAdminPassword(), "example@example.com");

        // Dandan 配置（可选）
        if (request.getDandanAppId() != null) {
            saveOrUpdateConfig(DANDAN_APP_ID, request.getDandanAppId(), "Dandan 应用 ID");
            cachedDandanAppId = request.getDandanAppId();
        }
        if (request.getDandanAppSecret() != null && !request.getDandanAppSecret().isBlank()) {
            saveOrUpdateConfig(DANDAN_APP_SECRET, request.getDandanAppSecret(), "Dandan 应用密钥");
            cachedDandanAppSecret = request.getDandanAppSecret();
        }
        saveOrUpdateConfig(DANDAN_BASE_URL, normalizeDandanBaseUrl(request.getDandanBaseUrl()), "Dandan API 地址");

        saveOrUpdateConfig(
            AUTH_REGISTER_ENABLED,
            String.valueOf(Boolean.TRUE.equals(request.getAuthRegisterEnabled())),
            "是否开放注册"
        );

        saveOrUpdateConfig(
            REMOTE_ACCESS_ENABLED,
            String.valueOf(Boolean.TRUE.equals(request.getRemoteAccessEnabled())),
            "是否开启 API v1 远程访问"
        );
        saveOrUpdateConfig(
            REMOTE_ACCESS_TOKEN_REQUIRED,
            String.valueOf(Boolean.TRUE.equals(request.getRemoteAccessTokenRequired())),
            "API v1 远程访问是否需要授权"
        );
        saveOrUpdateConfig(
            REMOTE_ACCESS_REQUIRED_ROLE,
            normalizeRemoteAccessRole(request.getRemoteAccessRequiredRole()),
            "API v1 授权所需角色代码"
        );

        if (request.getSmtpHost() != null) {
            saveOrUpdateConfig(SMTP_HOST, request.getSmtpHost(), "SMTP 主机");
        }
        if (request.getSmtpPort() != null) {
            saveOrUpdateConfig(SMTP_PORT, String.valueOf(request.getSmtpPort()), "SMTP 端口");
        }
        if (request.getSmtpUsername() != null) {
            saveOrUpdateConfig(SMTP_USERNAME, request.getSmtpUsername(), "SMTP 用户名");
        }
        if (request.getSmtpPassword() != null && !request.getSmtpPassword().isBlank()) {
            saveOrUpdateConfig(SMTP_PASSWORD, request.getSmtpPassword(), "SMTP 密码");
        }
        if (request.getSmtpFromEmail() != null) {
            saveOrUpdateConfig(SMTP_FROM_EMAIL, request.getSmtpFromEmail(), "SMTP 发件邮箱");
        }
        if (request.getSmtpFromName() != null) {
            saveOrUpdateConfig(SMTP_FROM_NAME, request.getSmtpFromName(), "SMTP 发件人");
        }
        if (request.getSmtpSslEnabled() != null) {
            saveOrUpdateConfig(SMTP_SSL_ENABLED, String.valueOf(request.getSmtpSslEnabled()), "SMTP SSL 开关");
        }
        if (request.getSmtpStarttlsEnabled() != null) {
            saveOrUpdateConfig(SMTP_STARTTLS_ENABLED, String.valueOf(request.getSmtpStarttlsEnabled()), "SMTP STARTTLS 开关");
        }

        saveOrUpdateConfig(MAIL_CODE_EXPIRE_SECONDS, "300", "邮箱验证码过期秒数");
        saveOrUpdateConfig(MAIL_SEND_COOLDOWN_SECONDS, "60", "邮箱验证码发送冷却秒数");
        saveOrUpdateConfig(MAIL_SEND_DAILY_LIMIT_PER_IP, "30", "单 IP 每日邮箱验证码发送上限");
        saveOrUpdateConfig(MAIL_SEND_DAILY_LIMIT_PER_EMAIL, "10", "单邮箱每日验证码发送上限");
        saveOrUpdateConfig(REGISTER_DAILY_LIMIT_PER_IP, "20", "单 IP 每日注册上限");
    }
    
    /**
     * 更新站点配置
     */
    public void updateSiteConfig(UpdateSiteConfigRequest request) {
        if (request.getSiteName() != null) {
            saveOrUpdateConfig(SITE_NAME, request.getSiteName(), "站点名称");
        }
        if (request.getSiteDescription() != null) {
            saveOrUpdateConfig(SITE_DESCRIPTION, request.getSiteDescription(), "站点描述");
        }
        if (request.getSiteUrl() != null) {
            saveOrUpdateConfig(SITE_URL, request.getSiteUrl(), "站点URL");
        }
        if (request.getDandanAppId() != null) {
            saveOrUpdateConfig(DANDAN_APP_ID, request.getDandanAppId(), "Dandan 应用 ID");
            cachedDandanAppId = request.getDandanAppId();
        }
        if (request.getDandanAppSecret() != null && !request.getDandanAppSecret().isBlank()) {
            saveOrUpdateConfig(DANDAN_APP_SECRET, request.getDandanAppSecret(), "Dandan 应用密钥");
            cachedDandanAppSecret = request.getDandanAppSecret();
        }
        if (request.getDandanBaseUrl() != null) {
            saveOrUpdateConfig(DANDAN_BASE_URL, normalizeDandanBaseUrl(request.getDandanBaseUrl()), "Dandan API 地址");
        }
        if (request.getResourceNodeBaseUrl() != null) {
            saveOrUpdateConfig(RESOURCE_NODE_BASE_URL, request.getResourceNodeBaseUrl(), "资源搜索节点地址");
        }
        if (request.getResourceDownloadTempDir() != null) {
            saveOrUpdateConfig(RESOURCE_DOWNLOAD_TEMP_DIR, request.getResourceDownloadTempDir(), "下载暂存目录");
        }
        if (request.getResourceDownloadMaxConcurrency() != null) {
            saveOrUpdateConfig(
                RESOURCE_DOWNLOAD_MAX_CONCURRENCY,
                String.valueOf(Math.max(1, request.getResourceDownloadMaxConcurrency())),
                "下载并发上限"
            );
        }
        if (request.getResourceDownloadLimitKbps() != null) {
            saveOrUpdateConfig(
                RESOURCE_DOWNLOAD_LIMIT_KBPS,
                String.valueOf(Math.max(0, request.getResourceDownloadLimitKbps())),
                "下载限速 KB/s"
            );
        }
        if (request.getResourceUploadLimitKbps() != null) {
            saveOrUpdateConfig(
                RESOURCE_UPLOAD_LIMIT_KBPS,
                String.valueOf(Math.max(0, request.getResourceUploadLimitKbps())),
                "上传限速 KB/s"
            );
        }
        if (request.getResourceSeedTimeSeconds() != null) {
            saveOrUpdateConfig(
                RESOURCE_SEED_TIME_SECONDS,
                String.valueOf(Math.max(0, request.getResourceSeedTimeSeconds())),
                "下载完成后做种时长（秒）"
            );
        }
        if (request.getResourceDownloadStallTimeoutSeconds() != null) {
            saveOrUpdateConfig(
                RESOURCE_DOWNLOAD_STALL_TIMEOUT_SECONDS,
                String.valueOf(Math.max(0, request.getResourceDownloadStallTimeoutSeconds())),
                "下载停滞判定时长（秒）"
            );
        }
        if (request.getResourceCustomTrackers() != null) {
            saveOrUpdateConfig(RESOURCE_CUSTOM_TRACKERS, request.getResourceCustomTrackers(), "新任务附加 Tracker");
        }
        if (request.getResourceTrackerListUrl() != null) {
            saveOrUpdateConfig(RESOURCE_TRACKER_LIST_URL, request.getResourceTrackerListUrl(), "Tracker 列表订阅地址");
        }
        if (request.getResourceNodeProxyHost() != null) {
            saveOrUpdateConfig(RESOURCE_NODE_PROXY_HOST, request.getResourceNodeProxyHost(), "资源节点请求代理主机");
        }
        if (request.getResourceNodeProxyPort() != null) {
            saveOrUpdateConfig(RESOURCE_NODE_PROXY_PORT, String.valueOf(Math.max(0, request.getResourceNodeProxyPort())), "资源节点请求代理端口");
        }
        if (request.getRssProxyHost() != null) {
            saveOrUpdateConfig(RSS_PROXY_HOST, request.getRssProxyHost(), "RSS 请求代理主机");
        }
        if (request.getRssProxyPort() != null) {
            saveOrUpdateConfig(RSS_PROXY_PORT, String.valueOf(Math.max(0, request.getRssProxyPort())), "RSS 请求代理端口");
        }
        applyBangumiNetworkConfig(request);
        if (request.getAuthRegisterEnabled() != null) {
            saveOrUpdateConfig(AUTH_REGISTER_ENABLED, String.valueOf(request.getAuthRegisterEnabled()), "是否开放注册");
        }
        if (request.getRemoteAccessEnabled() != null) {
            saveOrUpdateConfig(REMOTE_ACCESS_ENABLED, String.valueOf(request.getRemoteAccessEnabled()), "是否开启 API v1 远程访问");
        }
        if (request.getRemoteAccessTokenRequired() != null) {
            saveOrUpdateConfig(REMOTE_ACCESS_TOKEN_REQUIRED, String.valueOf(request.getRemoteAccessTokenRequired()), "API v1 远程访问是否需要授权");
        }
        if (request.getRemoteAccessRequiredRole() != null) {
            saveOrUpdateConfig(REMOTE_ACCESS_REQUIRED_ROLE, normalizeRemoteAccessRole(request.getRemoteAccessRequiredRole()), "API v1 授权所需角色代码");
        }
        if (request.getSmtpHost() != null) {
            saveOrUpdateConfig(SMTP_HOST, request.getSmtpHost(), "SMTP 主机");
        }
        if (request.getSmtpPort() != null) {
            saveOrUpdateConfig(SMTP_PORT, String.valueOf(request.getSmtpPort()), "SMTP 端口");
        }
        if (request.getSmtpUsername() != null) {
            saveOrUpdateConfig(SMTP_USERNAME, request.getSmtpUsername(), "SMTP 用户名");
        }
        if (request.getSmtpPassword() != null && !request.getSmtpPassword().isBlank()) {
            saveOrUpdateConfig(SMTP_PASSWORD, request.getSmtpPassword(), "SMTP 密码");
        }
        if (request.getSmtpFromEmail() != null) {
            saveOrUpdateConfig(SMTP_FROM_EMAIL, request.getSmtpFromEmail(), "SMTP 发件邮箱");
        }
        if (request.getSmtpFromName() != null) {
            saveOrUpdateConfig(SMTP_FROM_NAME, request.getSmtpFromName(), "SMTP 发件人");
        }
        if (request.getSmtpSslEnabled() != null) {
            saveOrUpdateConfig(SMTP_SSL_ENABLED, String.valueOf(request.getSmtpSslEnabled()), "SMTP SSL 开关");
        }
        if (request.getSmtpStarttlsEnabled() != null) {
            saveOrUpdateConfig(SMTP_STARTTLS_ENABLED, String.valueOf(request.getSmtpStarttlsEnabled()), "SMTP STARTTLS 开关");
        }
        if (request.getThumbnailPlaybackEnabled() != null) {
            saveOrUpdateConfig(THUMBNAIL_PLAYBACK_ENABLED, String.valueOf(request.getThumbnailPlaybackEnabled()), "生成播放缩略图开关");
        }
        if (request.getAutoFillEnabled() != null) {
            saveOrUpdateConfig(AUTO_FILL_ENABLED, String.valueOf(request.getAutoFillEnabled()), "是否启用自动补全追番");
        }
        if (request.getAutoFillMinRole() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_MIN_ROLE,
                RoleLevels.normalizeRole(request.getAutoFillMinRole(), RoleLevels.ADVANCED_USER),
                "自动补全追番所需的最低角色层级"
            );
        }
        if (request.getAutoFillLibraryId() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_LIBRARY_ID,
                request.getAutoFillLibraryId() > 0 ? String.valueOf(request.getAutoFillLibraryId()) : "",
                "自动补全追番使用的媒体库 ID"
            );
        }
        if (request.getAutoFillMinResolution() != null) {
            int resolution = request.getAutoFillMinResolution();
            if (resolution != 480 && resolution != 720 && resolution != 1080 && resolution != 2160) {
                throw new IllegalArgumentException("自动补全最低分辨率仅支持 480 / 720 / 1080 / 2160");
            }
            saveOrUpdateConfig(AUTO_FILL_MIN_RESOLUTION, String.valueOf(resolution), "自动补全追番最低分辨率");
        }
        if (request.getAutoFillSubtitleLanguages() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_SUBTITLE_LANGUAGES,
                joinLanguages(request.getAutoFillSubtitleLanguages()),
                "自动补全追番可接受的字幕语言"
            );
        }
        if (request.getAutoFillSubtitleModes() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_SUBTITLE_MODES,
                joinNormalized(request.getAutoFillSubtitleModes(), true),
                "自动补全追番可接受的字幕模式"
            );
        }
        if (request.getAutoFillPreferredSubgroups() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_PREFERRED_SUBGROUPS,
                joinNormalized(request.getAutoFillPreferredSubgroups(), false),
                "自动补全追番优先字幕组"
            );
        }
        if (request.getAutoFillExcludedSubgroups() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_EXCLUDED_SUBGROUPS,
                joinNormalized(request.getAutoFillExcludedSubgroups(), false),
                "自动补全追番排除字幕组"
            );
        }
        if (request.getAutoFillAllowMultiSeasonPack() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_ALLOW_MULTI_SEASON_PACK,
                String.valueOf(request.getAutoFillAllowMultiSeasonPack()),
                "自动补全是否允许跨季合集"
            );
        }
        if (request.getAutoFillCheckIntervalMinutes() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_CHECK_INTERVAL_MINUTES,
                String.valueOf(Math.max(1, request.getAutoFillCheckIntervalMinutes())),
                "自动补全追番检查间隔（分钟）"
            );
        }
        if (request.getAutoFillExcludeAiring() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_EXCLUDE_AIRING,
                String.valueOf(request.getAutoFillExcludeAiring()),
                "自动补全是否排除连载中的番剧"
            );
        }
        if (request.getAutoFillMaxDownloadSizeGb() != null) {
            double sizeGb = request.getAutoFillMaxDownloadSizeGb();
            if (Double.isNaN(sizeGb) || Double.isInfinite(sizeGb) || sizeGb < 0) {
                throw new IllegalArgumentException("自动补全资源体积上限不能小于 0");
            }
            saveOrUpdateConfig(
                AUTO_FILL_MAX_DOWNLOAD_SIZE_GB,
                String.valueOf(sizeGb),
                "单个自动补全资源最大体积（GB），0 表示不限制"
            );
        }
        if (request.getAutoFillAllowQualityFallback() != null) {
            saveOrUpdateConfig(
                AUTO_FILL_ALLOW_QUALITY_FALLBACK,
                String.valueOf(request.getAutoFillAllowQualityFallback()),
                "目标画质均不符合时是否允许降低画质匹配"
            );
        }
    }

    public boolean isRegisterEnabled() {
        return getBooleanConfig(AUTH_REGISTER_ENABLED, false);
    }

    public boolean isRemoteAccessEnabled() {
        return getBooleanConfig(REMOTE_ACCESS_ENABLED, false);
    }

    public boolean isRemoteAccessTokenRequired() {
        return getBooleanConfig(REMOTE_ACCESS_TOKEN_REQUIRED, false);
    }

    public String getRemoteAccessRequiredRole() {
        return normalizeRemoteAccessRole(getConfigValue(REMOTE_ACCESS_REQUIRED_ROLE));
    }

    public int getMailCodeExpireSeconds() {
        return getIntConfig(MAIL_CODE_EXPIRE_SECONDS, 300);
    }

    public int getMailSendCooldownSeconds() {
        return getIntConfig(MAIL_SEND_COOLDOWN_SECONDS, 60);
    }

    public int getMailSendDailyLimitPerIp() {
        return getIntConfig(MAIL_SEND_DAILY_LIMIT_PER_IP, 30);
    }

    public int getMailSendDailyLimitPerEmail() {
        return getIntConfig(MAIL_SEND_DAILY_LIMIT_PER_EMAIL, 10);
    }

    public int getRegisterDailyLimitPerIp() {
        return getIntConfig(REGISTER_DAILY_LIMIT_PER_IP, 20);
    }

    public String getResourceNodeBaseUrl() {
        return getConfigValue(RESOURCE_NODE_BASE_URL);
    }

    public String getResourceDownloadTempDir() {
        return getConfigValue(RESOURCE_DOWNLOAD_TEMP_DIR);
    }

    public int getResourceDownloadMaxConcurrency() {
        return getIntConfig(RESOURCE_DOWNLOAD_MAX_CONCURRENCY, 2);
    }

    public int getResourceDownloadLimitKbps() {
        return getIntConfig(RESOURCE_DOWNLOAD_LIMIT_KBPS, 0);
    }

    public int getResourceUploadLimitKbps() {
        return getIntConfig(RESOURCE_UPLOAD_LIMIT_KBPS, 0);
    }

    public int getResourceSeedTimeSeconds() {
        return getIntConfig(RESOURCE_SEED_TIME_SECONDS, 0);
    }

    public int getResourceDownloadStallTimeoutSeconds() {
        return getIntConfig(RESOURCE_DOWNLOAD_STALL_TIMEOUT_SECONDS, 6 * 60 * 60);
    }

    public String getResourceCustomTrackers() {
        return getConfigValue(RESOURCE_CUSTOM_TRACKERS);
    }

    public String getResourceTrackerListUrl() {
        return getConfigValue(RESOURCE_TRACKER_LIST_URL);
    }

    public String getResourceNodeProxyHost() {
        return getConfigValue(RESOURCE_NODE_PROXY_HOST);
    }

    public Integer getResourceNodeProxyPort() {
        return parseInt(getConfigValue(RESOURCE_NODE_PROXY_PORT), 0);
    }

    public String getRssProxyHost() {
        return getConfigValue(RSS_PROXY_HOST);
    }

    public Integer getRssProxyPort() {
        return parseInt(getConfigValue(RSS_PROXY_PORT), 0);
    }

    public String getBangumiMirrorBaseUrl() {
        String url = getConfigValue(BANGUMI_MIRROR_BASE_URL);
        return url == null ? null : url.trim();
    }

    public String getBangumiNextMirrorBaseUrl() {
        String url = getConfigValue(BANGUMI_NEXT_MIRROR_BASE_URL);
        return url == null ? null : url.trim();
    }

    /**
     * 镜像图片 CDN 基址（可选）。
     * <p>留空时按 {@code api.x → lain.x} 惯例推导，故大多数镜像无需填写。</p>
     */
    public String getBangumiMirrorImageBaseUrl() {
        String url = getConfigValue(BANGUMI_MIRROR_IMAGE_BASE_URL);
        return url == null ? null : url.trim();
    }

    /**
     * Bangumi 网络方案：ECH / PROXY / MIRROR。
     * <p>读取时统一归一化为大写，兼容历史/手工写入的小写值与旧版 DOH。</p>
     */
    public String getBangumiNetworkMode() {
        String raw = getConfigValue(BANGUMI_NETWORK_MODE);
        if (raw == null || raw.isBlank()) {
            return "MIRROR";
        }
        return normalizeNetworkMode(raw);
    }

    /**
     * 图片下发方式由网络方案固定推导：ECH/PROXY 服务端代理缓存，MIRROR 客户端直连。
     * 旧的独立开关不再生效，避免出现"ECH + 客户端直连图片"这种自相矛盾的组合。
     */
    public String getBangumiImageServing() {
        return "MIRROR".equals(getBangumiNetworkMode()) ? "CLIENT_DIRECT" : "SERVER_CACHE";
    }

    /**
     * 历史 v1 默认 DoH 端点。旧版把 DoH 当成"ECH 方案"，且该默认值解析结果被污染；
     * 升级时视同未配置，让新的 ECH 配置解析默认值接管。
     */
    private static final String LEGACY_DEFAULT_DOH_URL = "https://dns.alidns.com/resolve";
    private static final String LEGACY_DEFAULT_DOH_FALLBACKS =
            "https://doh.pub/dns-query,https://cloudflare-dns.com/dns-query";

    /**
     * ECH 配置解析端点（DoH）。只用于取 cloudflare-ech.com 的 HTTPS 记录，
     * 不是 ECH 本身，也不用于解析 Bangumi 目标域名。
     */
    public String getBangumiEchDohUrl() {
        String url = getConfigValue(BANGUMI_ECH_DOH_URL);
        if (url == null || url.isBlank()) {
            url = getConfigValue(LEGACY_BANGUMI_DOH_URL);
        }
        if (url == null || url.isBlank()
                || LEGACY_DEFAULT_DOH_URL.equals(url.trim())) {
            return xyz.ezsky.anilink.service.bangumi.BangumiNetworkSettingsResolver.DEFAULT_DOH_URL;
        }
        return url.trim();
    }

    public String getBangumiEchDohFallbackUrls() {
        String urls = getConfigValue(BANGUMI_ECH_DOH_FALLBACK_URLS);
        if (urls == null || urls.isBlank()) {
            urls = getConfigValue(LEGACY_BANGUMI_DOH_FALLBACK_URLS);
        }
        if (urls == null || urls.isBlank()
                || LEGACY_DEFAULT_DOH_FALLBACKS.equals(urls.trim())) {
            return xyz.ezsky.anilink.service.bangumi.BangumiNetworkSettingsResolver.DEFAULT_DOH_FALLBACKS;
        }
        return urls.trim();
    }

    public String getBangumiProxyType() {
        String type = getConfigValue(BANGUMI_PROXY_TYPE);
        if (type == null || type.isBlank()) {
            return "HTTP";
        }
        return normalizeProxyType(type);
    }

    public String getBangumiProxyHost() {
        String host = getConfigValue(BANGUMI_PROXY_HOST);
        return host == null ? null : host.trim();
    }

    public Integer getBangumiProxyPort() {
        return parseInt(getConfigValue(BANGUMI_PROXY_PORT), 0);
    }

    public String getBangumiProxyUsername() {
        String username = getConfigValue(BANGUMI_PROXY_USERNAME);
        return username == null ? null : username.trim();
    }

    public String getBangumiProxyPassword() {
        return getConfigValue(BANGUMI_PROXY_PASSWORD);
    }

    public SmtpSettings getSmtpSettings() {
        String host = getConfigValue(SMTP_HOST);
        Integer port = parseInt(getConfigValue(SMTP_PORT), null);
        String username = getConfigValue(SMTP_USERNAME);
        String password = getConfigValue(SMTP_PASSWORD);
        String fromEmail = getConfigValue(SMTP_FROM_EMAIL);
        String fromName = getConfigValue(SMTP_FROM_NAME);
        boolean sslEnabled = getBooleanConfig(SMTP_SSL_ENABLED, true);
        boolean starttlsEnabled = getBooleanConfig(SMTP_STARTTLS_ENABLED, false);
        return new SmtpSettings(host, port, username, password, fromEmail, fromName, sslEnabled, starttlsEnabled);
    }

    public boolean isThumbnailPlaybackEnabled() {
        return getBooleanConfig(THUMBNAIL_PLAYBACK_ENABLED, false);
    }

    public boolean isAutoFillEnabled() {
        return getBooleanConfig(AUTO_FILL_ENABLED, false);
    }

    public String getAutoFillMinRole() {
        return RoleLevels.normalizeRole(getConfigValue(AUTO_FILL_MIN_ROLE), RoleLevels.ADVANCED_USER);
    }

    public Long getAutoFillLibraryId() {
        String value = getConfigValue(AUTO_FILL_LIBRARY_ID);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public int getAutoFillMinResolution() {
        return getIntConfig(AUTO_FILL_MIN_RESOLUTION, 1080);
    }

    public List<String> getAutoFillSubtitleLanguages() {
        return parseListConfig(AUTO_FILL_SUBTITLE_LANGUAGES, List.of("zh-Hans", "zh-Hant"));
    }

    public List<String> getAutoFillSubtitleModes() {
        return parseListConfig(AUTO_FILL_SUBTITLE_MODES, List.of("embedded", "external", "unknown"));
    }

    public List<String> getAutoFillPreferredSubgroups() {
        return parseListConfig(AUTO_FILL_PREFERRED_SUBGROUPS, List.of());
    }

    public List<String> getAutoFillExcludedSubgroups() {
        return parseListConfig(AUTO_FILL_EXCLUDED_SUBGROUPS, List.of());
    }

    public boolean isAutoFillAllowMultiSeasonPack() {
        return getBooleanConfig(AUTO_FILL_ALLOW_MULTI_SEASON_PACK, false);
    }

    public int getAutoFillCheckIntervalMinutes() {
        return Math.max(1, getIntConfig(AUTO_FILL_CHECK_INTERVAL_MINUTES, 30));
    }

    public boolean isAutoFillExcludeAiring() {
        return getBooleanConfig(AUTO_FILL_EXCLUDE_AIRING, false);
    }

    public double getAutoFillMaxDownloadSizeGb() {
        String value = getConfigValue(AUTO_FILL_MAX_DOWNLOAD_SIZE_GB);
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            double parsed = Double.parseDouble(value.trim());
            return Double.isFinite(parsed) && parsed > 0 ? parsed : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public boolean isAutoFillAllowQualityFallback() {
        return getBooleanConfig(AUTO_FILL_ALLOW_QUALITY_FALLBACK, false);
    }

    public AutoFillPreferences getAutoFillPreferences() {
        return new AutoFillPreferences(
                isAutoFillEnabled(),
                getAutoFillMinRole(),
                getAutoFillLibraryId(),
                getAutoFillMinResolution(),
                new LinkedHashSet<>(getAutoFillSubtitleLanguages()),
                new LinkedHashSet<>(getAutoFillSubtitleModes()),
                getAutoFillPreferredSubgroups(),
                getAutoFillExcludedSubgroups(),
                isAutoFillAllowMultiSeasonPack(),
                getAutoFillCheckIntervalMinutes(),
                isAutoFillExcludeAiring(),
                getAutoFillMaxDownloadSizeGb(),
                isAutoFillAllowQualityFallback()
        );
    }

    private List<String> parseListConfig(String key, List<String> defaultValue) {
        String raw = getConfigValue(key);
        if (raw == null) {
            return defaultValue;
        }
        if (raw.isBlank()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (String item : raw.split("[,\\r\\n]+")) {
            if (item != null && !item.isBlank()) {
                values.add(item.trim());
            }
        }
        return new ArrayList<>(values);
    }

    private String joinNormalized(List<String> values, boolean lowercase) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null) {
                continue;
            }
            String item = value.trim();
            if (item.isEmpty()) {
                continue;
            }
            if (lowercase) {
                item = item.toLowerCase(Locale.ROOT);
            }
            normalized.add(item);
        }
        return String.join(",", normalized);
    }

    private String joinLanguages(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String item = value.trim().toLowerCase(Locale.ROOT);
            if (item.equals("zh-hans") || item.equals("zh_hans") || item.equals("chs") || item.equals("gb")) {
                normalized.add("zh-Hans");
            } else if (item.equals("zh-hant") || item.equals("zh_hant") || item.equals("cht") || item.equals("big5")) {
                normalized.add("zh-Hant");
            }
        }
        return String.join(",", normalized);
    }

    private boolean getBooleanConfig(String key, boolean defaultValue) {
        String value = getConfigValue(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(value);
    }

    private int getIntConfig(String key, int defaultValue) {
        return parseInt(getConfigValue(key), defaultValue);
    }

    private Integer parseInt(String value, Integer defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private String getConfigValue(String key) {
        return siteConfigRepository.findByConfigKey(key)
            .map(SiteConfig::getConfigValue)
            .orElse(null);
    }

    private String normalizeRemoteAccessRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return "user";
        }
        return roleCode.trim();
    }

    private String normalizeDandanBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return DEFAULT_DANDAN_BASE_URL;
        }
        return baseUrl.trim();
    }
    
    /**
     * 应用 Bangumi 网络方案相关配置。
     *
     * <p>与旧实现的关键区别：这里<b>不再</b>触发任何"封面地址自愈"。
     * 数据库只保存上游原始 URL，方案切换在 VO 组装时按需映射，
     * 因此切方案是纯粹的配置行为，零数据写入。</p>
     */
    private void applyBangumiNetworkConfig(UpdateSiteConfigRequest request) {
        boolean networkChanged = false;

        if (request.getBangumiNetworkMode() != null) {
            String mode = normalizeNetworkMode(request.getBangumiNetworkMode());
            saveOrUpdateConfig(BANGUMI_NETWORK_MODE, mode, "Bangumi 网络方案（ECH/PROXY/MIRROR）");
            networkChanged = true;
        }
        if (request.getBangumiEchDohUrl() != null) {
            saveOrUpdateConfig(BANGUMI_ECH_DOH_URL, request.getBangumiEchDohUrl().trim(), "Bangumi ECH 配置解析主端点（DoH）");
            networkChanged = true;
        }
        if (request.getBangumiEchDohFallbackUrls() != null) {
            saveOrUpdateConfig(BANGUMI_ECH_DOH_FALLBACK_URLS, request.getBangumiEchDohFallbackUrls().trim(), "Bangumi ECH 配置解析备用端点（DoH）");
            networkChanged = true;
        }
        if (request.getBangumiProxyType() != null) {
            saveOrUpdateConfig(BANGUMI_PROXY_TYPE, normalizeProxyType(request.getBangumiProxyType()), "Bangumi 代理类型");
            networkChanged = true;
        }
        if (request.getBangumiProxyHost() != null) {
            saveOrUpdateConfig(BANGUMI_PROXY_HOST, request.getBangumiProxyHost().trim(), "Bangumi 代理主机");
            networkChanged = true;
        }
        if (request.getBangumiProxyPort() != null) {
            saveOrUpdateConfig(BANGUMI_PROXY_PORT,
                    String.valueOf(Math.max(0, request.getBangumiProxyPort())), "Bangumi 代理端口");
            networkChanged = true;
        }
        if (request.getBangumiProxyUsername() != null) {
            saveOrUpdateConfig(BANGUMI_PROXY_USERNAME, request.getBangumiProxyUsername().trim(), "Bangumi 代理用户名");
            networkChanged = true;
        }
        if (request.getBangumiProxyPassword() != null && !request.getBangumiProxyPassword().isBlank()) {
            saveOrUpdateConfig(BANGUMI_PROXY_PASSWORD, request.getBangumiProxyPassword(), "Bangumi 代理密码");
            networkChanged = true;
        }
        if (request.getBangumiMirrorBaseUrl() != null) {
            saveOrUpdateConfig(BANGUMI_MIRROR_BASE_URL, request.getBangumiMirrorBaseUrl().trim(), "Bangumi API 镜像地址");
            networkChanged = true;
        }
        if (request.getBangumiNextMirrorBaseUrl() != null) {
            saveOrUpdateConfig(BANGUMI_NEXT_MIRROR_BASE_URL, request.getBangumiNextMirrorBaseUrl().trim(), "Bangumi Next API 镜像地址");
            networkChanged = true;
        }
        if (request.getBangumiMirrorImageBaseUrl() != null) {
            saveOrUpdateConfig(BANGUMI_MIRROR_IMAGE_BASE_URL, request.getBangumiMirrorImageBaseUrl().trim(), "Bangumi 镜像图片 CDN 基址");
            networkChanged = true;
        }

        if (networkChanged) {
            // 让出口客户端按新配置重建
            bangumiHttpClientProvider.invalidate();
        }
    }

    private String normalizeNetworkMode(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (value) {
            case "DOH", "ECH" -> "ECH";
            case "PROXY" -> "PROXY";
            default -> "MIRROR";
        };
    }

    private String normalizeProxyType(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.ROOT);
        return "SOCKS".equals(value) ? "SOCKS" : "HTTP";
    }

    /**
     * 保存或更新配置
     */
    private void saveOrUpdateConfig(String key, String value, String description) {
        Optional<SiteConfig> configOpt = siteConfigRepository.findByConfigKey(key);
        
        if (configOpt.isPresent()) {
            // 更新现有配置
            SiteConfig config = configOpt.get();
            config.setConfigValue(value);
            siteConfigRepository.save(config);
        } else {
            // 创建新配置
            SiteConfig config = new SiteConfig();
            config.setConfigKey(key);
            config.setConfigValue(value);
            config.setDescription(description);
            siteConfigRepository.save(config);
        }
    }

    /**
     * 获取缓存的 Dandan AppId，如果缓存为空则从数据库加载
     */
    public String getDandanAppId() {
        if (cachedDandanAppId == null) {
            synchronized (this) {
                if (cachedDandanAppId == null) {
                    cachedDandanAppId = siteConfigRepository.findByConfigKey(DANDAN_APP_ID)
                        .map(SiteConfig::getConfigValue)
                        .orElse(null);
                }
            }
        }
        return cachedDandanAppId;
    }

    /**
     * 获取缓存的 Dandan AppSecret，如果缓存为空则从数据库加载
     */
    public String getDandanAppSecret() {
        if (cachedDandanAppSecret == null) {
            synchronized (this) {
                if (cachedDandanAppSecret == null) {
                    cachedDandanAppSecret = siteConfigRepository.findByConfigKey(DANDAN_APP_SECRET)
                        .map(SiteConfig::getConfigValue)
                        .orElse(null);
                }
            }
        }
        return cachedDandanAppSecret;
    }

    public String getDandanBaseUrl() {
        return normalizeDandanBaseUrl(getConfigValue(DANDAN_BASE_URL));
    }

    /**
     * 获取定时任务开关状态。
     *
     * @param taskId 任务 ID
     * @param defaultEnabled 未配置过时的默认值
     */
    public boolean getScheduledTaskEnabled(String taskId, boolean defaultEnabled) {
        String value = getConfigValue(SCHEDULED_TASK_ENABLED_PREFIX + taskId);
        if (value == null || value.isBlank()) {
            return defaultEnabled;
        }
        return Boolean.parseBoolean(value);
    }

    /**
     * 保存定时任务开关状态。
     *
     * @param taskId 任务 ID
     * @param enabled 是否启用
     */
    public void setScheduledTaskEnabled(String taskId, boolean enabled) {
        saveOrUpdateConfig(SCHEDULED_TASK_ENABLED_PREFIX + taskId, String.valueOf(enabled), "定时任务开关");
    }
    
    /**
     * 检查是否已安装
     */
    public boolean isInstalled() {
        Optional<SiteConfig> config = siteConfigRepository.findByConfigKey(INSTALLED);
        return config.isPresent() && "true".equals(config.get().getConfigValue());
    }

    public static class SmtpSettings {
        private final String host;
        private final Integer port;
        private final String username;
        private final String password;
        private final String fromEmail;
        private final String fromName;
        private final Boolean sslEnabled;
        private final Boolean starttlsEnabled;

        public SmtpSettings(
                String host,
                Integer port,
                String username,
                String password,
                String fromEmail,
                String fromName,
                Boolean sslEnabled,
                Boolean starttlsEnabled
        ) {
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
            this.fromEmail = fromEmail;
            this.fromName = fromName;
            this.sslEnabled = sslEnabled;
            this.starttlsEnabled = starttlsEnabled;
        }

        public String getHost() {
            return host;
        }

        public Integer getPort() {
            return port;
        }

        public String getUsername() {
            return username;
        }

        public String getPassword() {
            return password;
        }

        public String getFromEmail() {
            return fromEmail;
        }

        public String getFromName() {
            return fromName;
        }

        public Boolean getSslEnabled() {
            return sslEnabled;
        }

        public Boolean getStarttlsEnabled() {
            return starttlsEnabled;
        }

        public boolean isConfigured() {
            return host != null && !host.isBlank()
                    && port != null
                    && username != null && !username.isBlank()
                    && password != null && !password.isBlank()
                    && fromEmail != null && !fromEmail.isBlank();
        }
    }
}

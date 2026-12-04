package xyz.ezsky.anilink.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * Bangumi 网络方案连通性测试请求。
 *
 * <p>字段全部可选：传了的字段用传入值参与测试（无需先保存），
 * 未传的字段沿用当前已保存配置。</p>
 */
@Data
@Schema(description = "Bangumi 网络方案连通性测试请求")
public class BangumiNetworkTestRequest {

    @Schema(description = "网络方案：DOH / PROXY / MIRROR", example = "DOH")
    private String bangumiNetworkMode;

    @Schema(description = "图片下发方式：SERVER_CACHE / CLIENT_DIRECT", example = "SERVER_CACHE")
    private String bangumiImageServing;

    @Schema(description = "DoH 主端点", example = "https://cloudflare-dns.com/dns-query")
    private String bangumiDohUrl;

    @Schema(description = "DoH 备用端点（逗号分隔）")
    private String bangumiDohFallbackUrls;

    @Schema(description = "DoH 端点直连 IP（host=ip，逗号分隔）")
    private String bangumiDohBootstrapIps;

    @Schema(description = "代理类型：HTTP / SOCKS", example = "HTTP")
    private String bangumiProxyType;

    @Schema(description = "代理主机", example = "127.0.0.1")
    private String bangumiProxyHost;

    @Schema(description = "代理端口", example = "7890")
    private Integer bangumiProxyPort;

    @Schema(description = "代理用户名")
    private String bangumiProxyUsername;

    @Schema(description = "代理密码（仅在本次测试中使用）")
    private String bangumiProxyPassword;

    @Schema(description = "Bangumi API 镜像地址", example = "https://api.bangumi.pro")
    private String bangumiMirrorBaseUrl;

    @Schema(description = "Bangumi Next API 镜像地址", example = "https://next.bangumi.pro")
    private String bangumiNextMirrorBaseUrl;

    @Schema(description = "镜像图片 CDN 基址（可选）", example = "https://lain.bangumi.pro")
    private String bangumiMirrorImageBaseUrl;
}

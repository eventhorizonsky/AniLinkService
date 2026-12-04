package xyz.ezsky.anilink.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.ezsky.anilink.service.bangumi.BangumiImageCacheService;
import xyz.ezsky.anilink.service.bangumi.BangumiImageUrlService;


import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * Bangumi 图片代理端点。
 *
 * <pre>GET /api/images/bgm?u=&lt;urlencoded 上游地址&gt;</pre>
 *
 * <p>用于 "图片走服务器代理" 的两种网络方案（DoH / 代理）。浏览器只与本服务通信，
 * 上游的 DNS 污染、SNI 阻断、镜像可用性问题都由服务端侧的网络方案消化。</p>
 *
 * <p>安全约束（避免退化成任意 URL 开放代理 / SSRF）：
 * <ul>
 *   <li>只接受<b>主机白名单</b>内的地址（Bangumi 官方域 + 当前配置的镜像主机）；</li>
 *   <li>拒绝指向私网 / 回环 / 链路本地地址的请求；</li>
 *   <li>只允许 GET，不转发任何客户端 Cookie / Authorization；</li>
 *   <li>单文件体积上限由缓存服务控制。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/images")
@Log4j2
public class BangumiImageController {

    /** 浏览器侧缓存时长：与磁盘缓存 TTL 解耦，取一个较长值，配合内容寻址（URL 变化才换图）。 */
    private static final CacheControl BROWSER_CACHE = CacheControl.maxAge(Duration.ofDays(30)).cachePublic();

    @Autowired
    private BangumiImageUrlService imageUrlService;

    @Autowired
    private BangumiImageCacheService imageCacheService;

    /**
     * 代理并缓存一张 Bangumi 图片。
     *
     * @param u 上游原始地址（URL 编码）
     * @return 图片字节流；无法服务时返回占位/错误状态
     */
    @GetMapping("/bgm")
    public ResponseEntity<Resource> proxy(@RequestParam("u") String u, HttpServletRequest request) {
        String upstream = validate(u);
        if (upstream == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        // 1. 新鲜缓存直接出磁盘，完全不碰上游
        Optional<Path> fresh = imageCacheService.findFresh(upstream);
        if (fresh.isPresent()) {
            return fileResponse(fresh.get(), upstream, false);
        }

        // 2. 命中负缓存（近期刚失败过）：不再回源，直接用过期文件或快速失败
        if (imageCacheService.isNegativeCached(upstream)) {
            Optional<Path> staleForNegative = imageCacheService.findAny(upstream);
            if (staleForNegative.isPresent()) {
                return fileResponse(staleForNegative.get(), upstream, true);
            }
            log.debug("图片处于负缓存期，跳过回源：{}", upstream);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        // 3. 无新鲜缓存：尝试回源并落盘
        Optional<Path> fetched = imageCacheService.fetchAndStore(upstream);
        if (fetched.isPresent()) {
            return fileResponse(fetched.get(), upstream, false);
        }

        // 4. 回源失败：用过期缓存兜底（上游故障不影响已缓存内容）
        Optional<Path> stale = imageCacheService.findAny(upstream);
        if (stale.isPresent()) {
            log.debug("图片回源失败，使用过期缓存兜底：{}", upstream);
            return fileResponse(stale.get(), upstream, true);
        }

        log.debug("图片不可用（无缓存且回源失败）：{}", upstream);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
    }

    /**
     * 校验入参：必须 http(s)、主机在白名单内、不指向内网。
     *
     * @return 规范化后的上游地址；非法返回 null
     */
    private String validate(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        if (!value.startsWith("https://") && !value.startsWith("http://")) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (Exception e) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        if (isInternalHost(host)) {
            log.warn("拒绝指向内网地址的图片代理请求：{}", host);
            return null;
        }
        if (!imageUrlService.isAllowedHost(host)) {
            log.debug("图片代理主机不在白名单：{}", host);
            return null;
        }
        return value;
    }

    /** 拒私网 / 回环 / 链路本地 / 元数据地址，防 SSRF。 */
    private boolean isInternalHost(String hostname) {
        String host = hostname.toLowerCase(java.util.Locale.ROOT);
        if ("localhost".equals(host) || "0.0.0.0".equals(host)
                || "::1".equals(host) || "[::1]".equals(host)
                || host.endsWith(".local") || host.endsWith(".internal")) {
            return true;
        }
        // IPv4 字面量：判断私网段
        if (host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$")) {
            String[] parts = host.split("\\.");
            try {
                int a = Integer.parseInt(parts[0]);
                int b = Integer.parseInt(parts[1]);
                return a == 10
                        || a == 127
                        || (a == 192 && b == 168)
                        || (a == 172 && b >= 16 && b <= 31)
                        || (a == 169 && b == 254)
                        || a == 0;
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    private ResponseEntity<Resource> fileResponse(Path file, String upstream, boolean stale) {
        String contentType = imageCacheService.contentTypeOf(upstream, file);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .cacheControl(BROWSER_CACHE)
                .header("X-Image-Cache", stale ? "STALE" : "HIT");
        return builder.body(new FileSystemResource(file));
    }
}

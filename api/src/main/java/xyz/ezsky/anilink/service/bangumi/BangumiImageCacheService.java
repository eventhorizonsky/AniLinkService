package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Bangumi 图片磁盘缓存。
 *
 * <p>以 {@code sha256(url)} 为文件名落盘（内容寻址、天然幂等、可并发、可直接 rsync 备份），
 * 目录按哈希前两位分片，避免单目录上万文件。缓存目录默认落在
 * {@code media.data.root-dir/bangumi-images}，即 NAS 挂载卷内。</p>
 *
 * <p>读取策略（<b>上游故障不影响已缓存内容</b>）：
 * <ol>
 *   <li>有文件且未超 TTL → 直接出磁盘，完全不碰上游；</li>
 *   <li>有文件但已超 TTL → 先出磁盘（stale-while-revalidate），后台异步刷新；</li>
 *   <li>无文件 → 回源；回源失败则返回空，由调用方给出兜底占位图。</li>
 * </ol>
 */
@Service
@Log4j2
public class BangumiImageCacheService {

    /** 图片缓存目录，默认跟随 media.data.root-dir（NAS 挂载卷内）。 */
    @Value("${media.images.cache-dir:./data/media-data/bangumi-images}")
    private String cacheDir;

    /** 单张图片的有效期（天）。超期后先返回旧图并异步刷新。 */
    @Value("${media.images.cache-ttl-days:30}")
    private int ttlDays;

    /** 允许缓存的最大单文件体积（字节），超出则透传不落盘。 */
    @Value("${media.images.max-bytes:20971520}")
    private long maxBytes;

    @Autowired
    private BangumiHttpClientProvider clientProvider;

    /**
     * 读缓存（仅当新鲜时命中）。
     *
     * @param url 上游原始地址
     * @return 命中且新鲜的文件路径
     */
    public Optional<Path> findFresh(String url) {
        if (!StringUtils.hasText(url)) {
            return Optional.empty();
        }
        Path file = pathOf(url);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            long ageMillis = Files.getLastModifiedTime(file).toMillis();
            long ttlMillis = TimeUnit.DAYS.toMillis(Math.max(1, ttlDays));
            if (System.currentTimeMillis() - ageMillis <= ttlMillis) {
                return Optional.of(file);
            }
        } catch (IOException e) {
            log.debug("读取图片缓存时间戳失败：{}", file);
        }
        return Optional.empty();
    }

    /**
     * 读缓存（不论新鲜与否），用于回源失败时兜底。
     */
    public Optional<Path> findAny(String url) {
        if (!StringUtils.hasText(url)) {
            return Optional.empty();
        }
        Path file = pathOf(url);
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    /**
     * 回源并落盘。
     *
     * @param url 上游原始地址
     * @return 落盘后的文件路径；上游失败或体积超限时返回空
     */
    public Optional<Path> fetchAndStore(String url) {
        if (!StringUtils.hasText(url)) {
            return Optional.empty();
        }
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
                .get()
                .build();

        try (Response response = clientProvider.getImageClient().newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.debug("图片回源失败 HTTP {}：{}", response.code(), url);
                return Optional.empty();
            }
            ResponseBody body = response.body();
            if (body == null) {
                return Optional.empty();
            }
            long length = body.contentLength();
            if (length > maxBytes) {
                log.warn("图片超过缓存上限（{} 字节），跳过落盘：{}", length, url);
                return Optional.empty();
            }
            Path target = pathOf(url);
            Files.createDirectories(target.getParent());
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            try (InputStream in = body.byteStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.size(temp) > maxBytes) {
                Files.deleteIfExists(temp);
                log.warn("图片实际体积超过缓存上限，跳过落盘：{}", url);
                return Optional.empty();
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            log.debug("图片已缓存：{} -> {}", url, target);
            return Optional.of(target);
        } catch (IOException e) {
            log.debug("图片回源异常：{}（{}）", url, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 探测图片来源类型（供 Content-Type 回填；缓存命中时不再请求上游，因此从文件扩展名推断）。
     */
    public String contentTypeOf(String url, Path file) {
        String fromUrl = guessFromName(url);
        if (fromUrl != null) {
            return fromUrl;
        }
        String fromFile = guessFromName(file == null ? null : file.getFileName().toString());
        return fromFile != null ? fromFile : "image/jpeg";
    }

    /** 缓存根目录。 */
    public Path getCacheRoot() {
        return Paths.get(cacheDir).toAbsolutePath().normalize();
    }

    /**
     * 计算某 URL 对应的缓存文件路径（分片目录）。
     */
    public Path pathOf(String url) {
        String hash = sha256(url);
        return getCacheRoot().resolve(hash.substring(0, 2)).resolve(hash + extensionOf(url));
    }

    /** 清空缓存目录（供缓存管理页使用）。 */
    public long clearAll() {
        Path root = getCacheRoot();
        if (!Files.isDirectory(root)) {
            return 0;
        }
        long deleted = 0;
        try (var stream = Files.walk(root)) {
            for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (path.equals(root)) {
                    continue;
                }
                try {
                    Files.deleteIfExists(path);
                    if (Files.isRegularFile(path)) {
                        deleted++;
                    }
                } catch (IOException ignored) {
                    // 单文件删除失败不影响整体
                }
            }
        } catch (IOException e) {
            log.warn("清空图片缓存失败：{}", e.getMessage());
        }
        return deleted;
    }

    /** 当前缓存文件数与总字节数（供缓存管理页展示）。 */
    public long[] stats() {
        Path root = getCacheRoot();
        if (!Files.isDirectory(root)) {
            return new long[]{0L, 0L};
        }
        long count = 0;
        long bytes = 0;
        try (var stream = Files.walk(root)) {
            for (Path path : stream.toList()) {
                if (Files.isRegularFile(path) && !path.getFileName().toString().endsWith(".tmp")) {
                    count++;
                    try {
                        bytes += Files.size(path);
                    } catch (IOException ignored) {
                        // ignore
                    }
                }
            }
        } catch (IOException e) {
            log.warn("统计图片缓存失败：{}", e.getMessage());
        }
        return new long[]{count, bytes};
    }

    private String extensionOf(String url) {
        String value = url == null ? "" : url.toLowerCase();
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        for (String ext : new String[]{".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif"}) {
            if (value.endsWith(ext)) {
                return ext.equals(".jpeg") ? ".jpg" : ext;
            }
        }
        return ".img";
    }

    private String guessFromName(String name) {
        if (name == null) {
            return null;
        }
        String value = name.toLowerCase();
        if (value.endsWith(".png")) {
            return "image/png";
        }
        if (value.endsWith(".webp")) {
            return "image/webp";
        }
        if (value.endsWith(".gif")) {
            return "image/gif";
        }
        if (value.endsWith(".avif")) {
            return "image/avif";
        }
        if (value.endsWith(".jpg") || value.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return null;
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // 理论上不会发生；退回 hashCode 保证可用
            return String.format("%064x", (long) value.hashCode());
        }
    }
}

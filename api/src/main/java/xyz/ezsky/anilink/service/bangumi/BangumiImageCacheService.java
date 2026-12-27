package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import xyz.ezsky.anilink.model.entity.BangumiImageCache;
import xyz.ezsky.anilink.repository.BangumiImageCacheRepository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bangumi 图片缓存（磁盘 + 元数据表）。
 *
 * <p>以 {@code sha256(url)} 为文件名落盘（内容寻址、天然幂等、可并发、可直接 rsync 备份），
 * 目录按哈希前两位分片，避免单目录上万文件。缓存目录默认落在
 * {@code media.data.root-dir/bangumi-images}，即 NAS 挂载卷内。</p>
 *
 * <p><b>读取策略（上游故障不影响已缓存内容）</b>：
 * <ol>
 *   <li>有文件且未超 TTL → 直接出磁盘，完全不碰上游；</li>
 *   <li>有文件但已超 TTL → 先出磁盘（stale-while-revalidate），后台异步刷新；</li>
 *   <li>无文件 → 回源；回源失败且无旧文件 → 返回空，由调用方给兜底占位图。</li>
 * </ol>
 *
 * <p><b>负缓存</b>：回源失败会记一条 {@code FAILED} 记录，在 {@code negTtlHours} 内
 * 不再反复回源，避免死链拖慢页面渲染。</p>
 *
 * <p><b>LRU 淘汰</b>：元数据表记录 {@code last_access_at} 与 {@code hit_count}，
 * 磁盘占用超过 {@code maxMb} 时按最久未访问优先删除，直到回到水位以下。</p>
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

    /** 允许缓存的最大单文件体积（字节），超出则跳过落盘。 */
    @Value("${media.images.max-bytes:20971520}")
    private long maxBytes;

    /** 磁盘缓存总量上限（MB），超出按 LRU 淘汰；0 表示不限制。 */
    @Value("${media.images.cache-max-mb:2048}")
    private long maxMb;

    /** 负缓存保留时长（小时），期间失败过的地址不再回源。 */
    @Value("${media.images.negative-ttl-hours:6}")
    private int negativeTtlHours;

    @Autowired
    private BangumiHttpClientProvider clientProvider;

    @Autowired
    private BangumiImageCacheRepository cacheRepository;

    /** 用于异步刷新与预取，避免阻塞请求线程。 */
    private final java.util.concurrent.ExecutorService refreshExecutor =
            java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "bangumi-image-refresh");
                t.setDaemon(true);
                return t;
            });

    /** 运行期累计命中/未命中，供统计接口展示（重启归零，不落库）。 */
    private final AtomicLong memoryHits = new AtomicLong();
    private final AtomicLong memoryMisses = new AtomicLong();
    /** 正在后台刷新的地址，避免同一过期图片被并发请求重复回源。 */
    private final Set<String> refreshing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    // ==================== 读取 ====================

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
            long modified = Files.getLastModifiedTime(file).toMillis();
            long ttlMillis = TimeUnit.DAYS.toMillis(Math.max(1, ttlDays));
            if (System.currentTimeMillis() - modified <= ttlMillis) {
                memoryHits.incrementAndGet();
                touchAsync(url);
                return Optional.of(file);
            }
            // 已过期：先出磁盘，后台刷新（stale-while-revalidate）
            memoryHits.incrementAndGet();
            touchAsync(url);
            if (!isNegativeCached(url)) {
                refreshAsync(url);
            }
            return Optional.of(file);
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
     * 该地址是否处在负缓存有效期内（用于跳过回源）。
     */
    public boolean isNegativeCached(String url) {
        if (!StringUtils.hasText(url)) {
            return false;
        }
        return cacheRepository.findByUrlHash(sha256(url))
                .filter(c -> BangumiImageCache.STATUS_FAILED.equals(c.getStatus()))
                .filter(c -> c.getFetchedAt() != null
                        && c.getFetchedAt().isAfter(LocalDateTime.now().minusHours(Math.max(1, negativeTtlHours))))
                .isPresent();
    }

    // ==================== 回源 ====================

    /**
     * 回源并落盘（更新元数据）。
     *
     * @param url 上游原始地址
     * @return 落盘后的文件路径；上游失败或体积超限时返回空
     */
    public Optional<Path> fetchAndStore(String url) {
        if (!StringUtils.hasText(url)) {
            return Optional.empty();
        }
        memoryMisses.incrementAndGet();

        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
                .get()
                .build();

        try (Response response = clientProvider.getImageClient().newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.debug("图片回源失败 HTTP {}：{}", response.code(), url);
                recordFailure(url);
                return Optional.empty();
            }
            ResponseBody body = response.body();
            if (body == null) {
                recordFailure(url);
                return Optional.empty();
            }
            long declared = body.contentLength();
            if (declared > maxBytes) {
                log.warn("图片超过缓存上限（{} 字节），跳过落盘：{}", declared, url);
                return Optional.empty();
            }
            String contentType = response.header("Content-Type");
            if (contentType != null && !contentType.toLowerCase().startsWith("image/")) {
                log.debug("回源内容不是图片（{}），跳过：{}", contentType, url);
                return Optional.empty();
            }

            Path target = pathOf(url);
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
            long size;
            try {
                try (InputStream in = body.byteStream()) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                size = Files.size(temp);
                if (size > maxBytes) {
                    log.warn("图片实际体积超过缓存上限，跳过落盘：{}", url);
                    return Optional.empty();
                }
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }

            recordSuccess(url, target, contentType != null ? contentType : contentTypeOf(url, target), size);
            enforceCapacity();
            log.debug("图片已缓存：{} -> {}", url, target);
            return Optional.of(target);
        } catch (IOException e) {
            log.debug("图片回源异常：{}（{}）", url, e.getMessage());
            recordFailure(url);
            return Optional.empty();
        }
    }

    /** 后台异步刷新（用于 stale-while-revalidate）。 */
    private void refreshAsync(String url) {
        if (!refreshing.add(url)) {
            return;
        }
        refreshExecutor.execute(() -> {
            try {
                fetchAndStore(url);
            } catch (Exception e) {
                log.debug("后台刷新图片失败：{}（{}）", url, e.getMessage());
            } finally {
                refreshing.remove(url);
            }
        });
    }

    // ==================== 预取 ====================

    /**
     * 批量预取图片（幂等：已缓存且新鲜的跳过）。
     *
     * @param urls     待预取的上游地址
     * @param listener 进度回调（可为 null），参数为（已完成数, 总数）
     * @return 实际回源的张数
     */
    public int prefetch(List<String> urls, java.util.function.BiConsumer<Integer, Integer> listener) {
        if (urls == null || urls.isEmpty()) {
            return 0;
        }
        // 去重 + 过滤掉已新鲜缓存 / 负缓存中的地址
        List<String> pending = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String url : urls) {
            if (!StringUtils.hasText(url) || !seen.add(url)) {
                continue;
            }
            if (findFreshQuietly(url)) {
                continue;
            }
            if (isNegativeCached(url)) {
                continue;
            }
            pending.add(url);
        }
        if (pending.isEmpty()) {
            return 0;
        }

        int total = pending.size();
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger(0);
        List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>(total);
        for (String url : pending) {
            futures.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    fetchAndStore(url);
                } catch (Exception e) {
                    log.debug("预取图片失败：{}（{}）", url, e.getMessage());
                } finally {
                    int current = done.incrementAndGet();
                    if (listener != null) {
                        listener.accept(current, total);
                    }
                }
            }, refreshExecutor));
        }
        java.util.concurrent.CompletableFuture.allOf(futures.toArray(new java.util.concurrent.CompletableFuture[0])).join();
        return total;
    }

    private boolean findFreshQuietly(String url) {
        Path file = pathOf(url);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            return System.currentTimeMillis() - modified <= TimeUnit.DAYS.toMillis(Math.max(1, ttlDays));
        } catch (IOException e) {
            return false;
        }
    }

    // ==================== 元数据维护 ====================

    private void recordSuccess(String url, Path file, String contentType, long size) {
        try {
            String hash = sha256(url);
            BangumiImageCache entity = cacheRepository.findByUrlHash(hash).orElseGet(BangumiImageCache::new);
            entity.setUrlHash(hash);
            entity.setOriginUrl(url);
            entity.setRelPath(relativePath(file));
            entity.setContentType(contentType);
            entity.setBytes(size);
            entity.setStatus(BangumiImageCache.STATUS_OK);
            entity.setFetchedAt(LocalDateTime.now());
            entity.setLastAccessAt(LocalDateTime.now());
            if (entity.getHitCount() == null) {
                entity.setHitCount(0L);
            }
            entity.setUpdatedAt(LocalDateTime.now());
            cacheRepository.save(entity);
        } catch (Exception e) {
            log.debug("写入图片缓存元数据失败：{}（{}）", url, e.getMessage());
        }
    }

    private void recordFailure(String url) {
        try {
            String hash = sha256(url);
            BangumiImageCache entity = cacheRepository.findByUrlHash(hash).orElseGet(BangumiImageCache::new);
            entity.setUrlHash(hash);
            entity.setOriginUrl(url);
            entity.setStatus(BangumiImageCache.STATUS_FAILED);
            entity.setFetchedAt(LocalDateTime.now());
            entity.setUpdatedAt(LocalDateTime.now());
            if (entity.getHitCount() == null) {
                entity.setHitCount(0L);
            }
            cacheRepository.save(entity);
        } catch (Exception e) {
            log.debug("写入图片失败缓存失败：{}（{}）", url, e.getMessage());
        }
    }

    private void touchAsync(String url) {
        String hash = sha256(url);
        refreshExecutor.execute(() -> {
            try {
                cacheRepository.touch(hash, LocalDateTime.now());
            } catch (Exception ignored) {
                // 统计性更新，失败无影响
            }
        });
    }

    /**
     * 超容量时按 LRU 淘汰，直到回到上限以下。
     */
    public synchronized int enforceCapacity() {
        if (maxMb <= 0) {
            return 0;
        }
        long limitBytes = maxMb * 1024L * 1024L;
        long used = cacheRepository.sumBytesByStatus(BangumiImageCache.STATUS_OK);
        if (used <= limitBytes) {
            return 0;
        }
        long target = (long) (limitBytes * 0.9);
        int removed = 0;
        int page = 200;
        while (used > target) {
            List<BangumiImageCache> candidates =
                    cacheRepository.findLruCandidates(BangumiImageCache.STATUS_OK, PageRequest.of(0, page));
            if (candidates.isEmpty()) {
                break;
            }
            boolean progressed = false;
            for (BangumiImageCache candidate : candidates) {
                if (used <= target) {
                    break;
                }
                long bytes = candidate.getBytes() == null ? 0 : candidate.getBytes();
                try {
                    Path file = resolveRelative(candidate.getRelPath());
                    if (file != null) {
                        Files.deleteIfExists(file);
                    }
                } catch (Exception e) {
                    log.debug("删除缓存文件失败：{}", candidate.getRelPath());
                }
                cacheRepository.deleteById(candidate.getUrlHash());
                used -= bytes;
                removed++;
                progressed = true;
            }
            if (!progressed) {
                break;
            }
        }
        if (removed > 0) {
            log.info("图片缓存超出上限（{} MB），已按 LRU 淘汰 {} 个文件，当前约 {} MB",
                    maxMb, removed, Math.max(0, used) / 1048576);
        }
        return removed;
    }

    // ==================== 统计 / 清理 ====================

    /** 缓存统计（文件数、总字节、命中率、上限等）。 */
    public Map<String, Object> stats() {
        long[] disk = diskStats();
        long okCount = cacheRepository.countByStatus(BangumiImageCache.STATUS_OK);
        long failedCount = cacheRepository.countByStatus(BangumiImageCache.STATUS_FAILED);
        long bytes = cacheRepository.sumBytesByStatus(BangumiImageCache.STATUS_OK);
        long hits = memoryHits.get();
        long misses = memoryMisses.get();
        double hitRate = (hits + misses) == 0 ? 0d : (double) hits / (hits + misses);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileCount", disk[0]);
        payload.put("diskBytes", disk[1]);
        payload.put("cacheDir", getCacheRoot().toString());
        payload.put("trackedCount", okCount);
        payload.put("failedCount", failedCount);
        payload.put("trackedBytes", bytes);
        payload.put("maxMb", maxMb);
        payload.put("ttlDays", ttlDays);
        payload.put("sessionHits", hits);
        payload.put("sessionMisses", misses);
        payload.put("sessionHitRate", Math.round(hitRate * 1000) / 10.0);
        payload.put("usedPercent", maxMb <= 0 ? 0 : Math.min(100, Math.round(bytes * 100.0 / (maxMb * 1024L * 1024L))));
        return payload;
    }

    /** 当前缓存文件数与总字节数（直接扫盘，作为元数据表的交叉校验）。 */
    private long[] diskStats() {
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

    /** 清空缓存（文件 + 元数据）。 */
    public long clearAll() {
        Path root = getCacheRoot();
        long deleted = 0;
        if (Files.isDirectory(root)) {
            try (var stream = Files.walk(root)) {
                for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    if (path.equals(root)) {
                        continue;
                    }
                    try {
                        boolean wasFile = Files.isRegularFile(path);
                        Files.deleteIfExists(path);
                        if (wasFile) {
                            deleted++;
                        }
                    } catch (IOException ignored) {
                        // 单文件删除失败不影响整体
                    }
                }
            } catch (IOException e) {
                log.warn("清空图片缓存失败：{}", e.getMessage());
            }
        }
        try {
            cacheRepository.deleteAll();
        } catch (Exception e) {
            log.warn("清空图片缓存元数据失败：{}", e.getMessage());
        }
        memoryHits.set(0);
        memoryMisses.set(0);
        return deleted;
    }

    /** 清理过期的负缓存记录。 */
    public int cleanupStaleFailures() {
        try {
            int removed = cacheRepository.deleteStaleFailed(
                    BangumiImageCache.STATUS_FAILED,
                    LocalDateTime.now().minusHours(Math.max(1, negativeTtlHours)));
            if (removed > 0) {
                log.debug("清理过期图片失败缓存 {} 条", removed);
            }
            return removed;
        } catch (Exception e) {
            log.warn("清理图片失败缓存出错：{}", e.getMessage());
            return 0;
        }
    }

    // ==================== 路径 ====================

    /** 缓存根目录。 */
    public Path getCacheRoot() {
        return Paths.get(cacheDir).toAbsolutePath().normalize();
    }

    /** 诊断用：确认缓存目录（默认位于 NAS 挂载卷内）可创建且可写。 */
    public boolean isCacheDirectoryWritable() {
        try {
            Path dir = getCacheRoot();
            Files.createDirectories(dir);
            Path probe = Files.createTempFile(dir, ".anilink-write-test-", ".tmp");
            Files.deleteIfExists(probe);
            return true;
        } catch (Exception e) {
            log.warn("Bangumi 图片缓存目录不可写：{}（{}）", getCacheRoot(), e.getMessage());
            return false;
        }
    }

    /** 计算某 URL 对应的缓存文件路径（分片目录）。 */
    public Path pathOf(String url) {
        String hash = sha256(url);
        return getCacheRoot().resolve(hash.substring(0, 2)).resolve(hash + extensionOf(url));
    }

    /** 推算 Content-Type（缓存命中时不再请求上游，按扩展名推断）。 */
    public String contentTypeOf(String url, Path file) {
        String fromUrl = guessFromName(url);
        if (fromUrl != null) {
            return fromUrl;
        }
        String fromFile = guessFromName(file == null ? null : file.getFileName().toString());
        return fromFile != null ? fromFile : "image/jpeg";
    }

    private String relativePath(Path file) {
        try {
            return getCacheRoot().relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        } catch (Exception e) {
            return file.getFileName().toString();
        }
    }

    private Path resolveRelative(String relPath) {
        if (!StringUtils.hasText(relPath)) {
            return null;
        }
        Path root = getCacheRoot();
        Path resolved = root.resolve(relPath).normalize();
        // 防目录穿越
        return resolved.startsWith(root) ? resolved : null;
    }

    private String extensionOf(String url) {
        String value = url == null ? "" : url.toLowerCase();
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        for (String ext : new String[]{".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif"}) {
            if (value.endsWith(ext)) {
                return ".jpeg".equals(ext) ? ".jpg" : ext;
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

    /** sha256(上游 URL) 十六进制，作为缓存唯一标识。 */
    public String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.format("%064x", (long) value.hashCode());
        }
    }
}

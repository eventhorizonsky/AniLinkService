package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import xyz.ezsky.anilink.model.entity.Anime;
import xyz.ezsky.anilink.model.entity.AnimeFollow;
import xyz.ezsky.anilink.repository.AnimeFollowRepository;
import xyz.ezsky.anilink.repository.AnimeRepository;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bangumi 封面预取（热图预热）。
 *
 * <p>「热图」集合 = 已入库番剧的封面 + 全部追番封面。这些都是首页 / 追番页 /
 * 已录入资源里高频出现的图，提前抓进本地缓存后，这些页面就不再依赖上游可用性。</p>
 *
 * <p>设计约束：
 * <ul>
 *   <li><b>只抓缺失/过期的</b>，已新鲜缓存的直接跳过；</li>
 *   <li><b>礼貌抓取</b>：并发由缓存服务的线程池限制（4），并带轻微抖动；</li>
 *   <li><b>可中断</b>：同一时间只允许一轮预取，且提供进度供页面展示。</li>
 * </ul>
 */
@Service
@Log4j2
public class BangumiImagePrefetchService {

    @Autowired
    private AnimeRepository animeRepository;

    @Autowired
    private AnimeFollowRepository animeFollowRepository;

    @Autowired
    private BangumiImageCacheService imageCacheService;

    @Autowired
    private BangumiImageUrlService imageUrlService;

    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 预取进度（内存态）。 */
    public static class Progress {
        public volatile String state = "IDLE";     // IDLE / RUNNING / DONE / FAILED
        public volatile int total;
        public volatile int done;
        public volatile int skipped;
        public volatile String message = "";
        public volatile long startedAt;
        public volatile long finishedAt;
    }

    private final Progress progress = new Progress();

    /** 当前进度快照。 */
    public Progress getProgress() {
        return progress;
    }

    /**
     * 统计热图集合规模（不实际抓取），供页面在点击前一键了解工作量。
     */
    public int countHotImages() {
        return collectHotUrls().size();
    }

    /**
     * 异步启动一轮预取。已有一轮在跑时直接返回 false。
     *
     * @return 是否成功启动
     */
    public boolean startPrefetchAsync() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Thread worker = new Thread(this::doPrefetch, "bangumi-image-prefetch");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private void doPrefetch() {
        progress.state = "RUNNING";
        progress.done = 0;
        progress.total = 0;
        progress.skipped = 0;
        progress.message = "正在收集封面地址…";
        progress.startedAt = System.currentTimeMillis();
        progress.finishedAt = 0;
        try {
            List<String> urls = collectHotUrls();
            progress.total = urls.size();
            if (urls.isEmpty()) {
                progress.state = "DONE";
                progress.message = "没有需要预取的封面";
                progress.finishedAt = System.currentTimeMillis();
                return;
            }
            progress.message = "正在抓取封面…";
            int fetched = imageCacheService.prefetch(urls, (done, total) -> {
                progress.done = done;
                progress.total = total;
                if (done % 10 == 0 || done == total) {
                    log.info("封面预取进度 {}/{}", done, total);
                }
            });
            progress.skipped = Math.max(0, urls.size() - fetched);
            progress.state = "DONE";
            progress.message = "预取完成：抓取 " + fetched + " 张，跳过 " + progress.skipped + " 张（已缓存）";
            log.info(progress.message);
        } catch (Exception e) {
            progress.state = "FAILED";
            progress.message = "预取失败：" + e.getMessage();
            log.warn("封面预取失败", e);
        } finally {
            progress.finishedAt = System.currentTimeMillis();
            running.set(false);
        }
    }

    /**
     * 收集热图集合的上游原始地址（已去重）。
     * <p>取的是 DB 里的上游坐标，而不是映射后的客户端地址 —— 缓存键必须稳定，
     * 不能随网络方案变化。</p>
     */
    private List<String> collectHotUrls() {
        Set<String> urls = new LinkedHashSet<>();
        try {
            for (AnimeFollow follow : animeFollowRepository.findAll()) {
                addIfBangumi(urls, follow.getImageUrl());
            }
        } catch (Exception e) {
            log.warn("收集追番封面失败：{}", e.getMessage());
        }
        try {
            for (Anime anime : animeRepository.findAll()) {
                addIfBangumi(urls, anime.getImageUrl());
            }
        } catch (Exception e) {
            log.warn("收集番剧封面失败：{}", e.getMessage());
        }
        return new ArrayList<>(urls);
    }

    /**
     * 只收 Bangumi 侧图片：弹弹 CDN / 本地相对路径不参与（它们不归本方案的缓存管）。
     */
    private void addIfBangumi(Set<String> urls, String url) {
        if (!StringUtils.hasText(url)) {
            return;
        }
        String canonical = imageUrlService.toUpstreamUrl(url.trim());
        if (imageUrlService.isBangumiImage(canonical)) {
            urls.add(canonical);
        }
    }

    /** 供统计接口使用：预取是否正在运行。 */
    public boolean isRunning() {
        return running.get();
    }
}

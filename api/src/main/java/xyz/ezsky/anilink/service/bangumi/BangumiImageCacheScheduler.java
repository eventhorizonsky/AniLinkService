package xyz.ezsky.anilink.service.bangumi;

import jakarta.annotation.PostConstruct;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import xyz.ezsky.anilink.schedule.ScheduledTaskDefinition;
import xyz.ezsky.anilink.schedule.ScheduledTaskRegistry;

/**
 * Bangumi 图片缓存的定时维护任务。
 *
 * <p>两个任务，都在管理后台「定时任务」页可见并可单独开关：
 * <ul>
 *   <li><b>封面预热</b>（每日 04:17）：把热图集合抓进本地缓存，
 *       使首页 / 追番页 / 已录入资源不再依赖上游可用性；</li>
 *   <li><b>缓存维护</b>（每小时 27 分）：清理过期负缓存，并按 LRU 回收超容量部分。</li>
 * </ul>
 * 两者都只跑在服务端，不影响任何前台请求路径。</p>
 */
@Service
@Log4j2
public class BangumiImageCacheScheduler {

    @Autowired
    private ScheduledTaskRegistry scheduledTaskRegistry;

    @Autowired
    private BangumiImagePrefetchService prefetchService;

    @Autowired
    private BangumiImageCacheService cacheService;

    @PostConstruct
    public void registerTasks() {
        scheduledTaskRegistry.register(new ScheduledTaskDefinition(
                "bangumi-image-prefetch",
                "Bangumi 封面预热",
                "每日把追番与已入库番剧的 Bangumi 封面抓进本地缓存，避免这些高频图片受上游故障影响。",
                ScheduledTaskDefinition.TYPE_CRON,
                "0 17 4 * * *",
                null,
                this::runPrefetch
        ));

        scheduledTaskRegistry.register(new ScheduledTaskDefinition(
                "bangumi-image-maintain",
                "Bangumi 封面缓存维护",
                "清理过期的图片失败记录，并在磁盘占用超过上限时按 LRU 回收。",
                ScheduledTaskDefinition.TYPE_CRON,
                "0 27 * * * *",
                null,
                this::runMaintain
        ));
    }

    /** 预热入口（定时触发 / 手动触发共用）。 */
    public void runPrefetch() {
        if (prefetchService.isRunning()) {
            log.info("封面预热已在运行，跳过本次触发");
            return;
        }
        prefetchService.startPrefetchAsync();
    }

    /** 维护入口：清负缓存 + 容量回收。 */
    public void runMaintain() {
        try {
            cacheService.cleanupStaleFailures();
            cacheService.enforceCapacity();
        } catch (Exception e) {
            log.warn("封面缓存维护失败：{}", e.getMessage());
        }
    }
}

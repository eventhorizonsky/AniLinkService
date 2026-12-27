package xyz.ezsky.anilink.service;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.ezsky.anilink.model.dto.ResourceSearchDownloadRequest;
import xyz.ezsky.anilink.model.entity.AnimeFollow;
import xyz.ezsky.anilink.model.entity.AutoFillAttempt;
import xyz.ezsky.anilink.model.entity.AutoFillCandidate;
import xyz.ezsky.anilink.model.entity.AutoFillLog;
import xyz.ezsky.anilink.model.entity.AutoFillTarget;
import xyz.ezsky.anilink.model.entity.MatchStatus;
import xyz.ezsky.anilink.model.entity.MediaFile;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
import xyz.ezsky.anilink.model.entity.ResourceDownloadTask;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.model.vo.ResourceSearchHealthVO;
import xyz.ezsky.anilink.model.vo.ResourceSearchVO;
import xyz.ezsky.anilink.repository.AnimeFollowRepository;
import xyz.ezsky.anilink.repository.AutoFillAttemptRepository;
import xyz.ezsky.anilink.repository.AutoFillCandidateRepository;
import xyz.ezsky.anilink.repository.AutoFillLogRepository;
import xyz.ezsky.anilink.repository.AutoFillTargetRepository;
import xyz.ezsky.anilink.repository.MediaFileRepository;
import xyz.ezsky.anilink.repository.MediaLibraryRepository;
import xyz.ezsky.anilink.repository.ResourceDownloadTaskRepository;
import xyz.ezsky.anilink.repository.UserRepository;
import xyz.ezsky.anilink.schedule.ScheduledTaskDefinition;
import xyz.ezsky.anilink.schedule.ScheduledTaskRegistry;
import xyz.ezsky.anilink.service.autofill.AutoFillCandidateMatcher;
import xyz.ezsky.anilink.service.autofill.AutoFillEpisode;
import xyz.ezsky.anilink.service.autofill.AutoFillMatchDecision;
import xyz.ezsky.anilink.service.autofill.AutoFillMetadataService;
import xyz.ezsky.anilink.service.autofill.AutoFillPreferences;
import xyz.ezsky.anilink.service.autofill.AutoFillTargetContext;

import jakarta.annotation.PostConstruct;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 自动补全追番编排服务。
 *
 * <p>流程：同步活跃追番 -> 解析目标季 -> 计算媒体库覆盖 -> 规则检索/匹配候选 ->
 * 调用现有下载服务 -> 跟踪下载与弹弹匹配结果 -> 失败/停滞时更换候选。
 * 本期不接入 LLM，全部为确定性规则。</p>
 */
@Log4j2
@Service
public class AutoFillService {

    private static final int MAX_SEARCH_PAGES = 2;
    private static final int MATCH_GRACE_MINUTES = 15;
    private static final int MAX_LOGS_PER_TARGET = 500;
    private static final int LOG_VIEW_LIMIT = 200;
    private static final Pattern BTIH = Pattern.compile("btih:([0-9a-fA-F]{40}|[A-Z2-7]{32})", Pattern.CASE_INSENSITIVE);
    private static final List<String> ACTIVE_FOLLOW_STATUSES = List.of("wish", "watching");
    private static final List<String> ACTIVE_ATTEMPT_STATUSES = List.of(
            AutoFillAttempt.STATUS_PENDING,
            AutoFillAttempt.STATUS_DOWNLOADING,
            AutoFillAttempt.STATUS_WAITING_MATCH
    );
    private static final List<ResourceDownloadTask.DownloadStatus> ACTIVE_DOWNLOAD_STATUSES = List.of(
            ResourceDownloadTask.DownloadStatus.PENDING,
            ResourceDownloadTask.DownloadStatus.RUNNING,
            ResourceDownloadTask.DownloadStatus.SEEDING,
            ResourceDownloadTask.DownloadStatus.MOVING,
            ResourceDownloadTask.DownloadStatus.SCANNING
    );

    private final Object operationLock = new Object();
    private final SiteConfigService siteConfigService;
    private final AutoFillTargetRepository targetRepository;
    private final AutoFillAttemptRepository attemptRepository;
    private final AutoFillCandidateRepository candidateRepository;
    private final AutoFillLogRepository logRepository;
    private final AnimeFollowRepository followRepository;
    private final UserRepository userRepository;
    private final RoleInterfaceImpl roleInterfaceImpl;
    private final AutoFillMetadataService metadataService;
    private final AutoFillCandidateMatcher matcher;
    private final ResourceSearchProxyService resourceSearchProxyService;
    private final ResourceDownloadService resourceDownloadService;
    private final ResourceDownloadTaskRepository downloadTaskRepository;
    private final MediaFileRepository mediaFileRepository;
    private final MediaLibraryRepository mediaLibraryRepository;
    private final ScheduledTaskRegistry scheduledTaskRegistry;
    private final Executor executor;

    public AutoFillService(
            SiteConfigService siteConfigService,
            AutoFillTargetRepository targetRepository,
            AutoFillAttemptRepository attemptRepository,
            AutoFillCandidateRepository candidateRepository,
            AutoFillLogRepository logRepository,
            AnimeFollowRepository followRepository,
            UserRepository userRepository,
            RoleInterfaceImpl roleInterfaceImpl,
            AutoFillMetadataService metadataService,
            AutoFillCandidateMatcher matcher,
            ResourceSearchProxyService resourceSearchProxyService,
            @Lazy ResourceDownloadService resourceDownloadService,
            ResourceDownloadTaskRepository downloadTaskRepository,
            MediaFileRepository mediaFileRepository,
            MediaLibraryRepository mediaLibraryRepository,
            ScheduledTaskRegistry scheduledTaskRegistry,
            @Qualifier("taskExecutor") Executor executor) {
        this.siteConfigService = siteConfigService;
        this.targetRepository = targetRepository;
        this.attemptRepository = attemptRepository;
        this.candidateRepository = candidateRepository;
        this.logRepository = logRepository;
        this.followRepository = followRepository;
        this.userRepository = userRepository;
        this.roleInterfaceImpl = roleInterfaceImpl;
        this.metadataService = metadataService;
        this.matcher = matcher;
        this.resourceSearchProxyService = resourceSearchProxyService;
        this.resourceDownloadService = resourceDownloadService;
        this.downloadTaskRepository = downloadTaskRepository;
        this.mediaFileRepository = mediaFileRepository;
        this.mediaLibraryRepository = mediaLibraryRepository;
        this.scheduledTaskRegistry = scheduledTaskRegistry;
        this.executor = executor;
    }

    @PostConstruct
    public void registerScheduledTask() {
        scheduledTaskRegistry.register(new ScheduledTaskDefinition(
                "auto-fill",
                "自动补全追番",
                "按后台配置的角色层级与全局偏好，自动检索、下载并验证追番缺失剧集；下载失败或停滞时更换候选。",
                ScheduledTaskDefinition.TYPE_FIXED_DELAY,
                null,
                60_000L,
                this::runScheduled
        ));
    }

    /**
     * 追番新增/状态变更/取消后触发一次异步同步。事务提交后再执行，避免读不到刚写入的追番。
     */
    public void onFollowChanged(Long userId, Long animeId) {
        Runnable runnable = () -> executor.execute(() -> {
            try {
                runScheduled();
            } catch (Exception e) {
                log.warn("Auto-fill refresh after follow change failed: userId={}, animeId={}, error={}",
                        userId, animeId, e.getMessage());
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runnable.run();
                }
            });
        } else {
            runnable.run();
        }
    }

    public void runScheduled() {
        runOnce(false);
    }

    private void runOnce(boolean force) {
        synchronized (operationLock) {
            AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
            if (!prefs.enabled()) {
                return;
            }
            if (!isResourceSearchReady()) {
                log.debug("Auto-fill skipped: resource search interface is not configured or unavailable");
                return;
            }
            syncTargets(prefs);
            processDueTargets(prefs, force);
        }
    }

    /**
     * 管理员手动触发一次（异步），用于后台“立即检查”按钮。
     */
    public void triggerNowAsync() {
        ResourceSearchHealthVO health = resourceSearchProxyService.getHealth(true);
        if (health == null || !health.isConfigured() || !health.isAvailable()) {
            String reason = health == null || health.getMessage() == null
                    ? "请先在「下载中心 → 设置」中配置资源搜索节点地址并测试连接"
                    : health.getMessage();
            throw new IllegalStateException("资源搜索接口不可用，无法执行自动补全：" + reason);
        }
        executor.execute(() -> {
            try {
                runOnce(true);
            } catch (Exception e) {
                log.warn("Manual auto-fill run failed: {}", e.getMessage());
            }
        });
    }

    public Map<String, Object> getStatus() {
        AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", prefs.enabled());
        result.put("minRole", prefs.minRole());
        result.put("libraryId", prefs.libraryId());
        result.put("minResolution", prefs.minResolution());
        result.put("checkIntervalMinutes", prefs.checkIntervalMinutes());
        result.put("resourceSearch", resourceSearchProxyService.getHealth(false));
        List<AutoFillTarget> targets = targetRepository.findAll();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String status : List.of(AutoFillTarget.STATUS_ACTIVE, AutoFillTarget.STATUS_WAITING,
                AutoFillTarget.STATUS_DOWNLOADING, AutoFillTarget.STATUS_VERIFYING,
                AutoFillTarget.STATUS_COMPLETED, AutoFillTarget.STATUS_PAUSED,
                AutoFillTarget.STATUS_IGNORED, AutoFillTarget.STATUS_ERROR)) {
            counts.put(status, 0L);
        }
        for (AutoFillTarget target : targets) {
            counts.merge(target.getStatus() == null ? AutoFillTarget.STATUS_ACTIVE : target.getStatus(), 1L, Long::sum);
        }
        result.put("counts", counts);
        List<Map<String, Object>> targetViews = new ArrayList<>();
        targets.stream()
                .sorted(Comparator.comparing(AutoFillTarget::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(100)
                .forEach(target -> targetViews.add(targetView(target, attemptsFor(target))));
        result.put("targets", targetViews);
        return result;
    }

    /**
     * 追番成功后给前端的提示快照。只有当前用户确实满足自动补全条件、资源搜索接口可用、
     * 且该番剧仍有缺失剧集时才返回 triggered=true。
     */
    public Map<String, Object> getFollowAutoFillHint(Long userId, Long animeId, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("triggered", false);
        if (userId == null || animeId == null || status == null || !ACTIVE_FOLLOW_STATUSES.contains(status)) {
            return result;
        }
        AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
        if (!prefs.enabled() || !isResourceSearchReady() || !isEligible(userId, prefs)) {
            return result;
        }
        AutoFillTarget target = targetRepository.findByAnimeIdOrderByIdAsc(animeId).stream()
                .filter(item -> !AutoFillTarget.STATUS_IGNORED.equals(item.getStatus()))
                .findFirst().orElse(null);
        if (target == null && resolveLibraryId(prefs) == null) {
            return result;
        }
        AutoFillMetadataService.ResolvedTarget resolved = metadataService.resolve(
                animeId,
                target == null ? null : target.getBangumiSubjectId(),
                target == null ? null : target.getAnimeTitle());
        if (resolved == null) {
            return result;
        }
        if (prefs.excludeAiring() && resolved.airing()) {
            return result;
        }
        List<AutoFillEpisode> episodes = resolved.context().episodes();
        if (episodes.isEmpty()) {
            return result;
        }
        Set<Integer> covered = computeCoverage(animeId, resolved);
        Set<Integer> missing = computeMissing(episodes, covered);
        if (missing.isEmpty()) {
            return result;
        }
        String title = resolved.animeTitle() == null || resolved.animeTitle().isBlank()
                ? String.valueOf(animeId) : resolved.animeTitle();
        result.put("triggered", true);
        result.put("coveredEpisodes", covered.size());
        result.put("totalEpisodes", episodes.size());
        result.put("missingEpisodes", missing.size());
        result.put("message", String.format(
                "检测到《%s》当前资源有缺漏（已确认 %d / %d 集）。后台已开始为你自动补全缺失剧集，补齐后会按媒体库匹配结果确认。",
                title, covered.size(), episodes.size()));
        return result;
    }

    /**
     * 单个目标详情：候选快照、尝试记录（含下载任务状态）与最近日志。
     */
    public Map<String, Object> getTargetDetail(Long targetId) {
        synchronized (operationLock) {
            AutoFillTarget target = targetRepository.findById(targetId)
                    .orElseThrow(() -> new IllegalArgumentException("自动补全目标不存在"));
            List<AutoFillAttempt> attempts = attemptsFor(target);
            Map<String, AutoFillAttempt> latestByHash = latestAttemptByHash(attempts);
            List<AutoFillCandidate> candidates =
                    candidateRepository.findByTargetIdAndActiveTrueOrderByRankNoAscIdAsc(targetId);
            List<AutoFillLog> logs =
                    logRepository.findByTargetIdOrderByCreatedAtDescIdDesc(targetId, PageRequest.of(0, LOG_VIEW_LIMIT));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("target", targetView(target, attempts));
            result.put("candidates", candidates.stream()
                    .map(candidate -> candidateView(candidate, latestByHash.get(candidate.getInfohash())))
                    .toList());
            result.put("attempts", attempts.stream().map(this::attemptView).toList());
            result.put("logs", logs.stream().map(this::logView).toList());
            return result;
        }
    }

    /**
     * 公开的番剧自动补全下载进度。只返回当前活跃尝试，供所有登录/未登录用户查看。
     */
    public List<Map<String, Object>> getAnimeDownloads(Long animeId) {
        if (animeId == null) {
            return List.of();
        }
        List<AutoFillTarget> targets = targetRepository.findByAnimeIdOrderByIdAsc(animeId);
        if (targets.isEmpty()) {
            return List.of();
        }
        List<AutoFillAttempt> attempts = new ArrayList<>();
        for (AutoFillTarget target : targets) {
            if (AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                continue;
            }
            attempts.addAll(attemptRepository.findByTargetIdAndStatusIn(target.getId(), ACTIVE_ATTEMPT_STATUSES));
        }
        attempts.sort(Comparator.comparing(AutoFillAttempt::getCreatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        List<Map<String, Object>> views = new ArrayList<>();
        for (AutoFillAttempt attempt : attempts) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", attempt.getId());
            view.put("targetId", attempt.getTargetId());
            view.put("animeId", animeId);
            view.put("title", attempt.getTitle());
            view.put("subgroupName", attempt.getSubgroupName());
            view.put("status", attempt.getStatus());
            view.put("downloadStatus", attempt.getDownloadStatus());
            view.put("progressPercent", attempt.getProgressPercent() == null ? 0 : attempt.getProgressPercent());
            view.put("downloadedBytes", attempt.getDownloadedBytes());
            view.put("totalBytes", attempt.getTotalBytes());
            view.put("speedText", attempt.getSpeedText());
            view.put("plannedEpisodes", parsePositions(attempt.getPlannedEpisodes()));
            view.put("downloadTaskId", attempt.getDownloadTaskId());
            view.put("createdAt", attempt.getCreatedAt());
            view.put("updatedAt", attempt.getUpdatedAt());
            view.put("progressUpdatedAt", attempt.getProgressUpdatedAt());
            views.add(view);
        }
        return views;
    }

    /**
     * 管理员手动忽略/取消忽略某部番剧。忽略期间不再自动检查新资源。
     */
    public Map<String, Object> setIgnored(Long targetId, boolean ignored) {
        synchronized (operationLock) {
            AutoFillTarget target = targetRepository.findById(targetId)
                    .orElseThrow(() -> new IllegalArgumentException("自动补全目标不存在"));
            if (ignored) {
                if (!AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                    List<AutoFillAttempt> activeAttempts =
                            attemptRepository.findByTargetIdAndStatusIn(targetId, ACTIVE_ATTEMPT_STATUSES);
                    for (AutoFillAttempt active : activeAttempts) {
                        cancelAttempt(active, "管理员标记忽略该番剧，取消当前尝试");
                    }
                    target.setStatus(AutoFillTarget.STATUS_IGNORED);
                    target.setLastError("已手动忽略，不再自动检查新资源");
                    target.setNextCheckAt(null);
                    targetRepository.save(target);
                    addLog(targetId, null, AutoFillLog.LEVEL_INFO, "TARGET_IGNORED",
                            "管理员标记忽略该番剧", "番剧: " + target.getAnimeTitle());
                }
            } else if (AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                target.setLastError(null);
                target.setNextCheckAt(LocalDateTime.now());
                targetRepository.save(target);
                addLog(targetId, null, AutoFillLog.LEVEL_INFO, "TARGET_UNIGNORED",
                        "管理员取消忽略，恢复自动补全", "番剧: " + target.getAnimeTitle());
            }
            return getTargetDetail(targetId);
        }
    }

    /**
     * 手动刷新某目标的候选快照，不启动下载，也不取消当前正在进行的尝试。
     */
    public Map<String, Object> refreshCandidates(Long targetId) {
        synchronized (operationLock) {
            AutoFillTarget target = targetRepository.findById(targetId)
                    .orElseThrow(() -> new IllegalArgumentException("自动补全目标不存在"));
            if (AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())
                    || AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                throw new IllegalArgumentException("该目标已暂停或已忽略，无法刷新候选");
            }
            AutoFillMetadataService.ResolvedTarget resolved = metadataService.resolve(
                    target.getAnimeId(), target.getBangumiSubjectId(), target.getAnimeTitle());
            if (resolved == null) {
                addLog(targetId, null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR",
                        "无法获取番剧元数据，候选刷新失败", "请检查资源搜索与弹弹配置");
                target.setLastError("无法获取番剧元数据，请检查资源/弹弹配置");
                targetRepository.save(target);
                throw new IllegalArgumentException("无法获取番剧元数据，请检查资源/弹弹配置");
            }
            applyResolvedTarget(target, resolved);
            LocalDateTime now = LocalDateTime.now();
            List<AutoFillEpisode> episodes = resolved.context().episodes();
            target.setTotalEpisodes(episodes.size());
            target.setLastCheckedAt(now);
            if (episodes.isEmpty()) {
                target.setCoveredEpisodes(0);
                targetRepository.save(target);
                addLog(targetId, null, AutoFillLog.LEVEL_WARN, "TARGET_WAITING", "暂无已播出剧集信息，无法生成候选", null);
                return getTargetDetail(targetId);
            }
            Set<Integer> covered = computeCoverage(target, resolved);
            target.setCoveredEpisodes(covered.size());
            Set<Integer> missing = computeMissing(episodes, covered);
            if (missing.isEmpty()) {
                target.setStatus(AutoFillTarget.STATUS_COMPLETED);
                target.setLastError(null);
                targetRepository.save(target);
                addLog(targetId, null, AutoFillLog.LEVEL_INFO, "TARGET_COMPLETED",
                        "目标集数已全部覆盖，无需检索候选", "已覆盖 " + covered.size() + "/" + episodes.size());
                return getTargetDetail(targetId);
            }
            AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
            CandidateSearchSummary summary;
            try {
                summary = searchAndPersistCandidates(target, resolved, missing, prefs);
            } catch (Exception e) {
                addLog(targetId, null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR",
                        "候选刷新失败：" + e.getMessage(), "检索词: " + resolved.queries());
                target.setLastError("资源搜索失败: " + e.getMessage());
                targetRepository.save(target);
                throw new IllegalArgumentException("候选刷新失败：" + e.getMessage(), e);
            }
            targetRepository.save(target);
            logCandidateSearch(target, resolved, missing, summary);
            addLog(targetId, null, AutoFillLog.LEVEL_INFO, "REFRESH_CANDIDATES",
                    "管理员刷新候选列表：共 " + summary.total() + " 个，符合规则 " + summary.eligible()
                            + " 个，可补齐缺失集 " + summary.actionable() + " 个",
                    "当前缺失集: " + joinPositions(missing));
            return getTargetDetail(targetId);
        }
    }

    /**
     * 管理员手动切换候选：取消该目标当前活跃尝试，并立即启动指定候选。
     *
     * <p>自动调度会跳过已尝试过的 infohash；手动切换允许对已失败候选重新发起一次尝试，
     * 每次尝试都会新增一条尝试记录，历史不会被覆盖。</p>
     */
    public Map<String, Object> selectCandidate(Long targetId, Long candidateId) {
        synchronized (operationLock) {
            AutoFillTarget target = targetRepository.findById(targetId)
                    .orElseThrow(() -> new IllegalArgumentException("自动补全目标不存在"));
            AutoFillCandidate candidate = candidateRepository.findByIdAndTargetId(candidateId, targetId)
                    .orElseThrow(() -> new IllegalArgumentException("候选不存在或不属于该番剧"));
            if (AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())
                    || AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                throw new IllegalArgumentException("该目标已暂停或已忽略，无法切换候选");
            }
            if (!Boolean.TRUE.equals(candidate.getActive())) {
                throw new IllegalArgumentException("该候选已不在最近一次搜索结果中，请先刷新候选");
            }
            if (!Boolean.TRUE.equals(candidate.getEligible())) {
                throw new IllegalArgumentException("该候选未通过自动补全规则：" + explainReason(candidate.getRejectReason()));
            }
            AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
            AutoFillMetadataService.ResolvedTarget resolved = metadataService.resolve(
                    target.getAnimeId(), target.getBangumiSubjectId(), target.getAnimeTitle());
            if (resolved == null) {
                throw new IllegalArgumentException("无法获取番剧元数据，暂时不能切换候选");
            }
            applyResolvedTarget(target, resolved);
            List<AutoFillEpisode> episodes = resolved.context().episodes();
            target.setTotalEpisodes(episodes.size());
            Set<Integer> covered = computeCoverage(target, resolved);
            target.setCoveredEpisodes(covered.size());
            Set<Integer> missing = computeMissing(episodes, covered);
            Set<Integer> matched = parsePositions(candidate.getMatchedEpisodes());
            if (matched.isEmpty()) {
                matched = parsePositions(candidate.getPlannedEpisodes());
            }
            Set<Integer> planned = new LinkedHashSet<>(matched);
            planned.retainAll(missing);
            if (planned.isEmpty()) {
                throw new IllegalArgumentException("该候选可匹配的剧集已全部覆盖，无需切换");
            }
            Long libraryId = target.getLibraryId();
            if (libraryId == null || mediaLibraryRepository.findById(libraryId).isEmpty()) {
                libraryId = resolveLibraryId(prefs);
                if (libraryId == null) {
                    throw new IllegalArgumentException("未配置可用的媒体库");
                }
                target.setLibraryId(libraryId);
            }
            List<AutoFillAttempt> activeAttempts =
                    attemptRepository.findByTargetIdAndStatusIn(targetId, ACTIVE_ATTEMPT_STATUSES);
            for (AutoFillAttempt active : activeAttempts) {
                if (candidate.getInfohash().equals(active.getInfohash())) {
                    throw new IllegalArgumentException("该候选正在下载或等待验证中，无需重复切换");
                }
            }
            Set<Long> ownActiveTaskIds = activeAttempts.stream()
                    .map(AutoFillAttempt::getDownloadTaskId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            List<ResourceDownloadTask> sameMagnetActive =
                    downloadTaskRepository.findByMagnetAndStatusIn(candidate.getMagnet(), ACTIVE_DOWNLOAD_STATUSES);
            boolean otherActive = sameMagnetActive.stream()
                    .anyMatch(task -> task.getId() != null && !ownActiveTaskIds.contains(task.getId()));
            if (otherActive) {
                throw new IllegalArgumentException("该磁力链接已有其他下载任务正在执行");
            }
            List<String> cancelled = new ArrayList<>();
            for (AutoFillAttempt active : activeAttempts) {
                cancelled.add("#" + active.getId() + " " + active.getTitle());
                cancelAttempt(active, "管理员手动切换候选，取消原尝试");
            }
            LocalDateTime now = LocalDateTime.now();
            ResourceSearchDownloadRequest request = new ResourceSearchDownloadRequest(
                    candidate.getTitle(), candidate.getMagnet(), candidate.getPageUrl(), candidate.getFileSize(),
                    candidate.getPublishDate(), candidate.getSubgroupName(), candidate.getTypeName(), libraryId);
            ResourceSearchVO.DownloadTask download;
            try {
                download = resourceDownloadService.startDownload(request);
            } catch (Exception e) {
                addLog(targetId, null, AutoFillLog.LEVEL_ERROR, "MANUAL_SWITCH_FAILED",
                        "手动切换候选失败：" + e.getMessage(),
                        "候选: " + candidate.getTitle() + "\n已取消原尝试: " + (cancelled.isEmpty() ? "无" : String.join("; ", cancelled)));
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                target.setLastError("手动切换候选失败: " + e.getMessage());
                target.setLastCheckedAt(now);
                target.setNextCheckAt(now);
                targetRepository.save(target);
                throw new IllegalArgumentException("启动候选下载失败：" + e.getMessage(), e);
            }
            AutoFillAttempt attempt = new AutoFillAttempt();
            attempt.setTargetId(targetId);
            attempt.setInfohash(candidate.getInfohash());
            attempt.setTitle(candidate.getTitle());
            attempt.setMagnet(candidate.getMagnet());
            attempt.setPageUrl(candidate.getPageUrl());
            attempt.setFileSize(candidate.getFileSize());
            attempt.setPublishDate(candidate.getPublishDate());
            attempt.setSubgroupName(candidate.getSubgroupName());
            attempt.setTypeName(candidate.getTypeName());
            attempt.setLibraryId(libraryId);
            attempt.setDownloadTaskId(download.getId());
            attempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
            attempt.setPlannedEpisodes(joinPositions(planned));
            attempt.setScore(candidate.getScore());
            initializeProgress(attempt, download, now);
            attemptRepository.save(attempt);
            target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
            target.setLastError(null);
            target.setLastCheckedAt(now);
            target.setNextCheckAt(now.plusMinutes(1));
            targetRepository.save(target);
            String detail = "候选: " + candidate.getTitle()
                    + "\n字幕组: " + (candidate.getSubgroupName() == null ? "-" : candidate.getSubgroupName())
                    + "\n匹配集: " + joinPositions(matched)
                    + "\n本次补齐: " + joinPositions(planned)
                    + "\n下载任务: #" + download.getId()
                    + "\n取消的原尝试: " + (cancelled.isEmpty() ? "无" : String.join("; ", cancelled));
            addLog(targetId, attempt.getId(), AutoFillLog.LEVEL_INFO, "MANUAL_SWITCH",
                    "管理员手动切换候选：" + candidate.getTitle(), detail);
            addLog(targetId, attempt.getId(), AutoFillLog.LEVEL_INFO, "DOWNLOAD_STARTED",
                    "已启动下载任务 #" + download.getId(), "补齐集数: " + joinPositions(planned));
            log.info("Manual auto-fill switch target {} ({}) -> candidate {} (task {})",
                    targetId, target.getAnimeTitle(), candidateId, download.getId());
            return getTargetDetail(targetId);
        }
    }

    private List<AutoFillAttempt> attemptsFor(AutoFillTarget target) {
        if (target == null || target.getId() == null) {
            return List.of();
        }
        return attemptRepository.findByTargetIdOrderByCreatedAtDesc(target.getId());
    }

    private Map<String, AutoFillAttempt> latestAttemptByHash(List<AutoFillAttempt> attempts) {
        Map<String, AutoFillAttempt> result = new LinkedHashMap<>();
        for (AutoFillAttempt attempt : attempts) {
            if (attempt.getInfohash() != null) {
                result.putIfAbsent(attempt.getInfohash(), attempt);
            }
        }
        return result;
    }

    private Map<String, Object> targetView(AutoFillTarget target, List<AutoFillAttempt> attempts) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", target.getId());
        view.put("userId", target.getUserId());
        view.put("animeId", target.getAnimeId());
        view.put("animeTitle", target.getAnimeTitle());
        view.put("status", target.getStatus());
        view.put("totalEpisodes", target.getTotalEpisodes());
        view.put("coveredEpisodes", target.getCoveredEpisodes());
        view.put("lastError", target.getLastError());
        view.put("lastCheckedAt", target.getLastCheckedAt());
        view.put("nextCheckAt", target.getNextCheckAt());
        view.put("updatedAt", target.getUpdatedAt());
        if (target.getId() != null) {
            view.put("candidateCount", candidateRepository.countByTargetIdAndActiveTrue(target.getId()));
            view.put("eligibleCandidateCount", candidateRepository.countByTargetIdAndActiveTrueAndEligibleTrue(target.getId()));
        } else {
            view.put("candidateCount", 0L);
            view.put("eligibleCandidateCount", 0L);
        }
        view.put("attemptCount", attempts.size());
        if (!attempts.isEmpty()) {
            view.put("latestAttempt", attemptView(attempts.get(0)));
            attempts.stream()
                    .filter(attempt -> ACTIVE_ATTEMPT_STATUSES.contains(attempt.getStatus()))
                    .findFirst()
                    .ifPresent(attempt -> view.put("activeAttempt", attemptView(attempt)));
        }
        return view;
    }

    private Map<String, Object> candidateView(AutoFillCandidate candidate, AutoFillAttempt latestAttempt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", candidate.getId());
        view.put("targetId", candidate.getTargetId());
        view.put("infohash", candidate.getInfohash());
        view.put("title", candidate.getTitle());
        view.put("magnet", candidate.getMagnet());
        view.put("pageUrl", candidate.getPageUrl());
        view.put("fileSize", candidate.getFileSize());
        view.put("publishDate", candidate.getPublishDate());
        view.put("subgroupName", candidate.getSubgroupName());
        view.put("typeName", candidate.getTypeName());
        view.put("eligible", Boolean.TRUE.equals(candidate.getEligible()));
        view.put("rejectReason", candidate.getRejectReason());
        view.put("reasonText", Boolean.TRUE.equals(candidate.getEligible())
                ? "符合规则" : explainReason(candidate.getRejectReason()));
        view.put("score", candidate.getScore());
        view.put("resolution", candidate.getResolution());
        view.put("languages", splitList(candidate.getLanguages()));
        view.put("modes", splitList(candidate.getModes()));
        List<Integer> matched = new ArrayList<>(parsePositions(candidate.getMatchedEpisodes()));
        List<Integer> planned = new ArrayList<>(parsePositions(candidate.getPlannedEpisodes()));
        matched.sort(Integer::compareTo);
        planned.sort(Integer::compareTo);
        view.put("matchedEpisodes", matched);
        view.put("plannedEpisodes", planned);
        view.put("fullSeason", Boolean.TRUE.equals(candidate.getFullSeason()));
        view.put("rankNo", candidate.getRankNo());
        view.put("active", Boolean.TRUE.equals(candidate.getActive()));
        view.put("lastSeenAt", candidate.getLastSeenAt());
        boolean attemptActive = latestAttempt != null && ACTIVE_ATTEMPT_STATUSES.contains(latestAttempt.getStatus());
        view.put("attemptActive", attemptActive);
        view.put("canSelect", Boolean.TRUE.equals(candidate.getActive())
                && Boolean.TRUE.equals(candidate.getEligible())
                && !planned.isEmpty()
                && !attemptActive);
        if (latestAttempt != null) {
            Map<String, Object> attempt = new LinkedHashMap<>();
            attempt.put("id", latestAttempt.getId());
            attempt.put("status", latestAttempt.getStatus());
            attempt.put("errorMessage", latestAttempt.getErrorMessage());
            attempt.put("downloadTaskId", latestAttempt.getDownloadTaskId());
            attempt.put("createdAt", latestAttempt.getCreatedAt());
            attempt.put("updatedAt", latestAttempt.getUpdatedAt());
            attempt.put("finishedAt", latestAttempt.getFinishedAt());
            view.put("latestAttempt", attempt);
        }
        return view;
    }

    private Map<String, Object> attemptView(AutoFillAttempt attempt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", attempt.getId());
        view.put("targetId", attempt.getTargetId());
        view.put("infohash", attempt.getInfohash());
        view.put("title", attempt.getTitle());
        view.put("magnet", attempt.getMagnet());
        view.put("pageUrl", attempt.getPageUrl());
        view.put("fileSize", attempt.getFileSize());
        view.put("publishDate", attempt.getPublishDate());
        view.put("subgroupName", attempt.getSubgroupName());
        view.put("typeName", attempt.getTypeName());
        view.put("status", attempt.getStatus());
        view.put("downloadStatus", attempt.getDownloadStatus());
        view.put("progressPercent", attempt.getProgressPercent());
        view.put("downloadedBytes", attempt.getDownloadedBytes());
        view.put("totalBytes", attempt.getTotalBytes());
        view.put("speedText", attempt.getSpeedText());
        view.put("progressUpdatedAt", attempt.getProgressUpdatedAt());
        view.put("plannedEpisodes", parsePositions(attempt.getPlannedEpisodes()));
        view.put("score", attempt.getScore());
        view.put("errorMessage", attempt.getErrorMessage());
        view.put("downloadTaskId", attempt.getDownloadTaskId());
        view.put("createdAt", attempt.getCreatedAt());
        view.put("updatedAt", attempt.getUpdatedAt());
        view.put("finishedAt", attempt.getFinishedAt());
        if (attempt.getDownloadTaskId() != null) {
            downloadTaskRepository.findById(attempt.getDownloadTaskId())
                    .ifPresent(task -> view.put("downloadTask", downloadTaskView(task)));
        }
        return view;
    }

    private Map<String, Object> downloadTaskView(ResourceDownloadTask task) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", task.getId());
        view.put("status", task.getStatus() == null ? null : task.getStatus().name());
        view.put("progressPercent", task.getProgressPercent());
        view.put("downloadedBytes", task.getDownloadedBytes());
        view.put("totalBytes", task.getTotalBytes());
        view.put("speedText", task.getSpeedText());
        view.put("errorMessage", task.getErrorMessage());
        view.put("outputMessage", task.getOutputMessage());
        view.put("startedAt", task.getStartedAt());
        view.put("finishedAt", task.getFinishedAt());
        view.put("createdAt", task.getCreatedAt());
        view.put("updatedAt", task.getUpdatedAt());
        return view;
    }

    private Map<String, Object> logView(AutoFillLog entry) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", entry.getId());
        view.put("targetId", entry.getTargetId());
        view.put("attemptId", entry.getAttemptId());
        view.put("level", entry.getLevel());
        view.put("event", entry.getEvent());
        view.put("message", entry.getMessage());
        view.put("detail", entry.getDetail());
        view.put("createdAt", entry.getCreatedAt());
        return view;
    }

    private void addLog(Long targetId, Long attemptId, String level, String event, String message, String detail) {
        if (targetId == null) {
            return;
        }
        try {
            AutoFillLog entry = new AutoFillLog();
            entry.setTargetId(targetId);
            entry.setAttemptId(attemptId);
            entry.setLevel(level == null ? AutoFillLog.LEVEL_INFO : level);
            entry.setEvent(event);
            entry.setMessage(message);
            entry.setDetail(detail);
            logRepository.save(entry);
            trimLogs(targetId);
        } catch (Exception e) {
            log.warn("Failed to save auto-fill log for target {}: {}", targetId, e.getMessage());
        }
    }

    private void trimLogs(Long targetId) {
        try {
            if (logRepository.countByTargetId(targetId) <= MAX_LOGS_PER_TARGET + 50L) {
                return;
            }
            List<AutoFillLog> keep = logRepository.findByTargetIdOrderByCreatedAtDescIdDesc(
                    targetId, PageRequest.of(0, MAX_LOGS_PER_TARGET));
            if (keep.size() >= MAX_LOGS_PER_TARGET) {
                AutoFillLog oldest = keep.get(keep.size() - 1);
                if (oldest.getId() != null) {
                    logRepository.deleteByTargetIdAndIdLessThan(targetId, oldest.getId());
                }
            }
        } catch (Exception e) {
            log.debug("Failed to trim auto-fill logs for target {}: {}", targetId, e.getMessage());
        }
    }

    private void syncTargets(AutoFillPreferences prefs) {
        dedupeTargets();
        Long effectiveLibraryId = resolveLibraryId(prefs);
        List<AnimeFollow> activeFollows = followRepository.findByStatusIn(ACTIVE_FOLLOW_STATUSES);
        Map<String, List<AnimeFollow>> followsByKey = activeFollows.stream()
                .collect(Collectors.groupingBy(this::targetKey, LinkedHashMap::new, Collectors.toList()));
        Map<String, AutoFillTarget> targetsByKey = targetRepository.findAll().stream()
                .collect(Collectors.toMap(this::targetKey, target -> target, (a, b) -> a, LinkedHashMap::new));
        Set<String> eligibleKeys = new HashSet<>();
        for (Map.Entry<String, List<AnimeFollow>> entry : followsByKey.entrySet()) {
            String key = entry.getKey();
            List<AnimeFollow> eligibleFollows = entry.getValue().stream()
                    .filter(follow -> isEligible(follow.getUserId(), prefs))
                    .toList();
            AutoFillTarget target = targetsByKey.get(key);
            if (eligibleFollows.isEmpty()) {
                if (target != null && !AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())
                        && !AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                    pauseTarget(target, "当前没有满足自动补全角色要求的活跃追番");
                }
                continue;
            }
            eligibleKeys.add(key);
            boolean created = false;
            if (target == null) {
                target = new AutoFillTarget();
                target.setFollowId(eligibleFollows.get(0).getId());
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                created = true;
            }
            Long representativeFollowId = target.getFollowId();
            AnimeFollow primary = eligibleFollows.stream()
                    .filter(follow -> Objects.equals(follow.getId(), representativeFollowId))
                    .findFirst().orElse(eligibleFollows.get(0));
            target.setUserId(primary.getUserId());
            target.setAnimeId(primary.getAnimeId());
            target.setBangumiSubjectId(primary.getBangumiSubjectId());
            if (primary.getAnimeTitle() != null && !primary.getAnimeTitle().isBlank()) {
                target.setAnimeTitle(primary.getAnimeTitle());
            }
            if (primary.getImageUrl() != null && !primary.getImageUrl().isBlank()) {
                target.setImageUrl(primary.getImageUrl());
            }
            if (effectiveLibraryId != null) {
                boolean libraryChanged = !effectiveLibraryId.equals(target.getLibraryId());
                target.setLibraryId(effectiveLibraryId);
                if (libraryChanged && AutoFillTarget.STATUS_ERROR.equals(target.getStatus())) {
                    target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                    target.setLastError(null);
                    target.setNextCheckAt(null);
                }
            }
            if (AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
                targetRepository.save(target);
                continue;
            }
            boolean resumed = false;
            if (AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())) {
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                target.setLastError(null);
                target.setNextCheckAt(null);
                resumed = true;
            }
            target = targetRepository.save(target);
            if (created) {
                addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "TARGET_CREATED",
                        "已创建自动补全目标", "番剧: " + target.getAnimeTitle());
            } else if (resumed) {
                addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "TARGET_RESUMED",
                        "目标已恢复自动补全", "番剧: " + target.getAnimeTitle());
            }
        }
        for (AutoFillTarget target : targetRepository.findAll()) {
            if (!AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())
                    && !AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())
                    && !eligibleKeys.contains(targetKey(target))) {
                pauseTarget(target, "没有符合条件且角色达标的活跃追番");
            }
        }
    }

    private void pauseTarget(AutoFillTarget target, String reason) {
        target.setStatus(AutoFillTarget.STATUS_PAUSED);
        target.setLastError(reason);
        target.setNextCheckAt(null);
        targetRepository.save(target);
        addLog(target.getId(), null, AutoFillLog.LEVEL_WARN, "TARGET_PAUSED",
                "目标已暂停：" + reason, null);
    }

    private String targetKey(AnimeFollow follow) {
        return targetKey(follow.getBangumiSubjectId(), follow.getAnimeId(), follow.getAnimeTitle());
    }

    private String targetKey(AutoFillTarget target) {
        return targetKey(target.getBangumiSubjectId(), target.getAnimeId(), target.getAnimeTitle());
    }

    private String targetKey(Long bangumiSubjectId, Long animeId, String title) {
        if (bangumiSubjectId != null) {
            return "subject:" + bangumiSubjectId;
        }
        if (animeId != null) {
            return "anime:" + animeId;
        }
        return "title:" + (title == null ? "" : title.trim().toLowerCase(Locale.ROOT));
    }

    private int targetPriority(AutoFillTarget target) {
        if (target == null) {
            return 0;
        }
        if (AutoFillTarget.STATUS_IGNORED.equals(target.getStatus())) {
            return 5;
        }
        if (target.getId() != null && !attemptRepository.findByTargetIdAndStatusIn(
                target.getId(), ACTIVE_ATTEMPT_STATUSES).isEmpty()) {
            return 4;
        }
        if (AutoFillTarget.STATUS_DOWNLOADING.equals(target.getStatus())
                || AutoFillTarget.STATUS_VERIFYING.equals(target.getStatus())) {
            return 3;
        }
        if (AutoFillTarget.STATUS_COMPLETED.equals(target.getStatus())) {
            return 2;
        }
        return 1;
    }

    private void dedupeTargets() {
        List<AutoFillTarget> all = targetRepository.findAll();
        Map<String, List<AutoFillTarget>> groups = all.stream()
                .collect(Collectors.groupingBy(this::targetKey, LinkedHashMap::new, Collectors.toList()));
        for (List<AutoFillTarget> group : groups.values()) {
            if (group.size() <= 1) {
                continue;
            }
            AutoFillTarget survivor = group.stream()
                    .sorted(Comparator.comparingInt(this::targetPriority).reversed()
                            .thenComparing(AutoFillTarget::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                    .findFirst().orElse(group.get(0));
            List<Long> mergedIds = new ArrayList<>();
            Map<String, AutoFillCandidate> survivorCandidates = candidateRepository.findByTargetId(survivor.getId())
                    .stream().collect(Collectors.toMap(AutoFillCandidate::getInfohash, c -> c,
                            (a, b) -> a, LinkedHashMap::new));
            for (AutoFillTarget duplicate : group) {
                if (duplicate == survivor || Objects.equals(duplicate.getId(), survivor.getId())) {
                    continue;
                }
                mergedIds.add(duplicate.getId());
                for (AutoFillAttempt attempt : attemptRepository.findByTargetIdOrderByCreatedAtDesc(duplicate.getId())) {
                    attempt.setTargetId(survivor.getId());
                    attemptRepository.save(attempt);
                }
                for (AutoFillCandidate candidate : candidateRepository.findByTargetId(duplicate.getId())) {
                    AutoFillCandidate existing = survivorCandidates.get(candidate.getInfohash());
                    if (existing != null) {
                        candidateRepository.delete(candidate);
                    } else {
                        candidate.setTargetId(survivor.getId());
                        candidateRepository.save(candidate);
                        survivorCandidates.put(candidate.getInfohash(), candidate);
                    }
                }
                for (AutoFillLog entry : logRepository.findByTargetId(duplicate.getId())) {
                    entry.setTargetId(survivor.getId());
                    logRepository.save(entry);
                }
                targetRepository.delete(duplicate);
            }
            if (!mergedIds.isEmpty()) {
                addLog(survivor.getId(), null, AutoFillLog.LEVEL_INFO, "TARGET_MERGED",
                        "已合并重复的番剧补全目标", "合并目标 ID: " + mergedIds);
            }
        }
    }

    private boolean isEligible(Long userId, AutoFillPreferences prefs) {
        if (userId == null) {
            return false;
        }
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getIsActive())) {
            return false;
        }
        List<String> roles = roleInterfaceImpl.getRoleList(userId, "login");
        return RoleLevels.hasAtLeast(roles, prefs.minRole());
    }

    private Long resolveLibraryId(AutoFillPreferences prefs) {
        if (prefs.libraryId() != null) {
            return mediaLibraryRepository.findById(prefs.libraryId())
                    .map(MediaLibrary::getId)
                    .orElse(null);
        }
        List<MediaLibrary> libraries = mediaLibraryRepository.findAll();
        return libraries.isEmpty() ? null : libraries.get(0).getId();
    }

    private boolean isResourceSearchReady() {
        ResourceSearchHealthVO health = resourceSearchProxyService.getHealth(false);
        return health != null && health.isConfigured() && health.isAvailable();
    }

    private void processDueTargets(AutoFillPreferences prefs, boolean force) {
        LocalDateTime now = LocalDateTime.now();
        List<AutoFillTarget> targets = targetRepository.findByStatusIn(List.of(
                AutoFillTarget.STATUS_ACTIVE, AutoFillTarget.STATUS_WAITING,
                AutoFillTarget.STATUS_DOWNLOADING, AutoFillTarget.STATUS_VERIFYING,
                AutoFillTarget.STATUS_COMPLETED, AutoFillTarget.STATUS_ERROR));
        for (AutoFillTarget target : targets) {
            if (!force && target.getNextCheckAt() != null && target.getNextCheckAt().isAfter(now)) {
                continue;
            }
            try {
                processTarget(target, prefs);
            } catch (Exception e) {
                log.warn("Auto-fill target {} ({}) failed: {}", target.getId(), target.getAnimeTitle(), e.getMessage());
                target.setStatus(AutoFillTarget.STATUS_ERROR);
                target.setLastError(e.getMessage());
                target.setLastCheckedAt(now);
                target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
                targetRepository.save(target);
                addLog(target.getId(), null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR",
                        "目标处理异常：" + e.getMessage(), null);
            }
        }
    }

    private void processTarget(AutoFillTarget target, AutoFillPreferences prefs) {
        LocalDateTime now = LocalDateTime.now();
        AutoFillMetadataService.ResolvedTarget resolved = metadataService.resolve(
                target.getAnimeId(), target.getBangumiSubjectId(), target.getAnimeTitle());
        if (resolved == null) {
            target.setStatus(AutoFillTarget.STATUS_ERROR);
            target.setLastError("无法获取番剧元数据，请检查资源/弹弹配置");
            target.setLastCheckedAt(now);
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            addLog(target.getId(), null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR",
                    "无法获取番剧元数据，请检查资源/弹弹配置", null);
            return;
        }
        applyResolvedTarget(target, resolved);
        AutoFillAttempt active = attemptRepository.findByTargetIdAndStatusIn(target.getId(), ACTIVE_ATTEMPT_STATUSES)
                .stream().max(Comparator.comparing(AutoFillAttempt::getId)).orElse(null);
        if (prefs.excludeAiring() && resolved.airing()) {
            if (active != null) {
                cancelAttempt(active, "连载中番剧已按配置排除，取消当前尝试");
            }
            target.setStatus(AutoFillTarget.STATUS_WAITING);
            target.setLastError("连载中番剧已按配置排除");
            target.setLastCheckedAt(now);
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "TARGET_EXCLUDED_AIRING",
                    "目标为连载中番剧，已按配置排除自动补全", "番剧: " + target.getAnimeTitle());
            return;
        }
        List<AutoFillEpisode> episodes = resolved.context().episodes();
        Integer previousTotal = target.getTotalEpisodes();
        target.setTotalEpisodes(episodes.size());
        if (previousTotal != null && previousTotal != episodes.size()) {
            addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "EPISODE_COUNT_CHANGED",
                    "番剧集数已更新：" + previousTotal + " → " + episodes.size(),
                    "将按最新已播出集数重新计算缺失集");
        }
        if (episodes.isEmpty()) {
            target.setStatus(AutoFillTarget.STATUS_WAITING);
            target.setLastError("暂无已播出剧集信息");
            target.setLastCheckedAt(now);
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            addLog(target.getId(), null, AutoFillLog.LEVEL_WARN, "TARGET_WAITING", "暂无已播出剧集信息", null);
            return;
        }
        Set<Integer> covered = computeCoverage(target, resolved);
        target.setCoveredEpisodes(covered.size());
        target.setLastCheckedAt(now);
        if (covered.size() >= episodes.size()) {
            if (active != null) {
                cancelAttempt(active, "目标集数已全部覆盖，取消多余下载");
            }
            target.setStatus(AutoFillTarget.STATUS_COMPLETED);
            target.setLastError(null);
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            return;
        }
        Set<Integer> missing = computeMissing(episodes, covered);
        if (active != null) {
            Set<Integer> planned = parsePositions(active.getPlannedEpisodes());
            boolean includesAlreadyCovered = planned.stream().anyMatch(covered::contains);
            if (includesAlreadyCovered && isAttemptInProgress(active)) {
                cancelAttempt(active, "媒体库覆盖情况已变化，取消下载并重新规划缺失集");
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                target.setLastError(null);
                target.setNextCheckAt(now);
                targetRepository.save(target);
                return;
            }
            monitorAttempt(target, active, prefs);
            return;
        }
        if (target.getLibraryId() == null) {
            target.setStatus(AutoFillTarget.STATUS_ERROR);
            target.setLastError("未配置可用的媒体库");
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            addLog(target.getId(), null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR", "未配置可用的媒体库", null);
            return;
        }
        CandidateSearchSummary summary;
        try {
            summary = searchAndPersistCandidates(target, resolved, missing, prefs);
        } catch (Exception e) {
            target.setStatus(AutoFillTarget.STATUS_ERROR);
            target.setLastError("资源搜索失败: " + e.getMessage());
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            addLog(target.getId(), null, AutoFillLog.LEVEL_ERROR, "TARGET_ERROR",
                    "资源搜索失败：" + e.getMessage(), "检索词: " + resolved.queries());
            return;
        }
        logCandidateSearch(target, resolved, missing, summary);
        Set<String> attempted = attemptRepository.findByTargetIdOrderByCreatedAtDesc(target.getId()).stream()
                .map(AutoFillAttempt::getInfohash).collect(Collectors.toSet());
        int skipped = 0;
        for (AutoFillCandidate candidate : summary.eligibleCandidates()) {
            Set<Integer> planned = parsePositions(candidate.getPlannedEpisodes());
            planned.retainAll(missing);
            if (planned.isEmpty()) {
                continue;
            }
            if (attempted.contains(candidate.getInfohash())) {
                skipped++;
                continue;
            }
            if (downloadTaskRepository.existsByMagnet(candidate.getMagnet())) {
                skipped++;
                continue;
            }
            ResourceSearchDownloadRequest request = new ResourceSearchDownloadRequest(
                    candidate.getTitle(), candidate.getMagnet(), candidate.getPageUrl(), candidate.getFileSize(),
                    candidate.getPublishDate(), candidate.getSubgroupName(), candidate.getTypeName(), target.getLibraryId());
            try {
                ResourceSearchVO.DownloadTask download = resourceDownloadService.startDownload(request);
                AutoFillAttempt attempt = new AutoFillAttempt();
                attempt.setTargetId(target.getId());
                attempt.setInfohash(candidate.getInfohash());
                attempt.setTitle(candidate.getTitle());
                attempt.setMagnet(candidate.getMagnet());
                attempt.setPageUrl(candidate.getPageUrl());
                attempt.setFileSize(candidate.getFileSize());
                attempt.setPublishDate(candidate.getPublishDate());
                attempt.setSubgroupName(candidate.getSubgroupName());
                attempt.setTypeName(candidate.getTypeName());
                attempt.setLibraryId(target.getLibraryId());
                attempt.setDownloadTaskId(download.getId());
                attempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
                attempt.setPlannedEpisodes(joinPositions(planned));
                attempt.setScore(candidate.getScore());
                initializeProgress(attempt, download, now);
                attemptRepository.save(attempt);
                target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
                target.setLastError(null);
                target.setNextCheckAt(now.plusMinutes(1));
                targetRepository.save(target);
                addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "CANDIDATE_SELECTED",
                        "自动选择候选：" + candidate.getTitle(),
                        "候选排名: #" + candidate.getRankNo()
                                + "\n字幕组: " + (candidate.getSubgroupName() == null ? "-" : candidate.getSubgroupName())
                                + "\n匹配集: " + joinPositions(parsePositions(candidate.getMatchedEpisodes()))
                                + "\n本次补齐: " + joinPositions(planned)
                                + "\n分数: " + candidate.getScore());
                addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "DOWNLOAD_STARTED",
                        "已启动下载任务 #" + download.getId(), "补齐集数: " + joinPositions(planned));
                log.info("Auto-fill target {} ({}) started download task {} for episodes {}",
                        target.getId(), target.getAnimeTitle(), download.getId(), planned);
                return;
            } catch (Exception e) {
                log.warn("Auto-fill candidate start failed for target {}: {}", target.getId(), e.getMessage());
                addLog(target.getId(), null, AutoFillLog.LEVEL_WARN, "DOWNLOAD_START_FAILED",
                        "候选启动下载失败：" + e.getMessage(), "候选: " + candidate.getTitle());
                skipped++;
            }
        }
        target.setStatus(AutoFillTarget.STATUS_WAITING);
        target.setLastError(skipped > 0 ? "暂无新的可用候选资源（已跳过 " + skipped + " 个）" : "暂无符合条件的候选资源");
        target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
        targetRepository.save(target);
        addLog(target.getId(), null, AutoFillLog.LEVEL_WARN, "TARGET_WAITING",
                target.getLastError(), "已尝试候选会跳过；可在详情中刷新候选或手动切换");
    }

    private boolean isAttemptInProgress(AutoFillAttempt attempt) {
        return AutoFillAttempt.STATUS_PENDING.equals(attempt.getStatus())
                || AutoFillAttempt.STATUS_DOWNLOADING.equals(attempt.getStatus());
    }

    private void cancelAttempt(AutoFillAttempt attempt, String reason) {
        try {
            if (attempt.getDownloadTaskId() != null) {
                resourceDownloadService.cancelTask(attempt.getDownloadTaskId());
            }
        } catch (Exception e) {
            log.warn("Auto-fill cancel download task {} failed: {}", attempt.getDownloadTaskId(), e.getMessage());
        }
        attempt.setStatus(AutoFillAttempt.STATUS_CANCELLED);
        attempt.setDownloadStatus("CANCELLED");
        attempt.setProgressUpdatedAt(LocalDateTime.now());
        attempt.setErrorMessage(reason);
        attempt.setFinishedAt(LocalDateTime.now());
        attemptRepository.save(attempt);
        addLog(attempt.getTargetId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "ATTEMPT_CANCELLED",
                "取消候选尝试：" + attempt.getTitle(), reason);
        log.info("Auto-fill cancelled attempt {} (task {}) for target {}: {}",
                attempt.getId(), attempt.getDownloadTaskId(), attempt.getTargetId(), reason);
    }

    private void initializeProgress(AutoFillAttempt attempt, ResourceSearchVO.DownloadTask download, LocalDateTime now) {
        attempt.setDownloadStatus(download.getStatus() == null ? "PENDING" : download.getStatus());
        attempt.setProgressPercent(download.getProgressPercent() == null ? 0 : download.getProgressPercent());
        attempt.setDownloadedBytes(download.getDownloadedBytes());
        attempt.setTotalBytes(download.getTotalBytes());
        attempt.setSpeedText(download.getSpeedText());
        attempt.setProgressUpdatedAt(now);
    }

    private void recordProgress(AutoFillAttempt attempt, ResourceDownloadTask task, LocalDateTime now) {
        attempt.setDownloadStatus(task.getStatus() == null ? null : task.getStatus().name());
        attempt.setProgressPercent(task.getProgressPercent());
        attempt.setDownloadedBytes(task.getDownloadedBytes());
        attempt.setTotalBytes(task.getTotalBytes());
        attempt.setSpeedText(task.getSpeedText());
        attempt.setProgressUpdatedAt(now);
    }

    private void monitorAttempt(AutoFillTarget target, AutoFillAttempt attempt, AutoFillPreferences prefs) {
        LocalDateTime now = LocalDateTime.now();
        ResourceDownloadTask task = attempt.getDownloadTaskId() == null ? null
                : downloadTaskRepository.findById(attempt.getDownloadTaskId()).orElse(null);
        if (task == null) {
            failAttempt(target, attempt, "下载任务记录不存在", AutoFillAttempt.STATUS_FAILED);
            return;
        }
        recordProgress(attempt, task, now);
        ResourceDownloadTask.DownloadStatus status = task.getStatus();
        if (status == ResourceDownloadTask.DownloadStatus.PENDING
                || status == ResourceDownloadTask.DownloadStatus.RUNNING
                || status == ResourceDownloadTask.DownloadStatus.SEEDING
                || status == ResourceDownloadTask.DownloadStatus.MOVING
                || status == ResourceDownloadTask.DownloadStatus.SCANNING) {
            attempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
            attemptRepository.save(attempt);
            if (!AutoFillTarget.STATUS_DOWNLOADING.equals(target.getStatus())) {
                addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "DOWNLOAD_STATUS",
                        "下载任务 #" + task.getId() + " 进行中（任务状态: " + status + "）",
                        "候选: " + attempt.getTitle());
            }
            target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
            target.setLastError(null);
            target.setNextCheckAt(now.plusMinutes(1));
            targetRepository.save(target);
            return;
        }
        if (status == ResourceDownloadTask.DownloadStatus.FAILED
                || status == ResourceDownloadTask.DownloadStatus.STALLED
                || status == ResourceDownloadTask.DownloadStatus.CANCELLED) {
            String mapped = status == ResourceDownloadTask.DownloadStatus.STALLED
                    ? AutoFillAttempt.STATUS_STALLED
                    : status == ResourceDownloadTask.DownloadStatus.CANCELLED
                    ? AutoFillAttempt.STATUS_CANCELLED : AutoFillAttempt.STATUS_FAILED;
            failAttempt(target, attempt, task.getErrorMessage() != null ? task.getErrorMessage() : "下载任务结束: " + status, mapped);
            return;
        }
        if (status == ResourceDownloadTask.DownloadStatus.COMPLETED) {
            if (attempt.getFinishedAt() == null) {
                attempt.setFinishedAt(now);
            }
            AutoFillMetadataService.ResolvedTarget resolved = metadataService.resolve(
                    target.getAnimeId(), target.getBangumiSubjectId(), target.getAnimeTitle());
            if (resolved == null) {
                long waited = attempt.getFinishedAt() == null ? 0
                        : java.time.Duration.between(attempt.getFinishedAt(), now).toMinutes();
                if (attempt.getFinishedAt() != null && waited >= MATCH_GRACE_MINUTES) {
                    failAttempt(target, attempt, "下载完成但无法获取元数据确认目标集数", AutoFillAttempt.STATUS_FAILED);
                    return;
                }
                boolean changed = !AutoFillAttempt.STATUS_WAITING_MATCH.equals(attempt.getStatus());
                attempt.setStatus(AutoFillAttempt.STATUS_WAITING_MATCH);
                attemptRepository.save(attempt);
                target.setStatus(AutoFillTarget.STATUS_VERIFYING);
                target.setLastError("下载完成，等待元数据确认");
                target.setNextCheckAt(now.plusMinutes(1));
                targetRepository.save(target);
                if (changed) {
                    addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "WAITING_MATCH",
                            "下载完成，等待元数据确认", "候选: " + attempt.getTitle());
                }
                return;
            }
            applyResolvedTarget(target, resolved);
            Set<Integer> covered = computeCoverage(target, resolved);
            Set<Integer> planned = parsePositions(attempt.getPlannedEpisodes());
            target.setCoveredEpisodes(covered.size());
            target.setTotalEpisodes(resolved.context().episodes().size());
            target.setLastCheckedAt(now);
            if (!planned.isEmpty() && covered.containsAll(planned)) {
                attempt.setStatus(AutoFillAttempt.STATUS_VERIFIED);
                attempt.setErrorMessage(null);
                attempt.setFinishedAt(now);
                attemptRepository.save(attempt);
                boolean allCovered = covered.size() >= resolved.context().episodes().size();
                target.setStatus(allCovered ? AutoFillTarget.STATUS_COMPLETED : AutoFillTarget.STATUS_ACTIVE);
                target.setLastError(null);
                target.setNextCheckAt(now.plusMinutes(allCovered ? prefs.checkIntervalMinutes() : 1));
                targetRepository.save(target);
                addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "VERIFIED",
                        "候选验证通过：计划集数已全部入库匹配",
                        "候选: " + attempt.getTitle() + "\n已验证集数: " + joinPositions(planned)
                                + "\n当前覆盖: " + covered.size() + "/" + resolved.context().episodes().size());
                if (allCovered) {
                    addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "TARGET_COMPLETED",
                            "目标集数已全部覆盖", "已覆盖 " + covered.size() + "/" + resolved.context().episodes().size());
                }
                return;
            }
            long waited = java.time.Duration.between(attempt.getFinishedAt(), now).toMinutes();
            if (waited >= MATCH_GRACE_MINUTES) {
                failAttempt(target, attempt, "下载完成但入库匹配未确认目标集数，已停止等待", AutoFillAttempt.STATUS_FAILED);
            } else {
                boolean changed = !AutoFillAttempt.STATUS_WAITING_MATCH.equals(attempt.getStatus());
                attempt.setStatus(AutoFillAttempt.STATUS_WAITING_MATCH);
                attemptRepository.save(attempt);
                target.setStatus(AutoFillTarget.STATUS_VERIFYING);
                target.setLastError("下载完成，等待媒体库扫描与弹弹匹配确认");
                target.setNextCheckAt(now.plusMinutes(1));
                targetRepository.save(target);
                if (changed) {
                    addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_INFO, "WAITING_MATCH",
                            "下载完成，等待媒体库扫描与弹弹匹配确认",
                            "候选: " + attempt.getTitle() + "\n计划集数: " + joinPositions(planned));
                }
            }
        }
    }

    private void failAttempt(AutoFillTarget target, AutoFillAttempt attempt, String message, String status) {
        LocalDateTime now = LocalDateTime.now();
        attempt.setStatus(status);
        attempt.setDownloadStatus(status);
        attempt.setProgressUpdatedAt(now);
        attempt.setErrorMessage(message);
        attempt.setFinishedAt(now);
        attemptRepository.save(attempt);
        target.setStatus(AutoFillTarget.STATUS_ACTIVE);
        target.setLastError("候选资源失败，将更换候选: " + message);
        target.setLastCheckedAt(now);
        target.setNextCheckAt(now);
        targetRepository.save(target);
        String event = AutoFillAttempt.STATUS_STALLED.equals(status) ? "DOWNLOAD_STALLED"
                : AutoFillAttempt.STATUS_CANCELLED.equals(status) ? "DOWNLOAD_CANCELLED" : "DOWNLOAD_FAILED";
        String label = AutoFillAttempt.STATUS_STALLED.equals(status) ? "候选下载停滞"
                : AutoFillAttempt.STATUS_CANCELLED.equals(status) ? "候选下载被取消" : "候选尝试失败";
        addLog(target.getId(), attempt.getId(), AutoFillLog.LEVEL_WARN, event,
                label + "：" + message,
                "候选: " + attempt.getTitle() + "\n下载任务: #" + attempt.getDownloadTaskId()
                        + "\n计划集数: " + attempt.getPlannedEpisodes());
    }

    private void applyResolvedTarget(AutoFillTarget target, AutoFillMetadataService.ResolvedTarget resolved) {
        if (resolved.animeId() != null) {
            target.setAnimeId(resolved.animeId());
        }
        if (resolved.animeTitle() != null && !resolved.animeTitle().isBlank()) {
            target.setAnimeTitle(resolved.animeTitle());
        }
    }

    private Set<Integer> computeCoverage(AutoFillTarget target, AutoFillMetadataService.ResolvedTarget resolved) {
        return computeCoverage(target == null ? null : target.getAnimeId(), resolved);
    }

    private Set<Integer> computeCoverage(Long animeId, AutoFillMetadataService.ResolvedTarget resolved) {
        Set<Integer> covered = new LinkedHashSet<>();
        if (animeId == null || resolved.context().episodes().isEmpty()) {
            return covered;
        }
        Map<String, Integer> byEpisodeId = new HashMap<>();
        for (AutoFillEpisode episode : resolved.context().episodes()) {
            if (episode.episodeId() != null) {
                byEpisodeId.put(episode.episodeId(), episode.position());
            }
        }
        List<MediaFile> files = mediaFileRepository.findByAnimeId(
                animeId, PageRequest.of(0, 1000, Sort.by(Sort.Direction.ASC, "id"))).getContent();
        for (MediaFile file : files) {
            if (file.getMatchStatus() != MatchStatus.MATCHED || file.getEpisodeId() == null) {
                continue;
            }
            Integer position = byEpisodeId.get(file.getEpisodeId());
            if (position != null) {
                covered.add(position);
            }
        }
        return covered;
    }

    private Set<Integer> computeMissing(List<AutoFillEpisode> episodes, Set<Integer> covered) {
        Set<Integer> missing = new LinkedHashSet<>();
        for (AutoFillEpisode episode : episodes) {
            if (!covered.contains(episode.position())) {
                missing.add(episode.position());
            }
        }
        return missing;
    }

    /**
     * 检索、匹配并持久化候选快照。所有搜索结果（含被规则淘汰的候选）都会保存，
     * 便于在详情页查看淘汰原因；返回的 eligibleCandidates 已按自动调度优先级排序。
     */
    private CandidateSearchSummary searchAndPersistCandidates(
            AutoFillTarget target,
            AutoFillMetadataService.ResolvedTarget resolved,
            Set<Integer> missing,
            AutoFillPreferences prefs) {
        Map<String, ResourceSearchVO.ResourceItem> unique = new LinkedHashMap<>();
        for (String query : resolved.queries()) {
            int offset = 0;
            for (int page = 0; page < MAX_SEARCH_PAGES; page++) {
                ResourceSearchVO.ResourceListResult result =
                        resourceSearchProxyService.fetchResources(query, null, null, offset);
                if (result == null || result.getResources() == null || result.getResources().isEmpty()) {
                    break;
                }
                for (ResourceSearchVO.ResourceItem item : result.getResources()) {
                    if (item == null || item.getMagnet() == null || item.getMagnet().isBlank()) {
                        continue;
                    }
                    String infohash = extractInfohash(item.getMagnet());
                    if (infohash == null) {
                        continue;
                    }
                    unique.putIfAbsent(infohash, item);
                }
                if (!Boolean.TRUE.equals(result.getHasMore())) {
                    break;
                }
                offset += result.getResources().size();
            }
        }
        LocalDateTime now = LocalDateTime.now();
        Map<String, AutoFillCandidate> existing = candidateRepository.findByTargetId(target.getId()).stream()
                .collect(Collectors.toMap(AutoFillCandidate::getInfohash, c -> c, (a, b) -> a, LinkedHashMap::new));
        Map<String, AutoFillMatchDecision> decisions = new LinkedHashMap<>();
        boolean hasActionable = false;
        for (Map.Entry<String, ResourceSearchVO.ResourceItem> entry : unique.entrySet()) {
            AutoFillMatchDecision decision = matcher.match(resolved.context(), entry.getValue(), prefs);
            decisions.put(entry.getKey(), decision);
            if (decision.eligible() && decision.plannedPositions().stream().anyMatch(missing::contains)) {
                hasActionable = true;
            }
        }
        boolean qualityFallback = false;
        int effectiveMinResolution = prefs.minResolution();
        if (!hasActionable && prefs.allowQualityFallback() && prefs.minResolution() > 480) {
            AutoFillPreferences fallbackPrefs = prefs.withMinResolution(480);
            decisions.clear();
            for (Map.Entry<String, ResourceSearchVO.ResourceItem> entry : unique.entrySet()) {
                decisions.put(entry.getKey(), matcher.match(resolved.context(), entry.getValue(), fallbackPrefs));
            }
            qualityFallback = true;
            effectiveMinResolution = 480;
        }
        List<AutoFillCandidate> rows = new ArrayList<>();
        List<CandidateChoice> choices = new ArrayList<>();
        Map<String, Long> rejectReasonCounts = new LinkedHashMap<>();
        for (Map.Entry<String, ResourceSearchVO.ResourceItem> entry : unique.entrySet()) {
            String infohash = entry.getKey();
            ResourceSearchVO.ResourceItem item = entry.getValue();
            AutoFillMatchDecision decision = decisions.get(infohash);
            AutoFillCandidate candidate = existing.remove(infohash);
            if (candidate == null) {
                candidate = new AutoFillCandidate();
                candidate.setTargetId(target.getId());
                candidate.setInfohash(infohash);
            }
            String title = item.getTitle() == null ? "" : item.getTitle();
            candidate.setTitle(title);
            candidate.setMagnet(item.getMagnet());
            candidate.setPageUrl(item.getPageUrl());
            candidate.setFileSize(item.getFileSize());
            candidate.setPublishDate(item.getPublishDate());
            candidate.setSubgroupName(item.getSubgroupName());
            candidate.setTypeName(item.getTypeName());
            candidate.setEligible(decision.eligible());
            candidate.setScore(decision.score());
            candidate.setResolution(decision.resolution());
            candidate.setLanguages(joinSet(decision.languages()));
            candidate.setModes(joinSet(decision.modes()));
            candidate.setFullSeason(decision.fullSeason());
            candidate.setActive(true);
            candidate.setLastSeenAt(now);
            if (decision.eligible()) {
                Set<Integer> planned = new LinkedHashSet<>(decision.plannedPositions());
                planned.retainAll(missing);
                candidate.setRejectReason(null);
                candidate.setMatchedEpisodes(joinPositions(decision.plannedPositions()));
                candidate.setPlannedEpisodes(joinPositions(planned));
                choices.add(new CandidateChoice(candidate, decision, planned));
            } else {
                candidate.setRejectReason(decision.reason());
                candidate.setMatchedEpisodes(null);
                candidate.setPlannedEpisodes(null);
                rejectReasonCounts.merge(decision.reason(), 1L, Long::sum);
            }
            rows.add(candidate);
        }
        for (AutoFillCandidate stale : existing.values()) {
            stale.setActive(false);
            rows.add(stale);
        }
        choices.sort((a, b) -> {
            int c = Integer.compare(b.planned().size(), a.planned().size());
            if (c != 0) return c;
            int aExtra = a.decision().plannedPositions().size() - a.planned().size();
            int bExtra = b.decision().plannedPositions().size() - b.planned().size();
            c = Integer.compare(aExtra, bExtra);
            if (c != 0) return c;
            c = Integer.compare(b.decision().score(), a.decision().score());
            if (c != 0) return c;
            c = Integer.compare(b.decision().resolution(), a.decision().resolution());
            if (c != 0) return c;
            String da = a.candidate().getPublishDate() == null ? "" : a.candidate().getPublishDate();
            String db = b.candidate().getPublishDate() == null ? "" : b.candidate().getPublishDate();
            return db.compareTo(da);
        });
        int rank = 1;
        List<AutoFillCandidate> eligibleCandidates = new ArrayList<>();
        for (CandidateChoice choice : choices) {
            choice.candidate().setRankNo(rank++);
            eligibleCandidates.add(choice.candidate());
        }
        int rejectedRank = rank;
        for (AutoFillCandidate row : rows.stream()
                .filter(item -> !Boolean.TRUE.equals(item.getEligible()))
                .sorted(Comparator.comparing(item -> item.getTitle() == null ? "" : item.getTitle()))
                .toList()) {
            row.setRankNo(rejectedRank++);
        }
        if (!rows.isEmpty()) {
            candidateRepository.saveAll(rows);
        }
        int actionable = (int) choices.stream().filter(choice -> !choice.planned().isEmpty()).count();
        return new CandidateSearchSummary(eligibleCandidates, unique.size(), choices.size(), actionable,
                rejectReasonCounts, qualityFallback, effectiveMinResolution);
    }

    private void logCandidateSearch(AutoFillTarget target, AutoFillMetadataService.ResolvedTarget resolved,
                                    Set<Integer> missing, CandidateSearchSummary summary) {
        StringBuilder detail = new StringBuilder();
        detail.append("检索词: ").append(resolved.queries()).append('\n');
        detail.append("当前缺失集: ").append(joinPositions(missing)).append('\n');
        detail.append("候选总数: ").append(summary.total())
                .append("，符合规则: ").append(summary.eligible())
                .append("，可补齐缺失集: ").append(summary.actionable()).append('\n');
        if (summary.qualityFallback()) {
            detail.append("画质回退: 目标画质均无可用候选，最低要求降至 ")
                    .append(summary.effectiveMinResolution()).append("P\n");
        }
        if (!summary.rejectReasonCounts().isEmpty()) {
            detail.append("淘汰原因:\n");
            summary.rejectReasonCounts().forEach((reason, count) ->
                    detail.append("  - ").append(explainReason(reason)).append(" × ").append(count).append('\n'));
        }
        if (!summary.eligibleCandidates().isEmpty()) {
            detail.append("优先候选:\n");
            int shown = 0;
            for (AutoFillCandidate candidate : summary.eligibleCandidates()) {
                if (shown >= 10) {
                    detail.append("  ... 其余 ").append(summary.eligibleCandidates().size() - shown).append(" 个\n");
                    break;
                }
                detail.append("  #").append(candidate.getRankNo()).append(' ')
                        .append(candidate.getTitle())
                        .append(" | 本次补齐: ").append(candidate.getPlannedEpisodes() == null
                                ? "无" : candidate.getPlannedEpisodes())
                        .append(" | 匹配集: ").append(candidate.getMatchedEpisodes() == null
                                ? "无" : candidate.getMatchedEpisodes())
                        .append(" | 分数: ").append(candidate.getScore())
                        .append(" | 字幕组: ").append(candidate.getSubgroupName() == null
                                ? "-" : candidate.getSubgroupName())
                        .append('\n');
                shown++;
            }
        }
        addLog(target.getId(), null, AutoFillLog.LEVEL_INFO, "SEARCH",
                "检索到 " + summary.total() + " 个候选，符合规则 " + summary.eligible()
                        + " 个，可补齐缺失集 " + summary.actionable() + " 个"
                        + (summary.qualityFallback() ? "（已降低画质匹配）" : ""),
                detail.toString());
    }

    private String explainReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "未通过规则匹配";
        }
        if (reason.startsWith("season_mismatch:")) {
            String value = reason.substring("season_mismatch:".length()).replace("!=", "，目标 ");
            return "季度不匹配（候选 " + value + "）";
        }
        if (reason.startsWith("below_min_resolution:")) {
            return "分辨率 " + reason.substring("below_min_resolution:".length()) + " 低于最低要求";
        }
        if (reason.startsWith("exceeds_max_size:")) {
            return "资源体积 " + reason.substring("exceeds_max_size:".length()) + " 超过单番剧上限";
        }
        if (reason.startsWith("subtitle_language_not_accepted:")) {
            return "字幕语言不符合偏好（" + reason.substring("subtitle_language_not_accepted:".length()) + "）";
        }
        if (reason.startsWith("subtitle_mode_not_accepted:")) {
            return "字幕模式不符合偏好（" + reason.substring("subtitle_mode_not_accepted:".length()) + "）";
        }
        if (reason.startsWith("excluded_subgroup:")) {
            return "命中排除字幕组：" + reason.substring("excluded_subgroup:".length());
        }
        return switch (reason) {
            case "matched" -> "符合规则";
            case "empty_candidate" -> "空候选";
            case "non_video" -> "非正片资源（原声带/广播剧等）";
            case "movie_or_extended_for_non_movie_target" -> "非剧场版目标不匹配剧场版/加长版";
            case "standalone_special_for_tv_target" -> "独立特别篇不用于 TV 目标";
            case "sibling_title_matched" -> "命中同系列其他作品标题";
            case "base_title_not_matched" -> "标题未匹配番剧基础标题";
            case "multi_season_pack_without_target" -> "跨季合集不包含目标季";
            case "season_marker_but_target_ambiguous" -> "候选含多季标记但目标季无法确定";
            case "season_code_but_target_ambiguous" -> "候选 Sxx 编码无法确定目标季";
            case "sequel_without_season_marker" -> "疑似续作但缺少目标季标记";
            case "multi_season_pack" -> "跨季合集（未开启允许跨季合集）";
            case "unknown_resolution" -> "标题无法识别分辨率";
            case "no_chinese_subtitle_evidence" -> "标题缺少中文字幕证据";
            case "episodes_not_in_target" -> "集号无法映射到目标季";
            default -> reason;
        };
    }

    private String joinSet(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.stream().filter(Objects::nonNull).sorted().collect(Collectors.joining(","));
    }

    private List<String> splitList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : value.split(",")) {
            if (!part.isBlank()) {
                result.add(part.trim());
            }
        }
        return result;
    }

    private String extractInfohash(String magnet) {
        if (magnet == null) {
            return null;
        }
        Matcher m = BTIH.matcher(magnet);
        if (!m.find()) {
            return null;
        }
        String raw = m.group(1);
        if (raw.length() == 40) {
            return raw.toLowerCase(Locale.ROOT);
        }
        try {
            byte[] decoded = base32Decode(raw.toUpperCase(Locale.ROOT));
            StringBuilder hex = new StringBuilder(decoded.length * 2);
            for (byte b : decoded) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return raw.toLowerCase(Locale.ROOT);
        }
    }

    private byte[] base32Decode(String input) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        int length = input.length();
        byte[] output = new byte[length * 5 / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int index = 0;
        for (int i = 0; i < length; i++) {
            int value = alphabet.indexOf(input.charAt(i));
            if (value < 0) {
                throw new IllegalArgumentException("invalid base32");
            }
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                output[index++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return output;
    }

    private String joinPositions(Collection<Integer> positions) {
        if (positions == null || positions.isEmpty()) {
            return "";
        }
        return positions.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private Set<Integer> parsePositions(String value) {
        Set<Integer> positions = new LinkedHashSet<>();
        if (value == null || value.isBlank()) {
            return positions;
        }
        for (String part : value.split(",")) {
            try {
                positions.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return positions;
    }

    private record CandidateChoice(AutoFillCandidate candidate, AutoFillMatchDecision decision, Set<Integer> planned) {
    }

    private record CandidateSearchSummary(
            List<AutoFillCandidate> eligibleCandidates,
            int total,
            int eligible,
            int actionable,
            Map<String, Long> rejectReasonCounts,
            boolean qualityFallback,
            int effectiveMinResolution
    ) {
    }
}

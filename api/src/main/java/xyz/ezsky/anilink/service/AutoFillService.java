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
import xyz.ezsky.anilink.model.entity.AutoFillTarget;
import xyz.ezsky.anilink.model.entity.MatchStatus;
import xyz.ezsky.anilink.model.entity.MediaFile;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
import xyz.ezsky.anilink.model.entity.ResourceDownloadTask;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.model.vo.ResourceSearchVO;
import xyz.ezsky.anilink.repository.AnimeFollowRepository;
import xyz.ezsky.anilink.repository.AutoFillAttemptRepository;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private static final Pattern BTIH = Pattern.compile("btih:([0-9a-fA-F]{40}|[A-Z2-7]{32})", Pattern.CASE_INSENSITIVE);
    private static final List<String> ACTIVE_FOLLOW_STATUSES = List.of("wish", "watching");
    private static final List<String> ACTIVE_ATTEMPT_STATUSES = List.of(
            AutoFillAttempt.STATUS_PENDING,
            AutoFillAttempt.STATUS_DOWNLOADING,
            AutoFillAttempt.STATUS_WAITING_MATCH
    );

    private final SiteConfigService siteConfigService;
    private final AutoFillTargetRepository targetRepository;
    private final AutoFillAttemptRepository attemptRepository;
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
        AutoFillPreferences prefs = siteConfigService.getAutoFillPreferences();
        if (!prefs.enabled()) {
            return;
        }
        syncTargets(prefs);
        processDueTargets(prefs, force);
    }

    /**
     * 管理员手动触发一次（异步），用于后台“立即检查”按钮。
     */
    public void triggerNowAsync() {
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
        List<AutoFillTarget> targets = targetRepository.findAll();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String status : List.of(AutoFillTarget.STATUS_ACTIVE, AutoFillTarget.STATUS_WAITING,
                AutoFillTarget.STATUS_DOWNLOADING, AutoFillTarget.STATUS_VERIFYING,
                AutoFillTarget.STATUS_COMPLETED, AutoFillTarget.STATUS_PAUSED, AutoFillTarget.STATUS_ERROR)) {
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
                .forEach(target -> {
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
                    List<AutoFillAttempt> attempts = attemptRepository.findByTargetIdOrderByCreatedAtDesc(target.getId());
                    if (!attempts.isEmpty()) {
                        AutoFillAttempt latest = attempts.get(0);
                        view.put("latestAttempt", attemptView(latest));
                    }
                    targetViews.add(view);
                });
        result.put("targets", targetViews);
        return result;
    }

    private Map<String, Object> attemptView(AutoFillAttempt attempt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", attempt.getId());
        view.put("title", attempt.getTitle());
        view.put("subgroupName", attempt.getSubgroupName());
        view.put("status", attempt.getStatus());
        view.put("plannedEpisodes", attempt.getPlannedEpisodes());
        view.put("score", attempt.getScore());
        view.put("errorMessage", attempt.getErrorMessage());
        view.put("downloadTaskId", attempt.getDownloadTaskId());
        view.put("createdAt", attempt.getCreatedAt());
        view.put("updatedAt", attempt.getUpdatedAt());
        return view;
    }

    private void syncTargets(AutoFillPreferences prefs) {
        List<AnimeFollow> activeFollows = followRepository.findByStatusIn(ACTIVE_FOLLOW_STATUSES);
        Set<Long> activeFollowIds = new HashSet<>();
        Long effectiveLibraryId = resolveLibraryId(prefs);
        for (AnimeFollow follow : activeFollows) {
            activeFollowIds.add(follow.getId());
            boolean eligible = isEligible(follow.getUserId(), prefs);
            AutoFillTarget target = targetRepository.findByFollowId(follow.getId()).orElse(null);
            if (!eligible) {
                if (target != null && !AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())) {
                    target.setStatus(AutoFillTarget.STATUS_PAUSED);
                    target.setLastError("当前用户角色不满足自动补全要求（需要 " + prefs.minRole() + " 及以上）");
                    target.setNextCheckAt(null);
                    targetRepository.save(target);
                }
                continue;
            }
            if (target == null) {
                target = new AutoFillTarget();
                target.setFollowId(follow.getId());
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
            }
            target.setUserId(follow.getUserId());
            target.setAnimeId(follow.getAnimeId());
            target.setBangumiSubjectId(follow.getBangumiSubjectId());
            target.setAnimeTitle(follow.getAnimeTitle());
            target.setImageUrl(follow.getImageUrl());
            if (effectiveLibraryId != null) {
                boolean libraryChanged = !effectiveLibraryId.equals(target.getLibraryId());
                target.setLibraryId(effectiveLibraryId);
                if (libraryChanged && AutoFillTarget.STATUS_ERROR.equals(target.getStatus())) {
                    target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                    target.setLastError(null);
                    target.setNextCheckAt(null);
                }
            }
            if (AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())) {
                target.setStatus(AutoFillTarget.STATUS_ACTIVE);
                target.setLastError(null);
                target.setNextCheckAt(null);
            }
            targetRepository.save(target);
        }
        for (AutoFillTarget target : targetRepository.findAll()) {
            if (!activeFollowIds.contains(target.getFollowId())
                    && !AutoFillTarget.STATUS_PAUSED.equals(target.getStatus())) {
                target.setStatus(AutoFillTarget.STATUS_PAUSED);
                target.setLastError("追番已取消或状态不再活跃");
                target.setNextCheckAt(null);
                targetRepository.save(target);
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
            return;
        }
        applyResolvedTarget(target, resolved);
        List<AutoFillEpisode> episodes = resolved.context().episodes();
        target.setTotalEpisodes(episodes.size());
        if (episodes.isEmpty()) {
            target.setStatus(AutoFillTarget.STATUS_WAITING);
            target.setLastError("暂无已播出剧集信息");
            target.setLastCheckedAt(now);
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            return;
        }
        Set<Integer> covered = computeCoverage(target, resolved);
        target.setCoveredEpisodes(covered.size());
        target.setLastCheckedAt(now);
        AutoFillAttempt active = attemptRepository.findByTargetIdAndStatusIn(target.getId(), ACTIVE_ATTEMPT_STATUSES)
                .stream().max(Comparator.comparing(AutoFillAttempt::getId)).orElse(null);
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
        Set<Integer> missing = new LinkedHashSet<>();
        for (AutoFillEpisode episode : episodes) {
            if (!covered.contains(episode.position())) {
                missing.add(episode.position());
            }
        }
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
            return;
        }
        List<CandidateChoice> choices;
        try {
            choices = searchAndRank(resolved, prefs);
        } catch (Exception e) {
            target.setStatus(AutoFillTarget.STATUS_ERROR);
            target.setLastError("资源搜索失败: " + e.getMessage());
            target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
            targetRepository.save(target);
            return;
        }
        // 优先覆盖更多缺失集；覆盖集数相同时，优先不会额外下载已覆盖集的候选（如只缺第 7 集时优先单集资源）。
        choices.sort((a, b) -> {
            int aMissing = (int) a.decision().plannedPositions().stream().filter(missing::contains).count();
            int bMissing = (int) b.decision().plannedPositions().stream().filter(missing::contains).count();
            int c = Integer.compare(bMissing, aMissing);
            if (c != 0) return c;
            int aExtra = a.decision().plannedPositions().size() - aMissing;
            int bExtra = b.decision().plannedPositions().size() - bMissing;
            c = Integer.compare(aExtra, bExtra);
            if (c != 0) return c;
            return Integer.compare(b.decision().score(), a.decision().score());
        });
        Set<String> attempted = attemptRepository.findByTargetIdOrderByCreatedAtDesc(target.getId()).stream()
                .map(AutoFillAttempt::getInfohash).collect(Collectors.toSet());
        int skipped = 0;
        for (CandidateChoice choice : choices) {
            ResourceSearchVO.ResourceItem item = choice.item();
            String infohash = extractInfohash(item.getMagnet());
            if (infohash == null || attempted.contains(infohash)) {
                skipped++;
                continue;
            }
            List<Integer> planned = choice.decision().plannedPositions().stream()
                    .filter(missing::contains).sorted().toList();
            if (planned.isEmpty()) {
                continue;
            }
            if (downloadTaskRepository.existsByMagnet(item.getMagnet())) {
                skipped++;
                continue;
            }
            ResourceSearchDownloadRequest request = new ResourceSearchDownloadRequest(
                    item.getTitle(), item.getMagnet(), item.getPageUrl(), item.getFileSize(),
                    item.getPublishDate(), item.getSubgroupName(), item.getTypeName(), target.getLibraryId());
            try {
                ResourceSearchVO.DownloadTask download = resourceDownloadService.startDownload(request);
                AutoFillAttempt attempt = new AutoFillAttempt();
                attempt.setTargetId(target.getId());
                attempt.setInfohash(infohash);
                attempt.setTitle(item.getTitle());
                attempt.setMagnet(item.getMagnet());
                attempt.setPageUrl(item.getPageUrl());
                attempt.setFileSize(item.getFileSize());
                attempt.setPublishDate(item.getPublishDate());
                attempt.setSubgroupName(item.getSubgroupName());
                attempt.setLibraryId(target.getLibraryId());
                attempt.setDownloadTaskId(download.getId());
                attempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
                attempt.setPlannedEpisodes(joinPositions(planned));
                attempt.setScore(choice.decision().score());
                attemptRepository.save(attempt);
                target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
                target.setLastError(null);
                target.setNextCheckAt(now.plusMinutes(1));
                targetRepository.save(target);
                log.info("Auto-fill target {} ({}) started download task {} for episodes {}",
                        target.getId(), target.getAnimeTitle(), download.getId(), planned);
                return;
            } catch (Exception e) {
                log.warn("Auto-fill candidate start failed for target {}: {}", target.getId(), e.getMessage());
                skipped++;
            }
        }
        target.setStatus(AutoFillTarget.STATUS_WAITING);
        target.setLastError(skipped > 0 ? "暂无新的可用候选资源（已跳过 " + skipped + " 个）" : "暂无符合条件的候选资源");
        target.setNextCheckAt(now.plusMinutes(prefs.checkIntervalMinutes()));
        targetRepository.save(target);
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
        attempt.setErrorMessage(reason);
        attempt.setFinishedAt(LocalDateTime.now());
        attemptRepository.save(attempt);
        log.info("Auto-fill cancelled attempt {} (task {}) for target {}: {}",
                attempt.getId(), attempt.getDownloadTaskId(), attempt.getTargetId(), reason);
    }

    private void monitorAttempt(AutoFillTarget target, AutoFillAttempt attempt, AutoFillPreferences prefs) {
        LocalDateTime now = LocalDateTime.now();
        ResourceDownloadTask task = attempt.getDownloadTaskId() == null ? null
                : downloadTaskRepository.findById(attempt.getDownloadTaskId()).orElse(null);
        if (task == null) {
            failAttempt(target, attempt, "下载任务记录不存在", AutoFillAttempt.STATUS_FAILED);
            return;
        }
        ResourceDownloadTask.DownloadStatus status = task.getStatus();
        if (status == ResourceDownloadTask.DownloadStatus.PENDING
                || status == ResourceDownloadTask.DownloadStatus.RUNNING
                || status == ResourceDownloadTask.DownloadStatus.SEEDING
                || status == ResourceDownloadTask.DownloadStatus.MOVING
                || status == ResourceDownloadTask.DownloadStatus.SCANNING) {
            if (!AutoFillAttempt.STATUS_DOWNLOADING.equals(attempt.getStatus())) {
                attempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
                attemptRepository.save(attempt);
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
                target.setStatus(AutoFillTarget.STATUS_VERIFYING);
                target.setLastError("下载完成，等待元数据确认");
                target.setNextCheckAt(now.plusMinutes(1));
                attemptRepository.save(attempt);
                targetRepository.save(target);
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
                return;
            }
            long waited = java.time.Duration.between(attempt.getFinishedAt(), now).toMinutes();
            if (waited >= MATCH_GRACE_MINUTES) {
                failAttempt(target, attempt, "下载完成但入库匹配未确认目标集数，已停止等待", AutoFillAttempt.STATUS_FAILED);
            } else {
                attempt.setStatus(AutoFillAttempt.STATUS_WAITING_MATCH);
                attemptRepository.save(attempt);
                target.setStatus(AutoFillTarget.STATUS_VERIFYING);
                target.setLastError("下载完成，等待媒体库扫描与弹弹匹配确认");
                target.setNextCheckAt(now.plusMinutes(1));
                targetRepository.save(target);
            }
        }
    }

    private void failAttempt(AutoFillTarget target, AutoFillAttempt attempt, String message, String status) {
        LocalDateTime now = LocalDateTime.now();
        attempt.setStatus(status);
        attempt.setErrorMessage(message);
        attempt.setFinishedAt(now);
        attemptRepository.save(attempt);
        target.setStatus(AutoFillTarget.STATUS_ACTIVE);
        target.setLastError("候选资源失败，将更换候选: " + message);
        target.setLastCheckedAt(now);
        target.setNextCheckAt(now);
        targetRepository.save(target);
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
        Set<Integer> covered = new LinkedHashSet<>();
        if (target.getAnimeId() == null || resolved.context().episodes().isEmpty()) {
            return covered;
        }
        Map<String, Integer> byEpisodeId = new HashMap<>();
        for (AutoFillEpisode episode : resolved.context().episodes()) {
            if (episode.episodeId() != null) {
                byEpisodeId.put(episode.episodeId(), episode.position());
            }
        }
        List<MediaFile> files = mediaFileRepository.findByAnimeId(
                target.getAnimeId(), PageRequest.of(0, 1000, Sort.by(Sort.Direction.ASC, "id"))).getContent();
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

    private List<CandidateChoice> searchAndRank(AutoFillMetadataService.ResolvedTarget resolved, AutoFillPreferences prefs) {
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
                    String key = extractInfohash(item.getMagnet());
                    if (key == null) {
                        key = "title:" + (item.getTitle() == null ? "" : item.getTitle());
                    }
                    unique.putIfAbsent(key, item);
                }
                if (!Boolean.TRUE.equals(result.getHasMore())) {
                    break;
                }
                offset += result.getResources().size();
            }
        }
        List<CandidateChoice> choices = new ArrayList<>();
        for (ResourceSearchVO.ResourceItem item : unique.values()) {
            AutoFillMatchDecision decision = matcher.match(resolved.context(), item, prefs);
            if (decision.eligible()) {
                choices.add(new CandidateChoice(item, decision));
            }
        }
        choices.sort((a, b) -> {
            int c = Integer.compare(b.decision().score(), a.decision().score());
            if (c != 0) return c;
            c = Integer.compare(b.decision().plannedPositions().size(), a.decision().plannedPositions().size());
            if (c != 0) return c;
            c = Integer.compare(b.decision().resolution(), a.decision().resolution());
            if (c != 0) return c;
            String da = a.item().getPublishDate() == null ? "" : a.item().getPublishDate();
            String db = b.item().getPublishDate() == null ? "" : b.item().getPublishDate();
            return db.compareTo(da);
        });
        return choices;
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

    private String joinPositions(List<Integer> positions) {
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

    private record CandidateChoice(ResourceSearchVO.ResourceItem item, AutoFillMatchDecision decision) {
    }
}

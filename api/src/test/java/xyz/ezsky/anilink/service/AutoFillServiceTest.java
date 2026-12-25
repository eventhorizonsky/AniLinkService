package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import xyz.ezsky.anilink.model.entity.AnimeFollow;
import xyz.ezsky.anilink.model.entity.AutoFillAttempt;
import xyz.ezsky.anilink.model.entity.AutoFillCandidate;
import xyz.ezsky.anilink.model.entity.AutoFillTarget;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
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
import xyz.ezsky.anilink.schedule.ScheduledTaskRegistry;
import xyz.ezsky.anilink.service.autofill.AutoFillCandidateMatcher;
import xyz.ezsky.anilink.service.autofill.AutoFillEpisode;
import xyz.ezsky.anilink.service.autofill.AutoFillMetadataService;
import xyz.ezsky.anilink.service.autofill.AutoFillPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AutoFillServiceTest {

    @Test
    void eligibleFollowStartsDownloadForMatchingCandidate() {
        SiteConfigService siteConfigService = mock(SiteConfigService.class);
        AutoFillTargetRepository targetRepository = mock(AutoFillTargetRepository.class);
        AutoFillAttemptRepository attemptRepository = mock(AutoFillAttemptRepository.class);
        AutoFillCandidateRepository candidateRepository = mock(AutoFillCandidateRepository.class);
        AutoFillLogRepository logRepository = mock(AutoFillLogRepository.class);
        AnimeFollowRepository followRepository = mock(AnimeFollowRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        RoleInterfaceImpl roleInterface = mock(RoleInterfaceImpl.class);
        AutoFillMetadataService metadataService = mock(AutoFillMetadataService.class);
        ResourceSearchProxyService searchService = mock(ResourceSearchProxyService.class);
        when(searchService.getHealth(false)).thenReturn(ResourceSearchHealthVO.builder()
                .configured(true).available(true).message("ok").build());
        ResourceDownloadService downloadService = mock(ResourceDownloadService.class);
        ResourceDownloadTaskRepository downloadTaskRepository = mock(ResourceDownloadTaskRepository.class);
        MediaFileRepository mediaFileRepository = mock(MediaFileRepository.class);
        MediaLibraryRepository libraryRepository = mock(MediaLibraryRepository.class);
        ScheduledTaskRegistry registry = mock(ScheduledTaskRegistry.class);
        Executor directExecutor = Runnable::run;

        AutoFillCandidateMatcher matcher = new AutoFillCandidateMatcher();
        AutoFillPreferences prefs = new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of(), List.of(), false, 30);
        when(siteConfigService.getAutoFillPreferences()).thenReturn(prefs);

        MediaLibrary library = new MediaLibrary();
        library.setId(1L);
        when(libraryRepository.findById(1L)).thenReturn(Optional.of(library));
        when(libraryRepository.findAll()).thenReturn(List.of(library));

        AnimeFollow follow = new AnimeFollow();
        follow.setId(11L);
        follow.setUserId(22L);
        follow.setAnimeId(100L);
        follow.setAnimeTitle("测试番剧");
        follow.setStatus("watching");
        when(followRepository.findByStatusIn(anyList())).thenReturn(List.of(follow));

        User user = new User();
        user.setId(22L);
        user.setIsActive(true);
        when(userRepository.findById(22L)).thenReturn(Optional.of(user));
        when(roleInterface.getRoleList(22L, "login")).thenReturn(List.of("advanced-user"));

        AtomicReference<AutoFillTarget> savedTarget = new AtomicReference<>();
        when(targetRepository.findByFollowId(11L)).thenAnswer(inv -> Optional.ofNullable(savedTarget.get()));
        when(targetRepository.save(any(AutoFillTarget.class))).thenAnswer(inv -> {
            AutoFillTarget target = inv.getArgument(0);
            if (target.getId() == null) target.setId(1L);
            savedTarget.set(target);
            return target;
        });
        when(targetRepository.findAll()).thenAnswer(inv -> savedTarget.get() == null ? List.of() : List.of(savedTarget.get()));
        when(targetRepository.findByStatusIn(anyList())).thenAnswer(inv -> savedTarget.get() == null ? List.of() : List.of(savedTarget.get()));

        List<AutoFillEpisode> episodes = List.of(
                new AutoFillEpisode("e1", 1, 1, "第1话"),
                new AutoFillEpisode("e2", 2, 2, "第2话"));
        var context = matcher.buildContext(100L, "测试番剧", List.of("测试番剧"), null, 0, episodes, "tvseries", List.of());
        var resolved = new AutoFillMetadataService.ResolvedTarget(100L, "测试番剧", "tvseries",
                List.of("测试番剧"), context, List.of("测试番剧"));
        when(metadataService.resolve(100L, null, "测试番剧")).thenReturn(resolved);
        when(mediaFileRepository.findByAnimeId(any(Long.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        ResourceSearchVO.ResourceItem item = ResourceSearchVO.ResourceItem.builder()
                .title("[TestSub] 测试番剧 [01-02][1080p][简中内封]")
                .subgroupName("TestSub")
                .magnet("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
                .build();
        when(searchService.fetchResources(anyString(), any(), any(), any()))
                .thenReturn(ResourceSearchVO.ResourceListResult.builder().hasMore(false).resources(List.of(item)).build());
        when(downloadTaskRepository.existsByMagnet(anyString())).thenReturn(false);
        when(downloadService.startDownload(any())).thenReturn(ResourceSearchVO.DownloadTask.builder().id(55L).build());
        when(attemptRepository.findByTargetIdAndStatusIn(any(Long.class), anyList())).thenReturn(List.of());
        when(attemptRepository.findByTargetIdOrderByCreatedAtDesc(any(Long.class))).thenReturn(List.of());
        AtomicReference<AutoFillAttempt> savedAttempt = new AtomicReference<>();
        when(attemptRepository.save(any(AutoFillAttempt.class))).thenAnswer(inv -> {
            AutoFillAttempt attempt = inv.getArgument(0);
            if (attempt.getId() == null) attempt.setId(1L);
            savedAttempt.set(attempt);
            return attempt;
        });
        when(candidateRepository.findByTargetId(any(Long.class))).thenReturn(List.of());
        AtomicReference<List<AutoFillCandidate>> savedCandidates = new AtomicReference<>();
        when(candidateRepository.saveAll(any())).thenAnswer(inv -> {
            List<AutoFillCandidate> candidates = inv.getArgument(0);
            savedCandidates.set(candidates);
            return candidates;
        });

        AutoFillService service = new AutoFillService(siteConfigService, targetRepository, attemptRepository,
                candidateRepository, logRepository, followRepository, userRepository, roleInterface, metadataService, matcher, searchService,
                downloadService, downloadTaskRepository, mediaFileRepository, libraryRepository, registry, directExecutor);

        service.runScheduled();

        verify(downloadService).startDownload(any());
        assertThat(savedAttempt.get()).isNotNull();
        assertThat(savedAttempt.get().getDownloadTaskId()).isEqualTo(55L);
        assertThat(savedAttempt.get().getPlannedEpisodes()).isEqualTo("1,2");
        assertThat(savedTarget.get().getStatus()).isEqualTo(AutoFillTarget.STATUS_DOWNLOADING);
        assertThat(savedCandidates.get()).hasSize(1);
        assertThat(savedCandidates.get().get(0).getEligible()).isTrue();
        assertThat(savedCandidates.get().get(0).getPlannedEpisodes()).isEqualTo("1,2");
        verify(candidateRepository).saveAll(anyList());
    }

    @Test
    void manualSelectCancelsActiveAttemptAndStartsSelectedCandidate() {
        SiteConfigService siteConfigService = mock(SiteConfigService.class);
        AutoFillTargetRepository targetRepository = mock(AutoFillTargetRepository.class);
        AutoFillAttemptRepository attemptRepository = mock(AutoFillAttemptRepository.class);
        AutoFillCandidateRepository candidateRepository = mock(AutoFillCandidateRepository.class);
        AutoFillLogRepository logRepository = mock(AutoFillLogRepository.class);
        AnimeFollowRepository followRepository = mock(AnimeFollowRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        RoleInterfaceImpl roleInterface = mock(RoleInterfaceImpl.class);
        AutoFillMetadataService metadataService = mock(AutoFillMetadataService.class);
        ResourceSearchProxyService searchService = mock(ResourceSearchProxyService.class);
        when(searchService.getHealth(false)).thenReturn(ResourceSearchHealthVO.builder()
                .configured(true).available(true).message("ok").build());
        ResourceDownloadService downloadService = mock(ResourceDownloadService.class);
        ResourceDownloadTaskRepository downloadTaskRepository = mock(ResourceDownloadTaskRepository.class);
        MediaFileRepository mediaFileRepository = mock(MediaFileRepository.class);
        MediaLibraryRepository libraryRepository = mock(MediaLibraryRepository.class);
        ScheduledTaskRegistry registry = mock(ScheduledTaskRegistry.class);

        AutoFillCandidateMatcher matcher = new AutoFillCandidateMatcher();
        AutoFillPreferences prefs = new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of(), List.of(), false, 30);
        when(siteConfigService.getAutoFillPreferences()).thenReturn(prefs);

        AutoFillTarget target = new AutoFillTarget();
        target.setId(1L);
        target.setFollowId(11L);
        target.setUserId(22L);
        target.setAnimeId(100L);
        target.setAnimeTitle("测试番剧");
        target.setLibraryId(1L);
        target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
        target.setTotalEpisodes(2);
        target.setCoveredEpisodes(0);
        when(targetRepository.findById(1L)).thenReturn(Optional.of(target));
        when(targetRepository.save(any(AutoFillTarget.class))).thenAnswer(inv -> inv.getArgument(0));

        MediaLibrary library = new MediaLibrary();
        library.setId(1L);
        when(libraryRepository.findById(1L)).thenReturn(Optional.of(library));

        List<AutoFillEpisode> episodes = List.of(
                new AutoFillEpisode("e1", 1, 1, "第1话"),
                new AutoFillEpisode("e2", 2, 2, "第2话"));
        var context = matcher.buildContext(100L, "测试番剧", List.of("测试番剧"), null, 0, episodes, "tvseries", List.of());
        var resolved = new AutoFillMetadataService.ResolvedTarget(100L, "测试番剧", "tvseries",
                List.of("测试番剧"), context, List.of("测试番剧"));
        when(metadataService.resolve(100L, null, "测试番剧")).thenReturn(resolved);
        when(mediaFileRepository.findByAnimeId(any(Long.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        AutoFillCandidate candidate = new AutoFillCandidate();
        candidate.setId(9L);
        candidate.setTargetId(1L);
        candidate.setInfohash("fedcba9876543210fedcba9876543210fedcba98");
        candidate.setTitle("[NewSub] 测试番剧 [01-02][1080p][简中内封]");
        candidate.setSubgroupName("NewSub");
        candidate.setMagnet("magnet:?xt=urn:btih:fedcba9876543210fedcba9876543210fedcba98");
        candidate.setEligible(true);
        candidate.setActive(true);
        candidate.setMatchedEpisodes("1,2");
        candidate.setPlannedEpisodes("1,2");
        candidate.setScore(130);
        when(candidateRepository.findByIdAndTargetId(9L, 1L)).thenReturn(Optional.of(candidate));
        when(candidateRepository.findByTargetIdAndActiveTrueOrderByRankNoAscIdAsc(1L)).thenReturn(List.of(candidate));

        AutoFillAttempt oldAttempt = new AutoFillAttempt();
        oldAttempt.setId(5L);
        oldAttempt.setTargetId(1L);
        oldAttempt.setInfohash("0123456789abcdef0123456789abcdef01234567");
        oldAttempt.setTitle("旧候选");
        oldAttempt.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
        oldAttempt.setDownloadTaskId(50L);
        when(attemptRepository.findByTargetIdAndStatusIn(1L, List.of(
                AutoFillAttempt.STATUS_PENDING,
                AutoFillAttempt.STATUS_DOWNLOADING,
                AutoFillAttempt.STATUS_WAITING_MATCH))).thenReturn(List.of(oldAttempt));
        when(attemptRepository.findByTargetIdOrderByCreatedAtDesc(1L)).thenReturn(List.of());
        AtomicInteger nextAttemptId = new AtomicInteger(100);
        AtomicReference<AutoFillAttempt> newAttempt = new AtomicReference<>();
        when(attemptRepository.save(any(AutoFillAttempt.class))).thenAnswer(inv -> {
            AutoFillAttempt attempt = inv.getArgument(0);
            if (attempt.getId() == null) {
                attempt.setId((long) nextAttemptId.getAndIncrement());
                newAttempt.set(attempt);
            }
            return attempt;
        });
        when(downloadTaskRepository.findByMagnetAndStatusIn(anyString(), anyList())).thenReturn(List.of());
        when(downloadService.startDownload(any())).thenReturn(ResourceSearchVO.DownloadTask.builder().id(88L).build());
        when(candidateRepository.countByTargetIdAndActiveTrue(1L)).thenReturn(1L);
        when(candidateRepository.countByTargetIdAndActiveTrueAndEligibleTrue(1L)).thenReturn(1L);
        when(logRepository.findByTargetIdOrderByCreatedAtDescIdDesc(any(Long.class), any(Pageable.class)))
                .thenReturn(List.of());

        AutoFillService service = new AutoFillService(siteConfigService, targetRepository, attemptRepository,
                candidateRepository, logRepository, followRepository, userRepository, roleInterface, metadataService,
                matcher, searchService, downloadService, downloadTaskRepository, mediaFileRepository, libraryRepository,
                registry, Runnable::run);

        var detail = service.selectCandidate(1L, 9L);

        verify(downloadService).cancelTask(50L);
        verify(downloadService).startDownload(any());
        assertThat(oldAttempt.getStatus()).isEqualTo(AutoFillAttempt.STATUS_CANCELLED);
        assertThat(newAttempt.get()).isNotNull();
        assertThat(newAttempt.get().getDownloadTaskId()).isEqualTo(88L);
        assertThat(newAttempt.get().getPlannedEpisodes()).isEqualTo("1,2");
        assertThat(newAttempt.get().getStatus()).isEqualTo(AutoFillAttempt.STATUS_DOWNLOADING);
        assertThat(target.getStatus()).isEqualTo(AutoFillTarget.STATUS_DOWNLOADING);
        assertThat(detail.get("target")).isNotNull();
    }

    @Test
    void ignoreTargetCancelsActiveAttemptAndHidesPublicProgress() {
        SiteConfigService siteConfigService = mock(SiteConfigService.class);
        AutoFillTargetRepository targetRepository = mock(AutoFillTargetRepository.class);
        AutoFillAttemptRepository attemptRepository = mock(AutoFillAttemptRepository.class);
        AutoFillCandidateRepository candidateRepository = mock(AutoFillCandidateRepository.class);
        AutoFillLogRepository logRepository = mock(AutoFillLogRepository.class);
        AnimeFollowRepository followRepository = mock(AnimeFollowRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        RoleInterfaceImpl roleInterface = mock(RoleInterfaceImpl.class);
        AutoFillMetadataService metadataService = mock(AutoFillMetadataService.class);
        ResourceSearchProxyService searchService = mock(ResourceSearchProxyService.class);
        when(searchService.getHealth(false)).thenReturn(ResourceSearchHealthVO.builder()
                .configured(true).available(true).message("ok").build());
        ResourceDownloadService downloadService = mock(ResourceDownloadService.class);
        ResourceDownloadTaskRepository downloadTaskRepository = mock(ResourceDownloadTaskRepository.class);
        MediaFileRepository mediaFileRepository = mock(MediaFileRepository.class);
        MediaLibraryRepository libraryRepository = mock(MediaLibraryRepository.class);
        ScheduledTaskRegistry registry = mock(ScheduledTaskRegistry.class);

        AutoFillTarget target = new AutoFillTarget();
        target.setId(1L);
        target.setAnimeId(100L);
        target.setAnimeTitle("测试番剧");
        target.setStatus(AutoFillTarget.STATUS_DOWNLOADING);
        when(targetRepository.findById(1L)).thenReturn(Optional.of(target));
        when(targetRepository.save(any(AutoFillTarget.class))).thenAnswer(inv -> inv.getArgument(0));
        when(targetRepository.findByAnimeIdOrderByIdAsc(100L)).thenReturn(List.of(target));

        AutoFillAttempt active = new AutoFillAttempt();
        active.setId(5L);
        active.setTargetId(1L);
        active.setTitle("测试候选");
        active.setStatus(AutoFillAttempt.STATUS_DOWNLOADING);
        active.setDownloadTaskId(50L);
        when(attemptRepository.findByTargetIdAndStatusIn(1L, List.of(
                AutoFillAttempt.STATUS_PENDING,
                AutoFillAttempt.STATUS_DOWNLOADING,
                AutoFillAttempt.STATUS_WAITING_MATCH))).thenReturn(List.of(active));
        when(attemptRepository.findByTargetIdOrderByCreatedAtDesc(1L)).thenReturn(List.of());
        when(candidateRepository.findByTargetIdAndActiveTrueOrderByRankNoAscIdAsc(1L)).thenReturn(List.of());
        when(candidateRepository.countByTargetIdAndActiveTrue(1L)).thenReturn(0L);
        when(candidateRepository.countByTargetIdAndActiveTrueAndEligibleTrue(1L)).thenReturn(0L);
        when(logRepository.findByTargetIdOrderByCreatedAtDescIdDesc(any(Long.class), any(Pageable.class)))
                .thenReturn(List.of());

        AutoFillService service = new AutoFillService(siteConfigService, targetRepository, attemptRepository,
                candidateRepository, logRepository, followRepository, userRepository, roleInterface, metadataService,
                new AutoFillCandidateMatcher(), searchService, downloadService, downloadTaskRepository,
                mediaFileRepository, libraryRepository, registry, Runnable::run);

        service.setIgnored(1L, true);

        verify(downloadService).cancelTask(50L);
        assertThat(active.getStatus()).isEqualTo(AutoFillAttempt.STATUS_CANCELLED);
        assertThat(target.getStatus()).isEqualTo(AutoFillTarget.STATUS_IGNORED);
        assertThat(service.getAnimeDownloads(100L)).isEmpty();
    }

    @Test
    void syncMergesDuplicateAnimeTargetsAndKeepsEligibleFollowActive() {
        SiteConfigService siteConfigService = mock(SiteConfigService.class);
        AutoFillTargetRepository targetRepository = mock(AutoFillTargetRepository.class);
        AutoFillAttemptRepository attemptRepository = mock(AutoFillAttemptRepository.class);
        AutoFillCandidateRepository candidateRepository = mock(AutoFillCandidateRepository.class);
        AutoFillLogRepository logRepository = mock(AutoFillLogRepository.class);
        AnimeFollowRepository followRepository = mock(AnimeFollowRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        RoleInterfaceImpl roleInterface = mock(RoleInterfaceImpl.class);
        AutoFillMetadataService metadataService = mock(AutoFillMetadataService.class);
        ResourceSearchProxyService searchService = mock(ResourceSearchProxyService.class);
        when(searchService.getHealth(false)).thenReturn(ResourceSearchHealthVO.builder()
                .configured(true).available(true).message("ok").build());
        ResourceDownloadService downloadService = mock(ResourceDownloadService.class);
        ResourceDownloadTaskRepository downloadTaskRepository = mock(ResourceDownloadTaskRepository.class);
        MediaFileRepository mediaFileRepository = mock(MediaFileRepository.class);
        MediaLibraryRepository libraryRepository = mock(MediaLibraryRepository.class);
        ScheduledTaskRegistry registry = mock(ScheduledTaskRegistry.class);

        AutoFillPreferences prefs = new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of(), List.of(), false, 30);
        when(siteConfigService.getAutoFillPreferences()).thenReturn(prefs);
        MediaLibrary library = new MediaLibrary();
        library.setId(1L);
        when(libraryRepository.findById(1L)).thenReturn(Optional.of(library));

        AutoFillTarget survivor = new AutoFillTarget();
        survivor.setId(1L);
        survivor.setFollowId(11L);
        survivor.setUserId(22L);
        survivor.setAnimeId(100L);
        survivor.setAnimeTitle("测试番剧");
        survivor.setStatus(AutoFillTarget.STATUS_COMPLETED);
        AutoFillTarget duplicate = new AutoFillTarget();
        duplicate.setId(2L);
        duplicate.setFollowId(12L);
        duplicate.setUserId(23L);
        duplicate.setAnimeId(100L);
        duplicate.setAnimeTitle("测试番剧");
        duplicate.setStatus(AutoFillTarget.STATUS_PAUSED);
        List<AutoFillTarget> targets = new ArrayList<>(List.of(survivor, duplicate));
        when(targetRepository.findAll()).thenAnswer(inv -> new ArrayList<>(targets));
        when(targetRepository.save(any(AutoFillTarget.class))).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.doAnswer(inv -> {
            AutoFillTarget removed = inv.getArgument(0);
            targets.removeIf(item -> item.getId().equals(removed.getId()));
            return null;
        }).when(targetRepository).delete(any(AutoFillTarget.class));
        when(targetRepository.findByStatusIn(anyList())).thenReturn(List.of());
        when(attemptRepository.findByTargetIdAndStatusIn(any(Long.class), anyList())).thenReturn(List.of());
        when(attemptRepository.findByTargetIdOrderByCreatedAtDesc(any(Long.class))).thenReturn(List.of());
        when(candidateRepository.findByTargetId(any(Long.class))).thenReturn(List.of());
        when(logRepository.findByTargetId(any(Long.class))).thenReturn(List.of());

        AnimeFollow followA = new AnimeFollow();
        followA.setId(11L);
        followA.setUserId(22L);
        followA.setAnimeId(100L);
        followA.setAnimeTitle("测试番剧");
        followA.setStatus("watching");
        when(followRepository.findByStatusIn(anyList())).thenReturn(List.of(followA));
        User userA = new User();
        userA.setId(22L);
        userA.setIsActive(true);
        when(userRepository.findById(22L)).thenReturn(Optional.of(userA));
        when(roleInterface.getRoleList(22L, "login")).thenReturn(List.of("advanced-user"));

        AutoFillService service = new AutoFillService(siteConfigService, targetRepository, attemptRepository,
                candidateRepository, logRepository, followRepository, userRepository, roleInterface, metadataService,
                new AutoFillCandidateMatcher(), searchService, downloadService, downloadTaskRepository,
                mediaFileRepository, libraryRepository, registry, Runnable::run);

        service.runScheduled();

        assertThat(targets).hasSize(1);
        assertThat(targets.get(0).getId()).isEqualTo(1L);
        assertThat(targets.get(0).getStatus()).isEqualTo(AutoFillTarget.STATUS_COMPLETED);
    }
}

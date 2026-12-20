package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import xyz.ezsky.anilink.model.entity.AnimeFollow;
import xyz.ezsky.anilink.model.entity.AutoFillAttempt;
import xyz.ezsky.anilink.model.entity.AutoFillTarget;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.model.vo.ResourceSearchVO;
import xyz.ezsky.anilink.repository.AnimeFollowRepository;
import xyz.ezsky.anilink.repository.AutoFillAttemptRepository;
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

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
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
        AnimeFollowRepository followRepository = mock(AnimeFollowRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        RoleInterfaceImpl roleInterface = mock(RoleInterfaceImpl.class);
        AutoFillMetadataService metadataService = mock(AutoFillMetadataService.class);
        ResourceSearchProxyService searchService = mock(ResourceSearchProxyService.class);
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

        AutoFillService service = new AutoFillService(siteConfigService, targetRepository, attemptRepository,
                followRepository, userRepository, roleInterface, metadataService, matcher, searchService,
                downloadService, downloadTaskRepository, mediaFileRepository, libraryRepository, registry, directExecutor);

        service.runScheduled();

        verify(downloadService).startDownload(any());
        assertThat(savedAttempt.get()).isNotNull();
        assertThat(savedAttempt.get().getDownloadTaskId()).isEqualTo(55L);
        assertThat(savedAttempt.get().getPlannedEpisodes()).isEqualTo("1,2");
        assertThat(savedTarget.get().getStatus()).isEqualTo(AutoFillTarget.STATUS_DOWNLOADING);
    }
}

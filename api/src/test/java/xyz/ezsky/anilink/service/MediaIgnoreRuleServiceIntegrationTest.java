package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import xyz.ezsky.anilink.model.dto.MediaIgnoreRuleRequest;
import xyz.ezsky.anilink.model.entity.MatchStatus;
import xyz.ezsky.anilink.model.entity.MediaFile;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
import xyz.ezsky.anilink.model.dto.MediaFileDTO;
import xyz.ezsky.anilink.model.vo.BatchActionResultVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRuleVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRulePreviewVO;
import xyz.ezsky.anilink.model.vo.PageVO;
import xyz.ezsky.anilink.repository.MediaFileRepository;
import xyz.ezsky.anilink.repository.MediaIgnoreRuleRepository;
import xyz.ezsky.anilink.repository.MediaLibraryRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class MediaIgnoreRuleServiceIntegrationTest {

    @Autowired
    private MediaIgnoreRuleService ignoreRuleService;

    @Autowired
    private MediaIgnoreRuleRepository ruleRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaLibraryRepository mediaLibraryRepository;

    @Autowired
    private MediaFileService mediaFileService;

    @TempDir
    Path libraryRoot;

    private MediaLibrary createLibrary() {
        MediaLibrary library = new MediaLibrary();
        library.setName("IT-" + System.nanoTime());
        library.setPath(libraryRoot.toString());
        library.setStatus(MediaLibrary.Status.OK);
        return mediaLibraryRepository.save(library);
    }

    private MediaFile createFile(MediaLibrary library, String relativePath, MatchStatus status) throws IOException {
        Path path = libraryRoot.resolve(relativePath);
        Files.createDirectories(path.getParent());
        Files.createFile(path);
        MediaFile file = new MediaFile();
        file.setLibrary(library);
        file.setFilePath(path.toAbsolutePath().normalize().toString());
        file.setFileName(path.getFileName().toString());
        file.setLastModified(1L);
        file.setSize(1L);
        file.setMetadataFetched(true);
        file.setMatchStatus(status);
        if (status == MatchStatus.MATCHED) {
            file.setEpisodeId("1001");
            file.setAnimeId(42L);
            file.setAnimeTitle("测试番剧");
            file.setEpisodeTitle("第1话");
        }
        return mediaFileRepository.save(file);
    }

    @Test
    void ignoreFileCreatesPersistentRuleAndUnignoreRestoresUnmatched() throws IOException {
        MediaLibrary library = createLibrary();
        MediaFile file = createFile(library, "Show/SPs/NCOP01.mkv", MatchStatus.MATCHED);

        ignoreRuleService.ignoreFile(file.getId());

        MediaFile ignored = mediaFileRepository.findById(file.getId()).orElseThrow();
        assertThat(ignored.getMatchStatus()).isEqualTo(MatchStatus.IGNORED);
        assertThat(ignored.getEpisodeId()).isNull();
        assertThat(ignored.getAnimeId()).isNull();
        assertThat(ignored.getAnimeTitle()).isNull();
        assertThat(ignored.getEpisodeTitle()).isNull();

        List<MediaIgnoreRule> rules = ruleRepository.findEnabledForLibrary(library.getId());
        assertThat(rules).hasSize(1);
        assertThat(rules.get(0).getRuleType()).isEqualTo(MediaIgnoreRule.RuleType.FILE);
        assertThat(rules.get(0).getEffect()).isEqualTo(MediaIgnoreRule.RuleEffect.IGNORE);
        assertThat(rules.get(0).getPattern()).isEqualTo("Show/SPs/NCOP01.mkv");

        ignoreRuleService.unignoreFile(file.getId());

        MediaFile restored = mediaFileRepository.findById(file.getId()).orElseThrow();
        assertThat(restored.getMatchStatus()).isEqualTo(MatchStatus.UNMATCHED);
        assertThat(ruleRepository.findEnabledForLibrary(library.getId())).isEmpty();
    }

    @Test
    void directoryRuleIgnoresSubtreeAndPerFileIncludeExceptionOverridesIt() throws IOException {
        MediaLibrary library = createLibrary();
        MediaFile keep = createFile(library, "Show/SPs/keep.mkv", MatchStatus.MATCHED);
        MediaFile drop = createFile(library, "Show/SPs/drop.mkv", MatchStatus.UNMATCHED);

        MediaIgnoreRuleRequest request = new MediaIgnoreRuleRequest();
        request.setLibraryId(library.getId());
        request.setRuleType(MediaIgnoreRule.RuleType.DIRECTORY);
        request.setEffect(MediaIgnoreRule.RuleEffect.IGNORE);
        request.setPattern("Show/SPs");
        MediaIgnoreRuleVO directoryRule = ignoreRuleService.createRule(request);

        assertThat(mediaFileRepository.findById(keep.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.IGNORED);
        assertThat(mediaFileRepository.findById(drop.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.IGNORED);

        ignoreRuleService.unignoreFile(keep.getId());

        assertThat(mediaFileRepository.findById(keep.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.UNMATCHED);
        assertThat(mediaFileRepository.findById(drop.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.IGNORED);
        List<MediaIgnoreRule> rules = ruleRepository.findEnabledForLibrary(library.getId());
        assertThat(rules).extracting(MediaIgnoreRule::getPattern).containsExactlyInAnyOrder("Show/SPs", "Show/SPs/keep.mkv");
        assertThat(rules).anySatisfy(rule -> {
            if ("Show/SPs/keep.mkv".equals(rule.getPattern())) {
                assertThat(rule.getRuleType()).isEqualTo(MediaIgnoreRule.RuleType.FILE);
                assertThat(rule.getEffect()).isEqualTo(MediaIgnoreRule.RuleEffect.INCLUDE);
            }
        });

        ignoreRuleService.deleteRule(directoryRule.getId());

        assertThat(mediaFileRepository.findById(keep.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.UNMATCHED);
        assertThat(mediaFileRepository.findById(drop.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.UNMATCHED);
    }

    @Test
    void conditionalResultUpdateNeverOverwritesManualUnmatched() throws IOException {
        MediaLibrary library = createLibrary();
        MediaFile file = createFile(library, "Show/01.mkv", MatchStatus.UNMATCHED);

        int applied = mediaFileRepository.applyMatchedResultIfStatus(
                file.getId(), MatchStatus.UNMATCHED, MatchStatus.MATCHED,
                "2001", 77L, "番剧", "第1话");
        assertThat(applied).isEqualTo(1);
        MediaFile matched = mediaFileRepository.findById(file.getId()).orElseThrow();
        assertThat(matched.getMatchStatus()).isEqualTo(MatchStatus.MATCHED);
        assertThat(matched.getEpisodeId()).isEqualTo("2001");

        matched.setMatchStatus(MatchStatus.MANUALLY_UNMATCHED);
        matched.setEpisodeId(null);
        matched.setAnimeId(null);
        matched.setAnimeTitle(null);
        matched.setEpisodeTitle(null);
        mediaFileRepository.saveAndFlush(matched);

        int lateMatch = mediaFileRepository.applyMatchedResultIfStatus(
                file.getId(), MatchStatus.UNMATCHED, MatchStatus.MATCHED,
                "3001", 88L, "另一番剧", "SP");
        int lateNoMatch = mediaFileRepository.applyMatchStatusIfStatus(
                file.getId(), MatchStatus.UNMATCHED, MatchStatus.NO_MATCH_FOUND);
        assertThat(lateMatch).isZero();
        assertThat(lateNoMatch).isZero();

        MediaFile stillManual = mediaFileRepository.findById(file.getId()).orElseThrow();
        assertThat(stillManual.getMatchStatus()).isEqualTo(MatchStatus.MANUALLY_UNMATCHED);
        assertThat(stillManual.getEpisodeId()).isNull();
        assertThat(stillManual.getAnimeId()).isNull();
    }

    @Test
    void manualUnmatchBatchAndListingFiltersWorkTogether() throws IOException {
        MediaLibrary library = createLibrary();
        MediaFile matchedA = createFile(library, "Show/01.mkv", MatchStatus.MATCHED);
        MediaFile matchedB = createFile(library, "Show/02.mkv", MatchStatus.MATCHED);
        MediaFile ignored = createFile(library, "Show/SPs/NCOP.mkv", MatchStatus.UNMATCHED);
        ignoreRuleService.ignoreFile(ignored.getId());

        MediaFileDTO manual = mediaFileService.unmatchMediaFile(matchedA.getId());
        assertThat(manual.getMatchStatus()).isEqualTo(MatchStatus.MANUALLY_UNMATCHED);
        assertThat(manual.getEpisodeId()).isNull();
        assertThat(manual.getAnimeId()).isNull();
        // 幂等：再次调用保持手动未匹配且不报错
        assertThat(mediaFileService.unmatchMediaFile(matchedA.getId()).getMatchStatus())
                .isEqualTo(MatchStatus.MANUALLY_UNMATCHED);

        BatchActionResultVO batch = mediaFileService.batchUnmatch(
                List.of(matchedB.getId(), ignored.getId(), 999999999L));
        assertThat(batch.getAffected()).isEqualTo(1);
        assertThat(batch.getSkippedIds()).contains(ignored.getId());
        assertThat(batch.getErrors()).hasSize(1);

        MediaFile manualB = mediaFileRepository.findById(matchedB.getId()).orElseThrow();
        assertThat(manualB.getMatchStatus()).isEqualTo(MatchStatus.MANUALLY_UNMATCHED);
        assertThat(manualB.getEpisodeId()).isNull();
        assertThat(mediaFileRepository.findById(ignored.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.IGNORED);

        PageVO<MediaFileDTO> defaultList = mediaFileService.getMediaFiles(
                library.getId(), 0, 50, null, null, null);
        assertThat(defaultList.getTotalElements()).isEqualTo(2);
        assertThat(defaultList.getContent()).extracting(MediaFileDTO::getId).doesNotContain(ignored.getId());

        PageVO<MediaFileDTO> ignoredList = mediaFileService.getMediaFiles(
                library.getId(), 0, 50, null, null, MatchStatus.IGNORED);
        assertThat(ignoredList.getTotalElements()).isEqualTo(1);
        assertThat(ignoredList.getContent().get(0).getId()).isEqualTo(ignored.getId());

        PageVO<MediaFileDTO> manualList = mediaFileService.getMediaFiles(
                library.getId(), 0, 50, null, null, MatchStatus.MANUALLY_UNMATCHED);
        assertThat(manualList.getTotalElements()).isEqualTo(2);
    }

    @Test
    void defaultRulesAreSeededButDisabled() {
        List<MediaIgnoreRule> defaults = ruleRepository.findAllByOrderByIdAsc().stream()
                .filter(rule -> rule.getId() != null && rule.getId() >= 2900001L && rule.getId() <= 2900009L)
                .toList();
        assertThat(defaults).hasSize(9);
        assertThat(defaults).allSatisfy(rule -> {
            assertThat(rule.getEnabled()).isFalse();
            assertThat(rule.getLibraryId()).isNull();
            assertThat(rule.getRuleType()).isEqualTo(MediaIgnoreRule.RuleType.GLOB);
            assertThat(rule.getEffect()).isEqualTo(MediaIgnoreRule.RuleEffect.IGNORE);
        });
        assertThat(defaults).extracting(MediaIgnoreRule::getPattern)
                .contains("*NCOP*", "*NCED*", "*PV*", "*CM*", "*Menu*", "*特典*", "**/SPs/**");
    }

    @Test
    void previewExistingPatternReportsMatchesAndSamplePathsWithoutChangingState() throws IOException {
        MediaLibrary library = createLibrary();
        MediaFile nc = createFile(library, "Show/NCOP01.mkv", MatchStatus.MATCHED);
        MediaFile episode = createFile(library, "Show/01.mkv", MatchStatus.MATCHED);

        MediaIgnoreRuleRequest request = new MediaIgnoreRuleRequest();
        request.setRuleType(MediaIgnoreRule.RuleType.GLOB);
        request.setEffect(MediaIgnoreRule.RuleEffect.IGNORE);
        request.setPattern("*NCOP*");
        MediaIgnoreRulePreviewVO preview = ignoreRuleService.previewRule(request);

        assertThat(preview.getMatchedCount()).isEqualTo(1);
        assertThat(preview.getSamplePaths()).hasSize(1);
        assertThat(preview.getSamplePaths().get(0)).contains("Show/NCOP01.mkv");
        // 预览不写库，文件状态保持不变
        assertThat(mediaFileRepository.findById(nc.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.MATCHED);
        assertThat(mediaFileRepository.findById(episode.getId()).orElseThrow().getMatchStatus())
                .isEqualTo(MatchStatus.MATCHED);
    }
}

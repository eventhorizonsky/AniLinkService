package xyz.ezsky.anilink.service;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import xyz.ezsky.anilink.model.dto.MediaIgnoreRuleRequest;
import xyz.ezsky.anilink.model.entity.MatchStatus;
import xyz.ezsky.anilink.model.entity.MediaFile;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;
import xyz.ezsky.anilink.model.entity.MediaLibrary;
import xyz.ezsky.anilink.model.vo.BatchActionResultVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRulePreviewVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRuleVO;
import xyz.ezsky.anilink.repository.MediaFileRepository;
import xyz.ezsky.anilink.repository.MediaIgnoreRuleRepository;
import xyz.ezsky.anilink.repository.MediaLibraryRepository;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 忽略规则的持久化与生效逻辑。
 *
 * <p>规则是唯一事实来源，{@link MatchStatus#IGNORED} 是规则对已有媒体文件的计算结果：
 * 命中规则的文件记录仍然保留（只改状态、清空匹配绑定），因此“已忽略”筛选、
 * 单文件取消忽略和规则删除后的自动恢复都可以直接工作。</p>
 */
@Log4j2
@Service
public class MediaIgnoreRuleService {

    private static final String REMARK_FILE = "视频资源管理忽略文件";
    private static final String REMARK_DIRECTORY = "视频资源管理忽略目录";
    private static final String REMARK_INCLUDE = "取消忽略例外";

    @Autowired
    private MediaIgnoreRuleRepository ruleRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaLibraryRepository mediaLibraryRepository;

    @Autowired
    private MediaMatchQueueManager mediaMatchQueueManager;

    @Autowired
    private MediaMetadataQueueManager metadataQueueManager;

    // ==================== 求值 ====================

    public MediaIgnoreMatcher matcherForLibrary(Long libraryId) {
        return new MediaIgnoreMatcher(ruleRepository.findEnabledForLibrary(libraryId));
    }

    /**
     * 清理媒体库被删除后的专属规则（全局规则保留）。
     */
    public void deleteRulesForLibrary(Long libraryId) {
        if (libraryId == null) {
            return;
        }
        ruleRepository.deleteByLibraryId(libraryId);
    }

    // ==================== 规则 CRUD ====================

    public List<MediaIgnoreRuleVO> listRules(Long libraryId) {
        List<MediaIgnoreRule> rules = libraryId == null
                ? ruleRepository.findAllByOrderByIdAsc()
                : ruleRepository.findByLibraryIdIsNullOrLibraryIdOrderByIdAsc(libraryId);
        Map<Long, String> libraryNames = mediaLibraryRepository.findAll().stream()
                .collect(Collectors.toMap(MediaLibrary::getId, MediaLibrary::getName));
        return rules.stream().map(rule -> toVO(rule, libraryNames)).collect(Collectors.toList());
    }

    public MediaIgnoreRuleVO createRule(MediaIgnoreRuleRequest request) {
        if (request == null || request.getRuleType() == null) {
            throw new IllegalArgumentException("规则类型不能为空");
        }
        MediaIgnoreRule.RuleType type = request.getRuleType();
        MediaIgnoreRule.RuleEffect effect = request.getEffect() == null
                ? MediaIgnoreRule.RuleEffect.IGNORE : request.getEffect();
        String pattern = validateAndNormalizePattern(type, request.getPattern());
        Long libraryId = request.getLibraryId();
        if (type != MediaIgnoreRule.RuleType.GLOB && libraryId == null) {
            throw new IllegalArgumentException("文件/目录规则必须指定媒体库");
        }
        if (libraryId != null && !mediaLibraryRepository.existsById(libraryId)) {
            throw new IllegalArgumentException("媒体库不存在: " + libraryId);
        }

        MediaIgnoreRule rule = findExact(libraryId, type, effect, pattern).orElse(null);
        if (rule == null) {
            rule = new MediaIgnoreRule();
            rule.setLibraryId(libraryId);
            rule.setRuleType(type);
            rule.setEffect(effect);
            rule.setPattern(pattern);
            rule.setEnabled(true);
            rule.setRemark(trimToNull(request.getRemark()));
            rule = ruleRepository.save(rule);
            log.info("Created media ignore rule: id={}, libraryId={}, type={}, effect={}, pattern={}",
                    rule.getId(), libraryId, type, effect, pattern);
        } else {
            boolean changed = false;
            if (!Boolean.TRUE.equals(rule.getEnabled())) {
                rule.setEnabled(true);
                changed = true;
            }
            String remark = trimToNull(request.getRemark());
            if (remark != null) {
                rule.setRemark(remark);
                changed = true;
            }
            if (changed) {
                rule = ruleRepository.save(rule);
            }
            log.info("Media ignore rule already exists, reused: id={}, pattern={}", rule.getId(), pattern);
        }

        recomputeForScope(rule.getLibraryId());
        return toVO(rule, libraryNameMap());
    }

    public MediaIgnoreRuleVO updateRule(Long ruleId, MediaIgnoreRuleRequest request) {
        MediaIgnoreRule rule = requireRule(ruleId);
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (request.getEnabled() != null) {
            rule.setEnabled(request.getEnabled());
        }
        if (request.getPattern() != null) {
            String pattern = validateAndNormalizePattern(rule.getRuleType(), request.getPattern());
            if (!pattern.equals(rule.getPattern())) {
                Optional<MediaIgnoreRule> duplicate = findExact(
                        rule.getLibraryId(), rule.getRuleType(), rule.getEffect(), pattern);
                if (duplicate.isPresent() && !duplicate.get().getId().equals(rule.getId())) {
                    throw new IllegalArgumentException("已存在相同的忽略规则");
                }
                rule.setPattern(pattern);
            }
        }
        if (request.getRemark() != null) {
            rule.setRemark(trimToNull(request.getRemark()));
        }
        rule = ruleRepository.save(rule);
        recomputeForScope(rule.getLibraryId());
        return toVO(rule, libraryNameMap());
    }

    public void deleteRule(Long ruleId) {
        MediaIgnoreRule rule = requireRule(ruleId);
        Long scopeLibraryId = rule.getLibraryId();
        ruleRepository.delete(rule);
        log.info("Deleted media ignore rule: id={}, pattern={}", rule.getId(), rule.getPattern());
        recomputeForScope(scopeLibraryId);
    }

    public MediaIgnoreRulePreviewVO previewRule(MediaIgnoreRuleRequest request) {
        if (request == null || request.getRuleType() == null) {
            throw new IllegalArgumentException("规则类型不能为空");
        }
        Long libraryId = request.getLibraryId();
        if (request.getRuleType() != MediaIgnoreRule.RuleType.GLOB && libraryId == null) {
            throw new IllegalArgumentException("文件/目录规则必须指定媒体库");
        }
        String pattern = validateAndNormalizePattern(request.getRuleType(), request.getPattern());

        MediaIgnoreRule temp = new MediaIgnoreRule();
        temp.setRuleType(request.getRuleType());
        temp.setEffect(MediaIgnoreRule.RuleEffect.IGNORE);
        temp.setPattern(pattern);
        temp.setEnabled(true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(temp));

        List<MediaLibrary> libraries = libraryId == null
                ? mediaLibraryRepository.findAll()
                : mediaLibraryRepository.findById(libraryId).map(List::of).orElseThrow(
                        () -> new IllegalArgumentException("媒体库不存在: " + libraryId));

        long matched = 0;
        List<String> samples = new ArrayList<>();
        for (MediaLibrary library : libraries) {
            Path root = Paths.get(library.getPath()).toAbsolutePath().normalize();
            for (MediaFile file : mediaFileRepository.findByLibraryId(library.getId())) {
                try {
                    Path filePath = Paths.get(file.getFilePath()).toAbsolutePath().normalize();
                    if (!matcher.isIgnored(root, filePath)) {
                        continue;
                    }
                    matched++;
                    if (samples.size() < 20) {
                        String rel = filePath.startsWith(root)
                                ? root.relativize(filePath).toString().replace('\\', '/')
                                : file.getFileName();
                        samples.add(libraryId == null ? library.getName() + "：" + rel : rel);
                    }
                } catch (RuntimeException ignored) {
                    // 单条坏路径不影响预览
                }
            }
        }
        return MediaIgnoreRulePreviewVO.builder()
                .matchedCount(matched)
                .samplePaths(samples)
                .build();
    }

    // ==================== 单文件 / 批量操作 ====================

    public void ignoreFile(Long fileId) {
        MediaFile file = requireFile(fileId);
        if (file.getMatchStatus() == MatchStatus.IGNORED) {
            return;
        }
        MediaLibrary library = requireLibrary(file);
        String rel = computeRelativePath(file, library);
        ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.INCLUDE, rel);
        ensureRule(library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.IGNORE, rel, REMARK_FILE);
        recomputeLibrary(library);
    }

    /**
     * 忽略文件所在目录（目录规则覆盖整个子树）。
     */
    public void ignoreParentDirectory(Long fileId) {
        MediaFile file = requireFile(fileId);
        if (file.getMatchStatus() == MatchStatus.IGNORED) {
            return;
        }
        MediaLibrary library = requireLibrary(file);
        String rel = computeRelativePath(file, library);
        int slash = rel.lastIndexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("文件位于媒体库根目录，无法忽略所在目录");
        }
        String directory = rel.substring(0, slash);
        ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.INCLUDE, rel);
        ensureRule(library.getId(), MediaIgnoreRule.RuleType.DIRECTORY, MediaIgnoreRule.RuleEffect.IGNORE, directory, REMARK_DIRECTORY);
        recomputeLibrary(library);
    }

    public void unignoreFile(Long fileId) {
        MediaFile file = requireFile(fileId);
        if (file.getMatchStatus() != MatchStatus.IGNORED) {
            return;
        }
        MediaLibrary library = requireLibrary(file);
        String rel = computeRelativePath(file, library);
        ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.IGNORE, rel);

        MediaIgnoreMatcher matcher = matcherForLibrary(library.getId());
        if (matcher.isIgnored(Paths.get(library.getPath()), Paths.get(file.getFilePath()))) {
            ensureRule(library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.INCLUDE, rel, REMARK_INCLUDE);
        }
        recomputeLibrary(library);
    }

    public BatchActionResultVO batchIgnore(List<Long> ids) {
        List<Long> skipped = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<MediaFile> files = resolveFiles(ids, skipped, errors);
        Map<Long, MediaLibrary> affectedLibraries = new HashMap<>();
        int affected = 0;

        for (MediaFile file : files) {
            if (file.getMatchStatus() == MatchStatus.IGNORED) {
                skipped.add(file.getId());
                continue;
            }
            try {
                MediaLibrary library = requireLibrary(file);
                String rel = computeRelativePath(file, library);
                ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                        library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.INCLUDE, rel);
                ensureRule(library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.IGNORE, rel, REMARK_FILE);
                affectedLibraries.put(library.getId(), library);
                affected++;
            } catch (Exception e) {
                errors.add("文件 " + file.getId() + " 忽略失败: " + e.getMessage());
            }
        }

        affectedLibraries.values().forEach(this::recomputeLibrary);
        return BatchActionResultVO.builder()
                .affected(affected)
                .skippedIds(skipped)
                .errors(errors)
                .build();
    }

    public BatchActionResultVO batchUnignore(List<Long> ids) {
        List<Long> skipped = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<MediaFile> files = resolveFiles(ids, skipped, errors);
        Map<Long, MediaLibrary> affectedLibraries = new HashMap<>();
        List<MediaFile> eligible = new ArrayList<>();

        for (MediaFile file : files) {
            if (file.getMatchStatus() != MatchStatus.IGNORED) {
                skipped.add(file.getId());
                continue;
            }
            try {
                MediaLibrary library = requireLibrary(file);
                String rel = computeRelativePath(file, library);
                ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                        library.getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.IGNORE, rel);
                affectedLibraries.put(library.getId(), library);
                eligible.add(file);
            } catch (Exception e) {
                errors.add("文件 " + file.getId() + " 取消忽略失败: " + e.getMessage());
            }
        }

        int affected = 0;
        for (Map.Entry<Long, MediaLibrary> entry : affectedLibraries.entrySet()) {
            MediaLibrary library = entry.getValue();
            MediaIgnoreMatcher matcher = matcherForLibrary(library.getId());
            Path root = Paths.get(library.getPath());
            for (MediaFile file : eligible) {
                if (!library.getId().equals(file.getLibrary().getId())) {
                    continue;
                }
                try {
                    String rel = computeRelativePath(file, library);
                    if (matcher.isIgnored(root, Paths.get(file.getFilePath()))) {
                        ensureRule(library.getId(), MediaIgnoreRule.RuleType.FILE,
                                MediaIgnoreRule.RuleEffect.INCLUDE, rel, REMARK_INCLUDE);
                    }
                    affected++;
                } catch (Exception e) {
                    errors.add("文件 " + file.getId() + " 取消忽略失败: " + e.getMessage());
                }
            }
            recomputeLibrary(library);
        }

        return BatchActionResultVO.builder()
                .affected(affected)
                .skippedIds(skipped)
                .errors(errors)
                .build();
    }

    /**
     * 物理文件被管理员删除后，清理对应的精确 FILE 规则，避免规则列表残留死路径。
     */
    public void removeFileRulesForDeletedPhysicalFile(MediaFile file) {
        if (file == null || file.getLibrary() == null) {
            return;
        }
        try {
            String rel = computeRelativePath(file, file.getLibrary());
            ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                    file.getLibrary().getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.IGNORE, rel);
            ruleRepository.deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
                    file.getLibrary().getId(), MediaIgnoreRule.RuleType.FILE, MediaIgnoreRule.RuleEffect.INCLUDE, rel);
        } catch (Exception e) {
            log.debug("Skip cleaning FILE rules for {}: {}", file.getFilePath(), e.getMessage());
        }
    }

    // ==================== 重算 ====================

    private void recomputeForScope(Long scopeLibraryId) {
        if (scopeLibraryId == null) {
            mediaLibraryRepository.findAll().forEach(this::recomputeLibrary);
        } else {
            mediaLibraryRepository.findById(scopeLibraryId).ifPresent(this::recomputeLibrary);
        }
    }

    private void recomputeLibrary(MediaLibrary library) {
        if (library == null || library.getId() == null || library.getPath() == null) {
            return;
        }
        Path root = Paths.get(library.getPath()).toAbsolutePath().normalize();
        MediaIgnoreMatcher matcher = matcherForLibrary(library.getId());
        List<MediaFile> files = mediaFileRepository.findByLibraryId(library.getId());
        List<MediaFile> changed = new ArrayList<>();
        List<Long> toEnqueue = new ArrayList<>();
        boolean metadataNeeded = false;
        int ignoredCount = 0;

        for (MediaFile file : files) {
            boolean ignored;
            try {
                ignored = matcher.isIgnored(root, Paths.get(file.getFilePath()));
            } catch (RuntimeException e) {
                log.warn("Failed to evaluate ignore rules for file {}: {}", file.getFilePath(), e.getMessage());
                continue;
            }
            if (ignored) {
                ignoredCount++;
                if (file.getMatchStatus() != MatchStatus.IGNORED) {
                    file.setMatchStatus(MatchStatus.IGNORED);
                    clearMatchBinding(file);
                    changed.add(file);
                }
            } else if (file.getMatchStatus() == MatchStatus.IGNORED) {
                file.setMatchStatus(MatchStatus.UNMATCHED);
                clearMatchBinding(file);
                changed.add(file);
                toEnqueue.add(file.getId());
                if (!Boolean.TRUE.equals(file.getMetadataFetched())) {
                    metadataNeeded = true;
                }
            }
        }

        if (!changed.isEmpty()) {
            mediaFileRepository.saveAll(changed);
            log.info("Recomputed ignore rules for library [{}]: {} files changed, {} ignored in total",
                    library.getName(), changed.size(), ignoredCount);
        }
        for (Long fileId : toEnqueue) {
            mediaMatchQueueManager.addToQueue(fileId);
        }
        if (metadataNeeded) {
            metadataQueueManager.triggerProcessing();
        }
    }

    private void clearMatchBinding(MediaFile file) {
        file.setEpisodeId(null);
        file.setAnimeId(null);
        file.setAnimeTitle(null);
        file.setEpisodeTitle(null);
    }

    // ==================== 工具 ====================

    private MediaIgnoreRule ensureRule(Long libraryId, MediaIgnoreRule.RuleType type,
                                       MediaIgnoreRule.RuleEffect effect, String pattern, String remark) {
        MediaIgnoreRule rule = findExact(libraryId, type, effect, pattern).orElse(null);
        if (rule == null) {
            rule = new MediaIgnoreRule();
            rule.setLibraryId(libraryId);
            rule.setRuleType(type);
            rule.setEffect(effect);
            rule.setPattern(pattern);
            rule.setEnabled(true);
            rule.setRemark(remark);
            return ruleRepository.save(rule);
        }
        if (!Boolean.TRUE.equals(rule.getEnabled())) {
            rule.setEnabled(true);
            return ruleRepository.save(rule);
        }
        return rule;
    }

    private Optional<MediaIgnoreRule> findExact(Long libraryId, MediaIgnoreRule.RuleType type,
                                                MediaIgnoreRule.RuleEffect effect, String pattern) {
        if (libraryId == null) {
            return ruleRepository.findByLibraryIdIsNullAndRuleTypeAndEffectAndPattern(type, effect, pattern);
        }
        return ruleRepository.findByLibraryIdAndRuleTypeAndEffectAndPattern(libraryId, type, effect, pattern);
    }

    private String validateAndNormalizePattern(MediaIgnoreRule.RuleType type, String rawPattern) {
        if (rawPattern == null || rawPattern.trim().isEmpty()) {
            throw new IllegalArgumentException("忽略模式不能为空");
        }
        String trimmed = rawPattern.trim();
        if (trimmed.length() > 1024) {
            throw new IllegalArgumentException("忽略模式过长（最多 1024 个字符）");
        }
        if (type == MediaIgnoreRule.RuleType.FILE || type == MediaIgnoreRule.RuleType.DIRECTORY) {
            String unified = trimmed.replace('\\', '/');
            if (unified.startsWith("/") || unified.matches("^[A-Za-z]:.*")) {
                throw new IllegalArgumentException("文件/目录规则请使用媒体库内相对路径");
            }
        }
        String normalized = MediaIgnoreMatcher.normalizePath(trimmed);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("忽略模式不能为空");
        }
        if (Arrays.asList(normalized.split("/")).contains("..")) {
            throw new IllegalArgumentException("忽略模式不能包含上级目录片段 ..");
        }
        return normalized;
    }

    private String computeRelativePath(MediaFile file, MediaLibrary library) {
        Path root = Paths.get(library.getPath()).toAbsolutePath().normalize();
        Path abs = Paths.get(file.getFilePath()).toAbsolutePath().normalize();
        if (!abs.startsWith(root)) {
            throw new IllegalArgumentException("文件不在媒体库目录内: " + file.getFilePath());
        }
        String rel = root.relativize(abs).toString().replace('\\', '/');
        if (rel.isEmpty()) {
            throw new IllegalArgumentException("无法对媒体库根目录本身应用忽略规则");
        }
        return rel;
    }

    private MediaFile requireFile(Long fileId) {
        return mediaFileRepository.findById(fileId)
                .orElseThrow(() -> new IllegalArgumentException("媒体文件不存在: " + fileId));
    }

    private MediaIgnoreRule requireRule(Long ruleId) {
        return ruleRepository.findById(ruleId)
                .orElseThrow(() -> new IllegalArgumentException("忽略规则不存在: " + ruleId));
    }

    private MediaLibrary requireLibrary(MediaFile file) {
        if (file.getLibrary() == null || file.getLibrary().getPath() == null) {
            throw new IllegalArgumentException("媒体文件缺少所属媒体库信息");
        }
        return file.getLibrary();
    }

    private List<MediaFile> resolveFiles(List<Long> ids, List<Long> skippedIds, List<String> errors) {
        List<MediaFile> files = new ArrayList<>();
        if (ids == null || ids.isEmpty()) {
            return files;
        }
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id == null) {
                errors.add("文件ID为空");
                continue;
            }
            if (!seen.add(id)) {
                skippedIds.add(id);
                continue;
            }
            Optional<MediaFile> found = mediaFileRepository.findById(id);
            if (found.isEmpty()) {
                errors.add("媒体文件不存在: " + id);
            } else {
                files.add(found.get());
            }
        }
        return files;
    }

    private Map<Long, String> libraryNameMap() {
        return mediaLibraryRepository.findAll().stream()
                .collect(Collectors.toMap(MediaLibrary::getId, MediaLibrary::getName));
    }

    private MediaIgnoreRuleVO toVO(MediaIgnoreRule rule, Map<Long, String> libraryNames) {
        return MediaIgnoreRuleVO.builder()
                .id(rule.getId())
                .libraryId(rule.getLibraryId())
                .libraryName(rule.getLibraryId() == null ? null : libraryNames.get(rule.getLibraryId()))
                .ruleType(rule.getRuleType())
                .effect(rule.getEffect())
                .pattern(rule.getPattern())
                .enabled(rule.getEnabled())
                .remark(rule.getRemark())
                .createdAt(rule.getCreatedAt())
                .build();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

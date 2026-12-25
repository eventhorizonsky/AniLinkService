package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MediaIgnoreMatcherTest {

    @TempDir
    Path root;

    private MediaIgnoreRule rule(long id, MediaIgnoreRule.RuleType type,
                                 MediaIgnoreRule.RuleEffect effect, String pattern, boolean enabled) {
        MediaIgnoreRule rule = new MediaIgnoreRule();
        rule.setId(id);
        rule.setLibraryId(1L);
        rule.setRuleType(type);
        rule.setEffect(effect);
        rule.setPattern(pattern);
        rule.setEnabled(enabled);
        return rule;
    }

    @Test
    void fileRuleMatchesExactRelativePathCaseInsensitively() {
        MediaIgnoreRule fileRule = rule(1L, MediaIgnoreRule.RuleType.FILE,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/SPs/01.mkv", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(fileRule));

        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("show/sps/01.MKV"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/02.mkv"))).isFalse();
        assertThat(matcher.isIgnored(root, root.resolve("Other/Show/SPs/01.mkv"))).isFalse();
    }

    @Test
    void directoryRuleMatchesSubtreeButNotPrefixSibling() {
        MediaIgnoreRule dirRule = rule(2L, MediaIgnoreRule.RuleType.DIRECTORY,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/SPs", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(dirRule));

        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/CM/01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPsExtra/01.mkv"))).isFalse();
        assertThat(matcher.isIgnored(root, root.resolve("Show/01.mkv"))).isFalse();
    }

    @Test
    void basenameGlobMatchesAnyDepthAndPathGlobDoesNotCrossSlashForSingleStar() {
        MediaIgnoreRule basenameGlob = rule(3L, MediaIgnoreRule.RuleType.GLOB,
                MediaIgnoreRule.RuleEffect.IGNORE, "*NCOP*", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(basenameGlob));
        assertThat(matcher.isIgnored(root, root.resolve("Show/NCOP01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/NCOP02.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/OP01.mkv"))).isFalse();

        MediaIgnoreRule pathGlob = rule(4L, MediaIgnoreRule.RuleType.GLOB,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/*.mkv", true);
        MediaIgnoreMatcher pathMatcher = new MediaIgnoreMatcher(List.of(pathGlob));
        assertThat(pathMatcher.isIgnored(root, root.resolve("Show/01.mkv"))).isTrue();
        assertThat(pathMatcher.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isFalse();
    }

    @Test
    void doubleStarGlobMatchesZeroOrMoreDirectories() {
        MediaIgnoreRule glob = rule(5L, MediaIgnoreRule.RuleType.GLOB,
                MediaIgnoreRule.RuleEffect.IGNORE, "**/SPs/**", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(glob));

        assertThat(matcher.isIgnored(root, root.resolve("SPs/01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/CM/01.mkv"))).isTrue();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPsExtra/01.mkv"))).isFalse();
    }

    @Test
    void fileIncludeExceptionOverridesDirectoryIgnore() {
        MediaIgnoreRule dirIgnore = rule(6L, MediaIgnoreRule.RuleType.DIRECTORY,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/SPs", true);
        MediaIgnoreRule include = rule(7L, MediaIgnoreRule.RuleType.FILE,
                MediaIgnoreRule.RuleEffect.INCLUDE, "Show/SPs/keep.mkv", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(dirIgnore, include));

        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/keep.mkv"))).isFalse();
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/other.mkv"))).isTrue();
        assertThat(matcher.resolveRuleId("Show/SPs/keep.mkv", "keep.mkv")).contains(7L);
    }

    @Test
    void broadGlobIncludeDoesNotOverrideMoreSpecificDirectoryIgnore() {
        MediaIgnoreRule dirIgnore = rule(8L, MediaIgnoreRule.RuleType.DIRECTORY,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/SPs", true);
        MediaIgnoreRule globInclude = rule(9L, MediaIgnoreRule.RuleType.GLOB,
                MediaIgnoreRule.RuleEffect.INCLUDE, "**/SPs/**", true);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(dirIgnore, globInclude));

        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isTrue();
    }

    @Test
    void disabledRulesAreIgnoredAndPathNormalizationWorks() {
        MediaIgnoreRule disabled = rule(10L, MediaIgnoreRule.RuleType.FILE,
                MediaIgnoreRule.RuleEffect.IGNORE, "Show/SPs/01.mkv", false);
        MediaIgnoreMatcher matcher = new MediaIgnoreMatcher(List.of(disabled));
        assertThat(matcher.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isFalse();

        MediaIgnoreRule backslash = rule(11L, MediaIgnoreRule.RuleType.DIRECTORY,
                MediaIgnoreRule.RuleEffect.IGNORE, "./Show\\SPs\\", true);
        MediaIgnoreMatcher normalized = new MediaIgnoreMatcher(List.of(backslash));
        assertThat(normalized.isIgnored(root, root.resolve("Show/SPs/01.mkv"))).isTrue();
        assertThat(normalized.resolveRuleId("Show/SPs/01.mkv", "01.mkv")).contains(11L);
    }
}

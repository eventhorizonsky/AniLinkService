package xyz.ezsky.anilink.service.autofill;

import org.junit.jupiter.api.Test;
import xyz.ezsky.anilink.model.vo.ResourceSearchVO;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AutoFillCandidateMatcherTest {

    private final AutoFillCandidateMatcher matcher = new AutoFillCandidateMatcher();

    private AutoFillPreferences prefs() {
        return new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of(), List.of(), false, 30);
    }

    private AutoFillTargetContext context(String title, Integer ordinal, int offset, int count, String... siblings) {
        List<AutoFillEpisode> episodes = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            episodes.add(new AutoFillEpisode("ep" + i, i, i, "第" + i + "话"));
        }
        return matcher.buildContext(1L, title, List.of(title), ordinal, offset, episodes, "tvseries", List.of(siblings));
    }

    private ResourceSearchVO.ResourceItem item(String title, String subgroup) {
        return ResourceSearchVO.ResourceItem.builder()
                .title(title)
                .subgroupName(subgroup)
                .magnet("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
                .build();
    }

    @Test
    void recognizesTargetSeasonAndCumulativeEpisodeNumbers() {
        AutoFillTargetContext ctx = context("Re：从零开始的异世界生活 第三季", 3, 50, 16);
        AutoFillMatchDecision decision = matcher.match(ctx,
                item("[7³ACG] Re:从零开始的异世界生活第3季/Re:Zero S03 | 01-16(51-66) [简繁字幕] BDrip 1080p x265", "7³ACG"),
                prefs());
        assertThat(decision.eligible()).as(decision.reason()).isTrue();
        assertThat(decision.plannedPositions()).containsExactlyElementsOf(range(1, 16));
        assertThat(decision.fullSeason()).isTrue();
    }

    @Test
    void acceptsCumulativeSingleEpisodeWhenSeasonTitleIsExplicit() {
        AutoFillTargetContext ctx = context("超超超超超喜欢你的100个女朋友 第三季", 3, 24, 12);
        AutoFillMatchDecision decision = matcher.match(ctx,
                item("[Nix-Raws] 超超超超超喜欢你的100个女朋友 第三季 / Kimi no Koto S01E36 [CATCHPLAY WEB-DL 1080p AVC AAC][简繁内封]", "字幕组11027"),
                prefs());
        assertThat(decision.eligible()).as(decision.reason()).isTrue();
        assertThat(decision.plannedPositions()).containsExactly(12);
    }

    @Test
    void mapsRelativeAndRawEpisodeRanges() {
        AutoFillTargetContext ctx = context("小市民系列 第二季", 2, 10, 12);
        AutoFillMatchDecision relative = matcher.match(ctx,
                item("[MingY] 小市民系列 第二季 / Shoushimin Series S2 [01-12][WebRip][1080p][简繁日内封]", "MingYSub"),
                prefs());
        assertThat(relative.eligible()).isTrue();
        assertThat(relative.plannedPositions()).containsExactlyElementsOf(range(1, 12));

        AutoFillMatchDecision raw = matcher.match(ctx,
                item("[MingY] 小市民系列 第二季 / Shoushimin Series S2 [11-22][WebRip][1080p][简繁日内封]", "MingYSub"),
                prefs());
        assertThat(raw.eligible()).isTrue();
        assertThat(raw.plannedPositions()).containsExactlyElementsOf(range(1, 12));
    }

    @Test
    void rejectsOtherSeasonsAndRemakes() {
        AutoFillTargetContext ctx = context("Re：从零开始的异世界生活 第三季", 3, 50, 16);
        AutoFillMatchDecision other = matcher.match(ctx,
                item("Re:从零开始的异世界生活 第二季 [01-12][1080p][简繁内封]", "DBD制作组"), prefs());
        assertThat(other.eligible()).isFalse();
        assertThat(other.reason()).contains("season_mismatch");

        AutoFillTargetContext wolf = matcher.buildContext(5406L, "狼与香辛料", List.of("狼与香辛料"),
                null, 0, List.of(new AutoFillEpisode("1", 1, 1, "")), "tvseries",
                List.of("狼与香辛料 行商邂逅贤狼"));
        AutoFillMatchDecision remake = matcher.match(wolf,
                item("[VCB-Studio] 狼与香辛料 行商邂逅贤狼 / Spice and Wolf: Merchant Meets the Wise Wolf [1080p][简繁内封]", "VCB-Studio"),
                prefs());
        assertThat(remake.eligible()).isFalse();
        assertThat(remake.reason()).contains("sibling");
    }

    @Test
    void rejectsLowQualityAndNonChineseSubtitleEvidence() {
        AutoFillTargetContext ctx = context("天国大魔境", null, 0, 13);
        AutoFillMatchDecision low = matcher.match(ctx,
                item("[SweetSub] 天国大魔境 [01-13][720p][简繁内封]", "SweetSub"), prefs());
        assertThat(low.eligible()).isFalse();
        assertThat(low.reason()).contains("below_min_resolution");

        AutoFillMatchDecision english = matcher.match(ctx,
                item("[pcela] 天国大魔境 (2023) S01 [1080p][English+Japanese][ENSUB]", "pcela"), prefs());
        assertThat(english.eligible()).isFalse();
        assertThat(english.reason()).contains("chinese");
    }

    @Test
    void preferredSubgroupRanksHigher() {
        AutoFillTargetContext ctx = context("天国大魔境", null, 0, 13);
        AutoFillPreferences preferred = new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of("SweetSub"), List.of(), false, 30);
        AutoFillMatchDecision a = matcher.match(ctx,
                item("[LoliHouse] 天国大魔境 [01-13][1080p][简繁内封]", "LoliHouse"), preferred);
        AutoFillMatchDecision b = matcher.match(ctx,
                item("[SweetSub] 天国大魔境 [01-13][1080p][简繁内封]", "SweetSub"), preferred);
        assertThat(a.eligible()).isTrue();
        assertThat(b.eligible()).isTrue();
        assertThat(b.score()).isGreaterThan(a.score());
    }

    @Test
    void recognizesBareEpisodeRangeAfterPipe() {
        AutoFillTargetContext ctx = context("天国大魔境", null, 0, 13);
        AutoFillMatchDecision decision = matcher.match(ctx,
                item("[7³ACG] 天国大魔境/Tengoku daimakyou S01 | 01-13 [简繁字幕] BDrip 1080p x265 OPUS 2.0", "7³ACG"),
                prefs());
        assertThat(decision.eligible()).as(decision.reason()).isTrue();
        assertThat(decision.plannedPositions()).containsExactlyElementsOf(range(1, 13));
    }

    @Test
    void webSingleEpisodeTargetAcceptsMovieTaggedCandidate() {
        AutoFillTargetContext ctx = matcher.buildContext(19701L, "超时空辉夜姬！", List.of("超时空辉夜姬！"),
                null, 0, List.of(new AutoFillEpisode("1", 1, 1, "正片")), "web", List.of());
        AutoFillMatchDecision decision = matcher.match(ctx,
                item("[绿茶字幕组] 超时空辉夜姬 / Chou Kaguya-hime [MOVIE][BDRip][1080p][简繁日内封]", "绿茶字幕组"),
                prefs());
        assertThat(decision.eligible()).as(decision.reason()).isTrue();
        assertThat(decision.plannedPositions()).containsExactly(1);
    }

    @Test
    void firstSeasonTargetAcceptsMultiSeasonPackOnlyWhenEnabled() {
        AutoFillTargetContext ctx = matcher.buildContext(5406L, "狼与香辛料", List.of("狼与香辛料"),
                null, 0, List.of(new AutoFillEpisode("1", 1, 1, ""), new AutoFillEpisode("2", 2, 2, "")),
                "tvseries", List.of());
        ResourceSearchVO.ResourceItem item = item("[VCB-Studio] 狼与香辛料 S1+S2 [1080p][简繁内封]", "VCB-Studio");
        AutoFillMatchDecision disabled = matcher.match(ctx, item, prefs());
        assertThat(disabled.eligible()).isFalse();
        assertThat(disabled.reason()).contains("multi_season_pack");

        AutoFillPreferences enabled = new AutoFillPreferences(true, "advanced-user", 1L, 1080,
                Set.of("zh-Hans", "zh-Hant"), Set.of("embedded", "external", "unknown"),
                List.of(), List.of(), true, 30);
        AutoFillMatchDecision allowed = matcher.match(ctx, item, enabled);
        assertThat(allowed.eligible()).as(allowed.reason()).isTrue();
        assertThat(allowed.plannedPositions()).containsExactly(1, 2);
    }

    private List<Integer> range(int from, int to) {
        List<Integer> values = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            values.add(i);
        }
        return values;
    }
}

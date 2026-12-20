package xyz.ezsky.anilink.service.autofill;

import org.junit.jupiter.api.Test;
import xyz.ezsky.anilink.service.AnimeService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AutoFillMetadataServiceTest {

    private final AutoFillCandidateMatcher matcher = new AutoFillCandidateMatcher();

    private String bangumi(long id, String title, int episodes, String relatedJson) {
        StringBuilder eps = new StringBuilder();
        for (int i = 1; i <= episodes; i++) {
            if (i > 1) eps.append(",");
            eps.append("{\"episodeId\":\"").append(id).append(i).append("\",\"episodeNumber\":\"")
                    .append(i).append("\",\"episodeTitle\":\"第").append(i).append("话\"}");
        }
        return "{\"success\":true,\"bangumi\":{\"animeId\":" + id + ",\"animeTitle\":\"" + title
                + "\",\"type\":\"tvseries\",\"titles\":[{\"title\":\"" + title + "\"}],\"episodes\":[" + eps
                + "],\"relateds\":[" + relatedJson + "]}}";
    }

    @Test
    void resolvesSeasonOffsetFromRelatedPredecessorGraph() {
        AnimeService animeService = mock(AnimeService.class);
        when(animeService.getRawJsonByAnimeId(300L)).thenReturn(bangumi(300, "测试番剧 第三季", 12,
                "{\"animeId\":200,\"animeTitle\":\"测试番剧 第二季\"}"));
        when(animeService.getRawJsonByAnimeId(200L)).thenReturn(bangumi(200, "测试番剧 第二季", 12,
                "{\"animeId\":100,\"animeTitle\":\"测试番剧\"}"));
        when(animeService.getRawJsonByAnimeId(100L)).thenReturn(bangumi(100, "测试番剧", 12,
                "{\"animeId\":200,\"animeTitle\":\"测试番剧 第二季\"}"));

        AutoFillMetadataService service = new AutoFillMetadataService(animeService, matcher);
        AutoFillMetadataService.ResolvedTarget resolved = service.resolve(300L, null, null);

        assertThat(resolved).isNotNull();
        assertThat(resolved.context().ordinal()).isEqualTo(3);
        assertThat(resolved.context().absoluteOffset()).isEqualTo(24);
        assertThat(resolved.context().episodes()).hasSize(12);
        assertThat(resolved.queries()).isNotEmpty();
        assertThat(resolved.queries().get(0)).contains("第三季");
    }

    @Test
    void fallsBackToBangumiSubjectWhenAnimeIdMissing() {
        AnimeService animeService = mock(AnimeService.class);
        when(animeService.getRawJsonByBangumiSubjectId(888L)).thenReturn(
                bangumi(17671, "天国大魔境", 13, ""));

        AutoFillMetadataService service = new AutoFillMetadataService(animeService, matcher);
        AutoFillMetadataService.ResolvedTarget resolved = service.resolve(null, 888L, "天国大魔境");

        assertThat(resolved).isNotNull();
        assertThat(resolved.animeId()).isEqualTo(17671L);
        assertThat(resolved.context().episodes()).hasSize(13);
        assertThat(resolved.context().ordinal()).isNull();
    }

    @Test
    void genericFranchiseRelatedTitleIsNotTreatedAsSibling() {
        AnimeService animeService = mock(AnimeService.class);
        when(animeService.getRawJsonByAnimeId(16803L)).thenReturn(bangumi(16803, "鬼灭之刃 无限列车篇", 7,
                "{\"animeId\":14107,\"animeTitle\":\"鬼灭之刃\"},"
                        + "{\"animeId\":16054,\"animeTitle\":\"鬼灭之刃 游郭篇\"}"));

        AutoFillMetadataService service = new AutoFillMetadataService(animeService, matcher);
        AutoFillMetadataService.ResolvedTarget resolved = service.resolve(16803L, null, "鬼灭之刃 无限列车篇");

        assertThat(resolved.context().siblingTitles()).doesNotContain("鬼灭之刃");
        assertThat(resolved.context().siblingTitles()).contains("鬼灭之刃 游郭篇");
    }
}

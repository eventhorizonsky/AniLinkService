package xyz.ezsky.anilink.service.autofill;

import java.util.List;

/**
 * 解析后的目标季上下文，供候选匹配与集数规划使用。
 */
public record AutoFillTargetContext(
        Long animeId,
        String animeTitle,
        List<String> aliases,
        List<String> bases,
        Integer ordinal,
        int absoluteOffset,
        List<AutoFillEpisode> episodes,
        String type,
        List<String> siblingTitles
) {
}

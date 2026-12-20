package xyz.ezsky.anilink.service.autofill;

import java.util.List;
import java.util.Set;

/**
 * 单个候选资源的匹配结果。
 */
public record AutoFillMatchDecision(
        boolean eligible,
        int score,
        String reason,
        int resolution,
        Set<String> languages,
        Set<String> modes,
        List<Integer> plannedPositions,
        boolean fullSeason
) {
    public static AutoFillMatchDecision reject(String reason) {
        return new AutoFillMatchDecision(false, 0, reason, 0, Set.of(), Set.of(), List.of(), false);
    }
}

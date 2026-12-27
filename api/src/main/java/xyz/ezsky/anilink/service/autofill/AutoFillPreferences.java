package xyz.ezsky.anilink.service.autofill;

import java.util.List;
import java.util.Set;

/**
 * 自动补全追番的全局偏好快照。
 *
 * <p>偏好只在后台管理配置，所有用户共用同一套全局策略；后续如需用户级覆盖，
 * 可在选择器入口扩展，不影响候选解析与调度逻辑。</p>
 */
public record AutoFillPreferences(
        boolean enabled,
        String minRole,
        Long libraryId,
        int minResolution,
        Set<String> subtitleLanguages,
        Set<String> subtitleModes,
        List<String> preferredSubgroups,
        List<String> excludedSubgroups,
        boolean allowMultiSeasonPack,
        int checkIntervalMinutes,
        boolean excludeAiring,
        double maxDownloadSizeGb,
        boolean allowQualityFallback
) {
    public AutoFillPreferences(
            boolean enabled,
            String minRole,
            Long libraryId,
            int minResolution,
            Set<String> subtitleLanguages,
            Set<String> subtitleModes,
            List<String> preferredSubgroups,
            List<String> excludedSubgroups,
            boolean allowMultiSeasonPack,
            int checkIntervalMinutes
    ) {
        this(enabled, minRole, libraryId, minResolution, subtitleLanguages, subtitleModes,
                preferredSubgroups, excludedSubgroups, allowMultiSeasonPack, checkIntervalMinutes,
                false, 0, false);
    }

    public AutoFillPreferences withMinResolution(int resolution) {
        return new AutoFillPreferences(enabled, minRole, libraryId, resolution, subtitleLanguages,
                subtitleModes, preferredSubgroups, excludedSubgroups, allowMultiSeasonPack,
                checkIntervalMinutes, excludeAiring, maxDownloadSizeGb, allowQualityFallback);
    }
}

package xyz.ezsky.anilink.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class MediaIgnoreRulePreviewVO {
    private long matchedCount;
    private List<String> samplePaths;
}

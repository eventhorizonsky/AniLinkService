package xyz.ezsky.anilink.model.vo;

import lombok.Builder;
import lombok.Data;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;

import java.sql.Timestamp;

@Data
@Builder
public class MediaIgnoreRuleVO {
    private Long id;
    private Long libraryId;
    private String libraryName;
    private MediaIgnoreRule.RuleType ruleType;
    private MediaIgnoreRule.RuleEffect effect;
    private String pattern;
    private Boolean enabled;
    private String remark;
    private Timestamp createdAt;
}

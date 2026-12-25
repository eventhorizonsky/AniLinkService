package xyz.ezsky.anilink.model.dto;

import lombok.Data;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;

/**
 * 忽略规则创建 / 更新 / 预览请求。
 */
@Data
public class MediaIgnoreRuleRequest {
    private Long libraryId;
    private MediaIgnoreRule.RuleType ruleType;
    private MediaIgnoreRule.RuleEffect effect;
    private String pattern;
    private String remark;
    /** 仅更新时使用 */
    private Boolean enabled;
}

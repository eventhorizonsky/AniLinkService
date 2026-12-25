package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.GenericGenerator;

import java.sql.Timestamp;

/**
 * 媒体库忽略规则。
 *
 * <p>规则是忽略策略的唯一事实来源；{@link MatchStatus#IGNORED} 是规则计算结果
 * 落在媒体文件行上的状态，便于查询、筛选和取消忽略。</p>
 */
@Entity
@Data
@SuppressWarnings("deprecation")
@Table(name = "media_ignore_rule", indexes = {
        @Index(name = "idx_media_ignore_rule_library", columnList = "library_id")
})
public class MediaIgnoreRule {

    public enum RuleType {
        /** 精确相对路径（单个文件） */
        FILE,
        /** 目录相对路径，匹配目录自身及全部后代 */
        DIRECTORY,
        /** 通配符：** 跨目录、* 不跨目录、? 单字符；不含 / 时按文件名匹配 */
        GLOB
    }

    public enum RuleEffect {
        /** 命中后忽略 */
        IGNORE,
        /** 取消忽略的例外，优先级高于同路径/上级的 IGNORE */
        INCLUDE
    }

    @Id
    @GenericGenerator(name = "snowflakeId", strategy = "xyz.ezsky.anilink.util.SnowflakeIdGenerator")
    @GeneratedValue(generator = "snowflakeId")
    private Long id;

    /** 为空表示对所有媒体库生效（仅通配符规则允许） */
    @Column(name = "library_id")
    private Long libraryId;

    @Enumerated(EnumType.STRING)
    @Column(name = "rule_type", nullable = false, length = 16)
    private RuleType ruleType;

    @Enumerated(EnumType.STRING)
    @Column(name = "effect", nullable = false, length = 16)
    private RuleEffect effect = RuleEffect.IGNORE;

    @Column(name = "pattern", nullable = false, length = 1024)
    private String pattern;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Column(name = "remark", length = 500)
    private String remark;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false, columnDefinition = "TIMESTAMP DEFAULT CURRENT_TIMESTAMP")
    private Timestamp createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false, columnDefinition = "TIMESTAMP DEFAULT CURRENT_TIMESTAMP")
    private Timestamp updatedAt;
}

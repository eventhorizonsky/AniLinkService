package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 自动补全目标最近一次检索到的候选资源快照。
 *
 * <p>同一目标下同一 infohash 只保留一条记录；每次重新检索会更新排序与匹配结果，
 * 未出现在本次结果中的候选标记为 inactive，但保留用于历史查看。</p>
 */
@Entity
@Data
@Table(name = "auto_fill_candidate", indexes = {
        @Index(name = "idx_auto_fill_candidate_target", columnList = "target_id"),
        @Index(name = "idx_auto_fill_candidate_target_active", columnList = "target_id, active"),
        @Index(name = "idx_auto_fill_candidate_target_rank", columnList = "target_id, rank_no")
}, uniqueConstraints = {
        @UniqueConstraint(name = "uk_auto_fill_candidate_target_hash", columnNames = "target_id, infohash")
})
public class AutoFillCandidate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(name = "infohash", nullable = false, length = 64)
    private String infohash;

    @Column(name = "title", nullable = false, length = 600)
    private String title;

    @Column(name = "magnet", nullable = false, columnDefinition = "TEXT")
    private String magnet;

    @Column(name = "page_url", length = 1200)
    private String pageUrl;

    @Column(name = "file_size", length = 120)
    private String fileSize;

    @Column(name = "publish_date", length = 64)
    private String publishDate;

    @Column(name = "subgroup_name", length = 255)
    private String subgroupName;

    @Column(name = "type_name", length = 255)
    private String typeName;

    @Column(name = "eligible", nullable = false)
    private Boolean eligible = false;

    @Column(name = "reject_reason", length = 255)
    private String rejectReason;

    @Column(name = "score")
    private Integer score;

    @Column(name = "resolution")
    private Integer resolution;

    @Column(name = "languages", length = 255)
    private String languages;

    @Column(name = "modes", length = 255)
    private String modes;

    /**
     * 候选标题可映射到的目标集位置（1-based，逗号分隔）。
     */
    @Column(name = "matched_episodes", columnDefinition = "TEXT")
    private String matchedEpisodes;

    /**
     * 本次检索时其中属于目标缺失集、实际会下载的集位置（1-based，逗号分隔）。
     */
    @Column(name = "planned_episodes", columnDefinition = "TEXT")
    private String plannedEpisodes;

    @Column(name = "full_season")
    private Boolean fullSeason;

    @Column(name = "rank_no")
    private Integer rankNo;

    @Column(name = "active", nullable = false)
    private Boolean active = true;

    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}

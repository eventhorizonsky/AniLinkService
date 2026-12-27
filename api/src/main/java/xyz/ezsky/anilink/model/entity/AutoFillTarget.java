package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 自动补全追番目标。
 *
 * <p>每个用户的每条活跃追番最多对应一个目标；目标保存解析后的季度身份、集数覆盖和下次检查时间。
 * 自动补全状态独立于下载任务表，避免下载任务被裁剪后丢失补全进度。</p>
 */
@Entity
@Data
@Table(name = "auto_fill_target", indexes = {
        @Index(name = "idx_auto_fill_target_user", columnList = "user_id"),
        @Index(name = "idx_auto_fill_target_status", columnList = "status"),
        @Index(name = "idx_auto_fill_target_next_check", columnList = "next_check_at")
}, uniqueConstraints = {
        @UniqueConstraint(name = "uk_auto_fill_target_follow", columnNames = "follow_id")
})
public class AutoFillTarget {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_WAITING = "WAITING";
    public static final String STATUS_DOWNLOADING = "DOWNLOADING";
    public static final String STATUS_VERIFYING = "VERIFYING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_PAUSED = "PAUSED";
    public static final String STATUS_IGNORED = "IGNORED";
    public static final String STATUS_ERROR = "ERROR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "follow_id", nullable = false)
    private Long followId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "anime_id")
    private Long animeId;

    @Column(name = "bangumi_subject_id")
    private Long bangumiSubjectId;

    @Column(name = "anime_title", length = 500)
    private String animeTitle;

    @Column(name = "image_url", length = 1000)
    private String imageUrl;

    @Column(name = "library_id")
    private Long libraryId;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_ACTIVE;

    @Column(name = "total_episodes")
    private Integer totalEpisodes;

    @Column(name = "covered_episodes")
    private Integer coveredEpisodes;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "last_checked_at")
    private LocalDateTime lastCheckedAt;

    @Column(name = "next_check_at")
    private LocalDateTime nextCheckAt;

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

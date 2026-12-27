package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 自动补全的一次资源尝试。
 *
 * <p>每次尝试保留一条记录；自动调度会跳过目标下已经尝试过的 infohash，
 * 管理员手动切换时允许对同一候选重新发起一次尝试并保留历史。</p>
 */
@Entity
@Data
@Table(name = "auto_fill_attempt", indexes = {
        @Index(name = "idx_auto_fill_attempt_target", columnList = "target_id"),
        @Index(name = "idx_auto_fill_attempt_status", columnList = "status"),
        @Index(name = "idx_auto_fill_attempt_task", columnList = "download_task_id"),
        @Index(name = "idx_auto_fill_attempt_target_hash", columnList = "target_id, infohash")
})
public class AutoFillAttempt {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DOWNLOADING = "DOWNLOADING";
    public static final String STATUS_WAITING_MATCH = "WAITING_MATCH";
    public static final String STATUS_VERIFIED = "VERIFIED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_STALLED = "STALLED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_SKIPPED = "SKIPPED";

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

    @Column(name = "library_id")
    private Long libraryId;

    @Column(name = "download_task_id")
    private Long downloadTaskId;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_PENDING;

    /**
     * 计划补齐的目标集位置（1-based，逗号分隔）。
     */
    @Column(name = "planned_episodes", columnDefinition = "TEXT")
    private String plannedEpisodes;

    @Column(name = "score")
    private Integer score;

    @Column(name = "download_status", length = 32)
    private String downloadStatus;

    @Column(name = "progress_percent")
    private Integer progressPercent;

    @Column(name = "downloaded_bytes")
    private Long downloadedBytes;

    @Column(name = "total_bytes")
    private Long totalBytes;

    @Column(name = "speed_text", length = 100)
    private String speedText;

    @Column(name = "progress_updated_at")
    private LocalDateTime progressUpdatedAt;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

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

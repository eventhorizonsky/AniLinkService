package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 自动补全目标的过程日志，用于在后台查看检索、选择、下载与验证过程。
 */
@Entity
@Data
@Table(name = "auto_fill_log", indexes = {
        @Index(name = "idx_auto_fill_log_target", columnList = "target_id"),
        @Index(name = "idx_auto_fill_log_attempt", columnList = "attempt_id"),
        @Index(name = "idx_auto_fill_log_target_created", columnList = "target_id, created_at")
})
public class AutoFillLog {

    public static final String LEVEL_INFO = "INFO";
    public static final String LEVEL_WARN = "WARN";
    public static final String LEVEL_ERROR = "ERROR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(name = "attempt_id")
    private Long attemptId;

    @Column(name = "log_level", nullable = false, length = 16)
    private String level = LEVEL_INFO;

    @Column(name = "event_type", nullable = false, length = 64)
    private String event;

    @Column(name = "message", columnDefinition = "TEXT")
    private String message;

    @Column(name = "detail", columnDefinition = "TEXT")
    private String detail;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}

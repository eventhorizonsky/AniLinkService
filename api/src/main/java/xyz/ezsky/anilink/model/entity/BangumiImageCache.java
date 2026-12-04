package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Bangumi 图片缓存元数据。
 *
 * <p>以 {@code sha256(上游URL)} 为主键（内容寻址），用于：
 * <ul>
 *   <li>记录磁盘文件的来源与元信息，便于迁移与排查；</li>
 *   <li>支撑 LRU 淘汰（{@code last_access_at} / {@code hit_count}）；</li>
 *   <li>负缓存（{@code status=FAILED}），避免死链被反复回源；</li>
 *   <li>统计命中率与容量占用。</li>
 * </ul>
 * 文件本身放在 NAS 挂载卷内，实体只存相对路径。</p>
 */
@Entity
@Table(name = "bangumi_image_cache", indexes = {
        @Index(name = "idx_bic_last_access", columnList = "last_access_at"),
        @Index(name = "idx_bic_status", columnList = "status")
})
@Data
public class BangumiImageCache {

    /** 状态：正常 */
    public static final String STATUS_OK = "OK";
    /** 状态：回源失败（负缓存） */
    public static final String STATUS_FAILED = "FAILED";

    /** sha256(originUrl) 十六进制 */
    @Id
    @Column(name = "url_hash", length = 64, nullable = false)
    private String urlHash;

    /** 上游原始地址（DB 里唯一可信的坐标） */
    @Column(name = "origin_url", length = 1000, nullable = false)
    private String originUrl;

    /** 相对缓存根目录的路径（分片目录 + 文件名）；负缓存时为 null */
    @Column(name = "rel_path", length = 500)
    private String relPath;

    @Column(name = "content_type", length = 100)
    private String contentType;

    @Column(name = "bytes")
    private Long bytes;

    /** OK / FAILED */
    @Column(name = "status", length = 16, nullable = false)
    private String status = STATUS_OK;

    /** 回源时间，TTL 判定基准 */
    @Column(name = "fetched_at")
    private LocalDateTime fetchedAt;

    /** 最近一次被访问时间，LRU 淘汰基准 */
    @Column(name = "last_access_at")
    private LocalDateTime lastAccessAt;

    /** 命中次数，用于统计与「热图」判定 */
    @Column(name = "hit_count")
    private Long hitCount = 0L;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt = LocalDateTime.now();
}

package xyz.ezsky.anilink.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.ezsky.anilink.model.entity.DanmakuRecord;

/**
 * 弹幕发送记录 Repository
 */
public interface DanmakuRecordRepository extends JpaRepository<DanmakuRecord, Long> {

    Page<DanmakuRecord> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    /**
     * 管理端弹幕记录检索。
     *
     * <p>注意：{@code :keyword} 必须显式 {@code CAST(... AS string)}。Hibernate 6 只会从
     * {@code IS NULL} 与函数参数位置推导该参数类型，两者都不约束类型，于是该参数被推断为
     * {@code Object}；PostgreSQL 方言会把“Object 类型的 null 参数”按 {@code VARBINARY}
     * 绑定（bytea），于是 {@code '%' || ? || '%'} 变成 bytea 拼接，{@code LOWER(bytea)}
     * 在 PostgreSQL 上不存在，查询直接抛 42883。加 CAST 后 SQL 变成
     * {@code lower(('%'||cast(? as varchar)||'%'))}，参数类型被钉死为 varchar。
     */
    @Query("""
        SELECT d FROM DanmakuRecord d
        WHERE (:userId IS NULL OR d.userId = :userId)
          AND (:episodeId IS NULL OR d.episodeId = :episodeId)
          AND (:animeId IS NULL OR d.animeId = :animeId)
          AND (:keyword IS NULL OR LOWER(d.comment) LIKE LOWER(CONCAT('%', CAST(:keyword AS string), '%'))
               OR LOWER(d.username) LIKE LOWER(CONCAT('%', CAST(:keyword AS string), '%'))
               OR LOWER(d.animeTitle) LIKE LOWER(CONCAT('%', CAST(:keyword AS string), '%'))
               OR LOWER(d.episodeTitle) LIKE LOWER(CONCAT('%', CAST(:keyword AS string), '%')))
        ORDER BY d.createdAt DESC
        """)
    Page<DanmakuRecord> searchDanmakuRecords(
            @Param("userId") Long userId,
            @Param("episodeId") Long episodeId,
            @Param("animeId") Long animeId,
            @Param("keyword") String keyword,
            Pageable pageable);
}

package xyz.ezsky.anilink.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.ezsky.anilink.model.entity.BangumiImageCache;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface BangumiImageCacheRepository extends JpaRepository<BangumiImageCache, String> {

    Optional<BangumiImageCache> findByUrlHash(String urlHash);

    /** 判断一批 URL 是否已在缓存表里（用于预取时跳过已存在项）。 */
    @Query("SELECT c.urlHash FROM BangumiImageCache c WHERE c.urlHash IN :hashes")
    List<String> findExistingHashes(@Param("hashes") Collection<String> hashes);

    // ===== 统计 =====

    long countByStatus(String status);

    long countByStatusNot(String status);

    @Query("SELECT COALESCE(SUM(c.bytes), 0) FROM BangumiImageCache c WHERE c.status = :status")
    long sumBytesByStatus(@Param("status") String status);

    @Query("SELECT COALESCE(SUM(c.hitCount), 0) FROM BangumiImageCache c")
    long sumHitCount();

    // ===== LRU 淘汰 =====

    /** 按最久未访问升序取候选（用于超容量淘汰）。 */
    @Query("SELECT c FROM BangumiImageCache c WHERE c.status = :status ORDER BY c.lastAccessAt ASC NULLS FIRST")
    List<BangumiImageCache> findLruCandidates(@Param("status") String status, Pageable pageable);

    // ===== 清理 =====

    @Modifying
    @Transactional
    @Query("DELETE FROM BangumiImageCache c WHERE c.status = :status AND c.fetchedAt < :before")
    int deleteStaleFailed(@Param("status") String status, @Param("before") LocalDateTime before);

    @Modifying
    @Transactional
    @Query("DELETE FROM BangumiImageCache c WHERE c.originUrl = :url")
    int deleteByOriginUrl(@Param("url") String url);

    /** 更新访问计数与时间（避免整实体读改写）。 */
    @Modifying
    @Transactional
    @Query("UPDATE BangumiImageCache c SET c.hitCount = c.hitCount + 1, c.lastAccessAt = :now WHERE c.urlHash = :hash")
    int touch(@Param("hash") String hash, @Param("now") LocalDateTime now);
}

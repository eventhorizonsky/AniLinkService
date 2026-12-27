package xyz.ezsky.anilink.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import xyz.ezsky.anilink.model.entity.ResourceDownloadTask;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.sql.Timestamp;
import java.util.List;

public interface ResourceDownloadTaskRepository extends BaseRepository<ResourceDownloadTask, Long> {
    List<ResourceDownloadTask> findTop100ByOrderByCreatedAtDesc();

    List<ResourceDownloadTask> findTop500ByStatusInOrderByCreatedAtDesc(List<ResourceDownloadTask.DownloadStatus> statuses);

    List<ResourceDownloadTask> findByStatusInOrderByCreatedAtAsc(List<ResourceDownloadTask.DownloadStatus> statuses);

    boolean existsByMagnet(String magnet);

    List<ResourceDownloadTask> findByMagnetAndStatusIn(String magnet, List<ResourceDownloadTask.DownloadStatus> statuses);

    /*
     * 注意：:keyword 必须显式 CAST(... AS string)。
     * Hibernate 6 只在 IS NULL 与函数实参位置使用该参数，两者都不约束类型，于是参数被推断为
     * Object；PostgreSQL 方言把“Object 类型的 null”按 VARBINARY(bytea) 绑定，导致
     * '%'||lower(?)||'%' 变成 bytea 拼接，LOWER(bytea) 不存在 → SQLState 42883。
     */

    @Query("SELECT t FROM ResourceDownloadTask t " +
            "WHERE (:status IS NULL OR t.status = :status) " +
            "AND (:keyword IS NULL OR LOWER(t.title) LIKE CONCAT('%', LOWER(CAST(:keyword AS string)), '%')) " +
            "ORDER BY t.createdAt DESC")
    Page<ResourceDownloadTask> searchTasks(@Param("status") ResourceDownloadTask.DownloadStatus status,
                                           @Param("keyword") String keyword,
                                           Pageable pageable);

    @Query("SELECT t FROM ResourceDownloadTask t " +
            "WHERE t.status IN :statuses " +
            "AND (:keyword IS NULL OR LOWER(t.title) LIKE CONCAT('%', LOWER(CAST(:keyword AS string)), '%')) " +
            "ORDER BY t.createdAt DESC")
    Page<ResourceDownloadTask> searchTasksInStatuses(@Param("statuses") List<ResourceDownloadTask.DownloadStatus> statuses,
                                                     @Param("keyword") String keyword,
                                                     Pageable pageable);

    @Query("SELECT COUNT(t) FROM ResourceDownloadTask t " +
            "WHERE (:status IS NULL OR t.status = :status) " +
            "AND (:keyword IS NULL OR LOWER(t.title) LIKE CONCAT('%', LOWER(CAST(:keyword AS string)), '%'))")
    long countTasks(@Param("status") ResourceDownloadTask.DownloadStatus status,
                    @Param("keyword") String keyword);

    @Query("SELECT COUNT(t) FROM ResourceDownloadTask t " +
            "WHERE t.status IN :statuses " +
            "AND (:keyword IS NULL OR LOWER(t.title) LIKE CONCAT('%', LOWER(CAST(:keyword AS string)), '%'))")
    long countTasksInStatuses(@Param("statuses") List<ResourceDownloadTask.DownloadStatus> statuses,
                              @Param("keyword") String keyword);

    long countByStatus(ResourceDownloadTask.DownloadStatus status);

    @Query("SELECT COUNT(t) FROM ResourceDownloadTask t WHERE t.status = :status AND t.finishedAt >= :from")
    long countByStatusFinishedAfter(@Param("status") ResourceDownloadTask.DownloadStatus status,
                                    @Param("from") Timestamp from);
}

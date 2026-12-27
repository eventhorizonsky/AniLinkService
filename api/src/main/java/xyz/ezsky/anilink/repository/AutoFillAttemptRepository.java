package xyz.ezsky.anilink.repository;

import xyz.ezsky.anilink.model.entity.AutoFillAttempt;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.util.List;

public interface AutoFillAttemptRepository extends BaseRepository<AutoFillAttempt, Long> {

    List<AutoFillAttempt> findByTargetIdOrderByCreatedAtDesc(Long targetId);

    List<AutoFillAttempt> findByTargetIdAndInfohashOrderByCreatedAtDescIdDesc(Long targetId, String infohash);

    List<AutoFillAttempt> findByTargetIdAndStatusIn(Long targetId, List<String> statuses);

    List<AutoFillAttempt> findByStatusIn(List<String> statuses);

    List<AutoFillAttempt> findTop200ByOrderByCreatedAtDesc();

    long countByStatus(String status);

    void deleteByTargetId(Long targetId);
}

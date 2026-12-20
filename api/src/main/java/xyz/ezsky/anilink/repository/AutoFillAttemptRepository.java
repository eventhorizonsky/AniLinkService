package xyz.ezsky.anilink.repository;

import xyz.ezsky.anilink.model.entity.AutoFillAttempt;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.util.List;
import java.util.Optional;

public interface AutoFillAttemptRepository extends BaseRepository<AutoFillAttempt, Long> {

    List<AutoFillAttempt> findByTargetIdOrderByCreatedAtDesc(Long targetId);

    Optional<AutoFillAttempt> findByTargetIdAndInfohash(Long targetId, String infohash);

    List<AutoFillAttempt> findByTargetIdAndStatusIn(Long targetId, List<String> statuses);

    List<AutoFillAttempt> findByStatusIn(List<String> statuses);

    List<AutoFillAttempt> findTop200ByOrderByCreatedAtDesc();

    long countByStatus(String status);

    void deleteByTargetId(Long targetId);
}

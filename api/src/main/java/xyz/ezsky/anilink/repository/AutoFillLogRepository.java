package xyz.ezsky.anilink.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import xyz.ezsky.anilink.model.entity.AutoFillLog;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.util.List;

public interface AutoFillLogRepository extends BaseRepository<AutoFillLog, Long> {

    List<AutoFillLog> findByTargetIdOrderByCreatedAtDescIdDesc(Long targetId, Pageable pageable);

    List<AutoFillLog> findByTargetId(Long targetId);

    List<AutoFillLog> findByAttemptIdOrderByCreatedAtDescIdDesc(Long attemptId);

    long countByTargetId(Long targetId);

    @Transactional
    void deleteByTargetIdAndIdLessThan(Long targetId, Long id);

    @Transactional
    void deleteByTargetId(Long targetId);
}

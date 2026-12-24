package xyz.ezsky.anilink.repository;

import xyz.ezsky.anilink.model.entity.AutoFillTarget;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AutoFillTargetRepository extends BaseRepository<AutoFillTarget, Long> {

    Optional<AutoFillTarget> findByFollowId(Long followId);

    List<AutoFillTarget> findByAnimeIdOrderByIdAsc(Long animeId);

    List<AutoFillTarget> findByUserIdOrderByUpdatedAtDesc(Long userId);

    List<AutoFillTarget> findByStatusIn(List<String> statuses);

    List<AutoFillTarget> findByStatusInAndNextCheckAtBefore(List<String> statuses, LocalDateTime before);

    long countByStatus(String status);

    void deleteByFollowId(Long followId);
}

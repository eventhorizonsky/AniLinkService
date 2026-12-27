package xyz.ezsky.anilink.repository;

import xyz.ezsky.anilink.model.entity.AutoFillCandidate;
import xyz.ezsky.anilink.repository.base.BaseRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface AutoFillCandidateRepository extends BaseRepository<AutoFillCandidate, Long> {

    List<AutoFillCandidate> findByTargetId(Long targetId);

    List<AutoFillCandidate> findByTargetIdAndActiveTrueOrderByRankNoAscIdAsc(Long targetId);

    List<AutoFillCandidate> findByTargetIdAndActiveTrueAndEligibleTrueOrderByRankNoAscIdAsc(Long targetId);

    Optional<AutoFillCandidate> findByIdAndTargetId(Long id, Long targetId);

    long countByTargetIdAndActiveTrue(Long targetId);

    long countByTargetIdAndActiveTrueAndEligibleTrue(Long targetId);

    @Transactional
    void deleteByTargetId(Long targetId);
}

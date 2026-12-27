package xyz.ezsky.anilink.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;
import xyz.ezsky.anilink.repository.base.BaseRepository;

import java.util.List;
import java.util.Optional;

public interface MediaIgnoreRuleRepository extends BaseRepository<MediaIgnoreRule, Long> {

    List<MediaIgnoreRule> findAllByOrderByIdAsc();

    List<MediaIgnoreRule> findByLibraryIdIsNullOrLibraryIdOrderByIdAsc(Long libraryId);

    /**
     * 取某个媒体库生效的规则：全局规则 + 该库专属规则。
     */
    @Query("SELECT r FROM MediaIgnoreRule r WHERE r.enabled = true AND (r.libraryId IS NULL OR r.libraryId = :libraryId) ORDER BY r.id ASC")
    List<MediaIgnoreRule> findEnabledForLibrary(@Param("libraryId") Long libraryId);

    Optional<MediaIgnoreRule> findByLibraryIdIsNullAndRuleTypeAndEffectAndPattern(
            MediaIgnoreRule.RuleType ruleType, MediaIgnoreRule.RuleEffect effect, String pattern);

    Optional<MediaIgnoreRule> findByLibraryIdAndRuleTypeAndEffectAndPattern(
            Long libraryId, MediaIgnoreRule.RuleType ruleType, MediaIgnoreRule.RuleEffect effect, String pattern);

    List<MediaIgnoreRule> findByLibraryIdAndRuleTypeAndEffectAndPatternOrderByIdAsc(
            Long libraryId, MediaIgnoreRule.RuleType ruleType, MediaIgnoreRule.RuleEffect effect, String pattern);

    @Transactional
    @Modifying
    void deleteByLibraryId(Long libraryId);

    @Transactional
    void deleteByLibraryIdAndRuleTypeAndEffectAndPattern(
            Long libraryId, MediaIgnoreRule.RuleType ruleType, MediaIgnoreRule.RuleEffect effect, String pattern);
}

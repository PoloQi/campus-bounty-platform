package com.campus.bounty.community;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PostRepository extends JpaRepository<Post, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Post p where p.id = :id")
    Optional<Post> findByIdForUpdate(Long id);

    List<Post> findByStatusOrderByIdDesc(String status);

    List<Post> findByStatusAndTagsContainingOrderByIdDesc(String status, String tag);

    List<Post> findByAuthorIdOrderByIdDesc(Long authorId);

    /**
     * 社区搜索（相关度序）。正文命中排在标签命中之前。
     *
     * <p>相关度由 SQL 算出并随行返回，游标才能准确落在「上一行的档位 + id」上。
     * 条件里的 CASE 必须与 order by 完全一致，否则翻页会在档位边界丢行。
     */
    @Query("""
            select new com.campus.bounty.search.dto.PostHit(p,
              case when p.content like :kw escape '!' then 0 else 1 end)
            from Post p
            where p.status = 'VISIBLE'
              and (p.content like :kw escape '!' or p.tags like :kw escape '!')
              and (:afterId < 0
                   or case when p.content like :kw escape '!' then 0 else 1 end > :afterRank
                   or (case when p.content like :kw escape '!' then 0 else 1 end = :afterRank
                       and p.id < :afterId))
            order by case when p.content like :kw escape '!' then 0 else 1 end asc, p.id desc
            """)
    List<com.campus.bounty.search.dto.PostHit> searchRelevance(@Param("kw") String kwPattern,
                                                               @Param("afterRank") int afterRank,
                                                               @Param("afterId") long afterId,
                                                               Pageable pageable);

    /** 社区搜索（时间序）：只按 id 倒序，游标只需 id */
    @Query("""
            select p from Post p
            where p.status = 'VISIBLE'
              and (p.content like :kw escape '!' or p.tags like :kw escape '!')
              and (:afterId < 0 or p.id < :afterId)
            order by p.id desc
            """)
    List<Post> searchRecent(@Param("kw") String kwPattern,
                            @Param("afterId") long afterId,
                            Pageable pageable);
}

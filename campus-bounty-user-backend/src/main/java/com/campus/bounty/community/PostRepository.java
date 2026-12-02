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

    List<Post> findByAuthorIdOrderByIdDesc(Long authorId);

    /**
     * 标签精确匹配。
     *
     * <p>原先是 {@code tags like '%运动%'}，于是搜「运」会命中「运动」——前端只好再过滤一遍，
     * 问题被掩盖成「翻页少了几条」。这里把列补成 {@code ,a,b,} 再匹配 {@code %,a,%}，
     * 才是「标签等于 a」而不是「包含 a」。
     *
     * <p>用 concat 而不是 MySQL 的 {@code FIND_IN_SET}：后者在 H2（单测）里不存在。
     */
    @Query("""
            select p from Post p
            where p.status = 'VISIBLE'
              and concat(',', concat(p.tags, ',')) like :tagPattern escape '!'
            order by p.id desc
            """)
    List<Post> findByTagToken(@Param("tagPattern") String tagPattern, Pageable pageable);

    /**
     * 最新一页：游标是上一页最后一条的 id。
     *
     * <p>偏移分页（limit/offset）在有人发新帖时会漏行或重复，游标只认「比这个 id 更小」，不会漂。
     *
     * @param tagPattern 空串表示不按标签过滤
     * @param afterId    首页传 {@link Long#MAX_VALUE}
     */
    @Query("""
            select p from Post p
            where p.status = 'VISIBLE'
              and (:tagPattern = '' or concat(',', concat(p.tags, ',')) like :tagPattern escape '!')
              and p.id < :afterId
            order by p.id desc
            """)
    List<Post> pageLatest(@Param("tagPattern") String tagPattern,
                          @Param("afterId") long afterId,
                          Pageable pageable);

    /**
     * 热门一页：游标是「上一页最后一行的 (hot_score, id)」。
     *
     * <p>必须带 id 兜底：热度分是浮点数，同分是常态（同一秒发布、互动数相同），
     * 只按分数切游标会在同分边界上反复取到同一行。首页传 {@code afterScore = MAX_VALUE}。
     */
    @Query("""
            select p from Post p
            where p.status = 'VISIBLE'
              and (:tagPattern = '' or concat(',', concat(p.tags, ',')) like :tagPattern escape '!')
              and (p.hotScore < :afterScore or (p.hotScore = :afterScore and p.id < :afterId))
            order by p.hotScore desc, p.id desc
            """)
    List<Post> pageHot(@Param("tagPattern") String tagPattern,
                       @Param("afterScore") double afterScore,
                       @Param("afterId") long afterId,
                       Pageable pageable);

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

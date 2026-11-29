package com.campus.bounty.search.dto;

import com.campus.bounty.community.Post;

/**
 * 社区命中项与它的相关度。
 *
 * <p>相关度必须由数据库算出来并带回：翻页游标要记「上一行在第几档」，
 * 如果前端或 Java 层用 {@code contains} 重新判断，大小写与排序规则一旦和 SQL 不一致，
 * 游标就会漏掉或重复行——那正是分页最不该出现的错误。
 */
public record PostHit(Post post, int rank) {
}

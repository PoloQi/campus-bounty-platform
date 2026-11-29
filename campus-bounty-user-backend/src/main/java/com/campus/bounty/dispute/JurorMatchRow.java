package com.campus.bounty.dispute;

/**
 * 批量统计的通用行：某评审员在某个口径下的计数。
 *
 * <p>擅长度（同分类 / 同事由）与近 30 天活跃度都用这一行承载，
 * 三条聚合查询各返回一组，避免为每个人单独发一次 count。
 */
public record JurorMatchRow(Long jurorId, long total) {
}

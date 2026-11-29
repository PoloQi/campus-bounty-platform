package com.campus.bounty.trade.dto;

/**
 * 大厅分类计数。
 *
 * <p>单独一条聚合查询，替代前端「再拉一次全量自己数」——那个做法在大厅分页后
 * 会把「当前页」当成「全部」，分类数字会随着翻页变小。
 */
public record HallFacetView(String category, long count) {
}

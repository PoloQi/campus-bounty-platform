package com.campus.bounty.community.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 一页信息流。
 *
 * <p>刻意不用 Spring Data 的 {@code Page}：它的 JSON 里带 {@code pageable}、
 * {@code sort}、{@code totalPages} 一大坨前端用不到的东西，而且 {@code totalElements}
 * 要额外一次 count 查询——游标分页的价值恰恰是不需要 total。
 *
 * @param nextCursor 不透明字符串，前端原样回传即可；{@code null} 表示没有下一页
 */
@Data
@AllArgsConstructor
public class PostPage {
    private List<PostResp> items;
    private String nextCursor;
    private boolean hasMore;
}

package com.campus.bounty.search;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.search.dto.SearchPageView;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全站搜索。
 *
 * <p>响应从「两个裸数组」变成了「两个分页组」：<b>旧形状无法限制单次返回量</b>，
 * 而这正是 S7 要修的问题。调用方只有站内搜索页，随本次一起改。
 */
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
public class SearchController {
    private final SearchService searchService;

    @GetMapping
    public ApiResponse<SearchPageView> search(
            @RequestParam String keyword,
            @RequestParam(required = false, defaultValue = "relevance") String sort,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String cursorPosts,
            @RequestParam(required = false) String cursorTradePosts) {
        return ApiResponse.ok(searchService.search(keyword, sort, size, cursorPosts, cursorTradePosts));
    }
}

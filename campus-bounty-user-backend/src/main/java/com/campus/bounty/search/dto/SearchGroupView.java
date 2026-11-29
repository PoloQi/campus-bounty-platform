package com.campus.bounty.search.dto;

import java.util.List;

/**
 * 搜索的一组结果。
 *
 * <p>{@code nextCursor} 为空表示这组到底了。两组各自独立翻页：
 * 社区帖和交易帖的数据量差得很远，绑在一起翻会让少的那边每页都空。
 */
public record SearchGroupView<T>(List<T> items, String nextCursor, boolean hasMore) {
    public static <T> SearchGroupView<T> empty() {
        return new SearchGroupView<>(List.of(), null, false);
    }
}

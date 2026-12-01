package com.campus.bounty.community;

/**
 * 信息流排序方式。
 *
 * <p>只有两档是刻意的：再多一档（比如「关注」）就需要关注关系表，
 * 而当前的断点不是「排序不够多」，是「只有一档，旧帖永远沉底」。
 */
public enum FeedSort {
    LATEST,
    HOT;

    public static FeedSort of(String raw) {
        if (raw != null && "hot".equalsIgnoreCase(raw.trim())) {
            return HOT;
        }
        return LATEST;
    }
}

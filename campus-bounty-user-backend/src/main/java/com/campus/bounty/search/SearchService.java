package com.campus.bounty.search;

import com.campus.bounty.common.BizException;
import com.campus.bounty.common.LikePattern;
import com.campus.bounty.community.Post;
import com.campus.bounty.community.PostRepository;
import com.campus.bounty.search.dto.PostHit;
import com.campus.bounty.search.dto.SearchGroupView;
import com.campus.bounty.search.dto.SearchPageView;
import com.campus.bounty.search.dto.TradePostHit;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 全站搜索。
 *
 * <p>S7 之前这里把全部可见帖子读进 JVM 再 {@code contains}，
 * 一次搜索的内存开销与帖子总数成正比——数据一多换不来「快」，只换来「数据库没事、应用先崩」。
 * 现在过滤与排序都下沉到 SQL，应用侧只拿 {@code size+1} 行。
 *
 * <p>关键词为空<b>不</b>执行任何查询：空关键词的语义是「没有搜索」，
 * 不是「匹配全部」，否则打开搜索页就等于全表扫描。
 */
@Service
@RequiredArgsConstructor
public class SearchService {
    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 50;

    private final PostRepository postRepository;
    private final TradePostRepository tradePostRepository;

    public SearchPageView search(String keyword) {
        return search(keyword, null, null, null, null);
    }

    public SearchPageView search(String keyword, String sort, Integer size,
                                 String cursorPosts, String cursorTradePosts) {
        String normalized = keyword == null ? "" : keyword.trim();
        int pageSize = size == null ? DEFAULT_SIZE : Math.min(Math.max(size, 1), MAX_SIZE);
        if (normalized.isEmpty()) {
            return new SearchPageView("", true, SearchGroupView.empty(), SearchGroupView.empty());
        }
        String pattern = LikePattern.contains(normalized);
        boolean byTime = "time".equals(sort);
        Position postPosition = Position.of(cursorPosts);
        Position tradePosition = Position.of(cursorTradePosts);
        LocalDateTime now = LocalDateTime.now();

        return new SearchPageView(normalized, false,
                postGroup(pattern, byTime, pageSize, postPosition),
                tradeGroup(pattern, byTime, pageSize, tradePosition, now));
    }

    private SearchGroupView<Post> postGroup(String pattern, boolean byTime, int pageSize, Position position) {
        if (byTime) {
            List<Post> rows = postRepository.searchRecent(pattern, position.id(),
                    PageRequest.of(0, pageSize + 1));
            boolean hasMore = rows.size() > pageSize;
            List<Post> items = List.copyOf(hasMore ? rows.subList(0, pageSize) : rows);
            String next = hasMore && !items.isEmpty()
                    ? Position.encode(0, items.get(items.size() - 1).getId()) : null;
            return new SearchGroupView<>(items, next, hasMore);
        }
        List<PostHit> rows = postRepository.searchRelevance(pattern, position.rank(), position.id(),
                PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<PostHit> kept = hasMore ? rows.subList(0, pageSize) : rows;
        String next = hasMore && !kept.isEmpty()
                ? Position.encode(kept.get(kept.size() - 1).rank(),
                        kept.get(kept.size() - 1).post().getId()) : null;
        return new SearchGroupView<>(kept.stream().map(PostHit::post).toList(), next, hasMore);
    }

    private SearchGroupView<TradePost> tradeGroup(String pattern, boolean byTime, int pageSize,
                                                 Position position, LocalDateTime now) {
        if (byTime) {
            List<TradePost> rows = tradePostRepository.searchRecent(pattern, now, position.id(),
                    PageRequest.of(0, pageSize + 1));
            boolean hasMore = rows.size() > pageSize;
            List<TradePost> items = List.copyOf(hasMore ? rows.subList(0, pageSize) : rows);
            String next = hasMore && !items.isEmpty()
                    ? Position.encode(0, items.get(items.size() - 1).getId()) : null;
            return new SearchGroupView<>(items, next, hasMore);
        }
        List<TradePostHit> rows = tradePostRepository.searchRelevance(pattern, now, position.rank(),
                position.id(), PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<TradePostHit> kept = hasMore ? rows.subList(0, pageSize) : rows;
        String next = hasMore && !kept.isEmpty()
                ? Position.encode(kept.get(kept.size() - 1).rank(),
                        kept.get(kept.size() - 1).post().getId()) : null;
        return new SearchGroupView<>(kept.stream().map(TradePostHit::post).toList(), next, hasMore);
    }

    /** 游标只需要「上一行在第几档 + 它的 id」；空游标用 -1 表示从第一行开始 */
    private record Position(int rank, long id) {
        private static final Position FIRST = new Position(-1, -1);

        static Position of(String raw) {
            if (raw == null || raw.isBlank()) {
                return FIRST;
            }
            int colon = raw.indexOf(':');
            if (colon <= 0) {
                throw new BizException("搜索游标无效，请重新搜索");
            }
            try {
                return new Position(Integer.parseInt(raw.substring(0, colon)),
                        Long.parseLong(raw.substring(colon + 1)));
            } catch (NumberFormatException malformed) {
                throw new BizException("搜索游标无效，请重新搜索");
            }
        }

        static String encode(int rank, long id) {
            return rank + ":" + id;
        }
    }
}

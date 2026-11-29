package com.campus.bounty.subscription;

import com.campus.bounty.trade.TradePost;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 订阅匹配规则。
 *
 * <p>不做中文分词（D-7）：本迭代只承诺「关键词出现在标题或描述里」，
 * 不承诺「跑腿」能命中「帮我取快递」。承诺做不到的事，用户第一次搜不到就会卸载。
 *
 * <p>匹配在内存里做：一次发布最多命中几十条订阅，逐条查库反而是 N+1。
 */
@Component
public class SubscriptionMatcher {
    public boolean matches(BountySubscription subscription, TradePost post) {
        if (post == null || subscription == null) {
            return false;
        }
        // 定向邀请只给一个人，对其他人而言这条帖子不存在
        if (post.getInvitedSellerId() != null) {
            return false;
        }
        if (subscription.getUserId().equals(post.getPublisherId())) {
            return false;
        }
        String category = subscription.getCategory();
        if (category != null && !category.isBlank() && !category.trim().equals(post.getCategory())) {
            return false;
        }
        if (subscription.getMinAmount() != null
                && (post.getPrice() == null || post.getPrice().compareTo(subscription.getMinAmount()) < 0)) {
            return false;
        }
        String keyword = subscription.getKeyword();
        if (keyword != null && !keyword.isBlank()) {
            String needle = keyword.trim().toLowerCase(Locale.ROOT);
            String haystack = ((post.getTitle() == null ? "" : post.getTitle()) + " "
                    + (post.getDescription() == null ? "" : post.getDescription())).toLowerCase(Locale.ROOT);
            return haystack.contains(needle);
        }
        return true;
    }
}

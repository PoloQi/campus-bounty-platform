package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TradePostService {
    private final TradePostRepository postRepository;
    private final TradeOrderRepository orderRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final CreditProperties creditProperties;
    private final FulfilService fulfilService;

    /**
     * 发布额度闸门。拒绝文案带上分数与上限——「你不许发」和「你现在的分数只许发 50 元以内」
     * 是两种完全不同的体验，后者才知道自己做够了能解锁什么。
     */
    private void requirePublishAllowed(Long publisherId, BigDecimal price) {
        FulfilService.Summary entitlement = fulfilService.summaryOf(publisherId);
        if (entitlement.tier().canPublish(price)) {
            return;
        }
        String points = entitlement.fulfilPoints() == null ? "12.0" : entitlement.fulfilPoints().toPlainString();
        throw new BizException("当前履约分 " + points + " 分，单笔发布金额上限 "
                + entitlement.tier().publishCap().toPlainString() + " 元");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradePost publish(Long publisherId, PublishReq request) {
        return publish(publisherId, request, UUID.randomUUID());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradePost publish(Long publisherId, PublishReq request, UUID requestId) {
        // A publisher row exists before the first attempt and serializes concurrent retries.
        userRepository.findByIdForUpdate(publisherId).orElseThrow(() -> new BizException("用户不存在"));
        String publishRequestId = requestId.toString();
        var existing = postRepository.findByPublisherIdAndPublishRequestId(publisherId, publishRequestId);
        if (existing.isPresent()) {
            return existing.get();
        }
        LocalDateTime deadline = request.getDeadline();
        if (deadline == null || !deadline.isAfter(BountyDeadline.now())) {
            throw new BizException("接单截止时间必须晚于当前时间");
        }
        requirePublishAllowed(publisherId, request.getPrice());
        TradePost post = new TradePost();
        post.setPublisherId(publisherId);
        post.setPublishRequestId(publishRequestId);
        post.setType(PostType.BOUNTY);
        post.setTitle(request.getTitle());
        post.setDescription(request.getDescription());
        post.setImages(request.getImages());
        post.setPrice(request.getPrice());
        post.setCategory(request.getCategory());
        post.setDeadline(deadline);
        postRepository.save(post);

        TradeOrder order = new TradeOrder();
        order.setPostId(post.getId());
        order.setBuyerId(publisherId);
        order.setAmount(request.getPrice());
        order.setStatus(OrderStatus.PENDING);
        // 悬赏的约定完成时间从帖子截止时刻起算；没有 deadline 的帖子不产生该基准，
        // 宁缺毋滥——凭空造一个期限会让「按时」变成平台说了算
        order.setDueAt(deadline == null ? null
                : deadline.plusHours(creditProperties.getBountyDueHours()));
        orderRepository.save(order);

        walletService.freeze(publisherId, request.getPrice(), order.getId());
        return post;
    }

    @Transactional
    public TradePost publishService(Long publisherId, ServicePublishReq request) {
        requirePublishAllowed(publisherId, request.getPrice());
        TradePost post = new TradePost();
        post.setPublisherId(publisherId);
        post.setType(PostType.SERVICE);
        post.setTitle(request.getTitle());
        post.setDescription(request.getDescription());
        post.setImages(request.getImages());
        post.setPrice(request.getPrice());
        post.setCategory(request.getCategory());
        post.setStatus(PostStatus.OPEN);
        return postRepository.save(post);
    }

    /**
     * 无 sort 参数的重载<b>保持 S6 之前的纯时间序</b>。
     *
     * <p>「按信用分档」是 HTTP 大厅入口显式选择的行为（controller 传 sort=rank），
     * 不是所有调用者的默认期望。让重载悄悄改排序，等于把信用权重塞进全站搜索与首页，
     * 而那里的语义是相关性优先。
     */
    public List<TradePost> hall(PostType type, String category, String keyword) {
        return hall(type, category, keyword, "time");
    }

    /**
     * @param sort {@code rank} 按履约分分档前置（默认）；{@code time} 退回纯时间倒序。
     *             留着 time 不只是为了兼容：答辩时要现场对比「同一个列表换账号顺序变了」，
     *             没有退路就看不出差别。
     */
    public List<TradePost> hall(PostType type, String category, String keyword, String sort) {
        String normalizedKeyword = keyword == null || keyword.isBlank() ? null : keyword;
        if (!"rank".equals(sort == null ? "rank" : sort)) {
            return postRepository.search(type, category, normalizedKeyword);
        }
        return postRepository.searchRanked(type, category, normalizedKeyword, BountyDeadline.now(), true);
    }

    public PostView detail(Long id) {
        TradePost post = postRepository.findById(id)
                .orElseThrow(() -> new BizException("悬赏不存在"));
        TradeOrder order = post.getType() == PostType.BOUNTY
                ? orderRepository.findByPostId(id).orElse(null)
                : null;
        return new PostView(post, order);
    }

    public List<TradePost> hallMine(Long publisherId) {
        return postRepository.findByPublisherIdOrderByIdDesc(publisherId);
    }
}

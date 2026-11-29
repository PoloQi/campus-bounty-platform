package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.common.LikePattern;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.subscription.SubscriptionService;
import com.campus.bounty.trade.dto.HallFacetView;
import com.campus.bounty.trade.dto.HallPageView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class TradePostService {
    /** 大厅单页默认与上限。上限不是性能参数，是「别一次把全站塞进浏览器」的产品约束 */
    static final int DEFAULT_PAGE_SIZE = 12;
    static final int MAX_PAGE_SIZE = 50;

    private final TradePostRepository postRepository;
    private final TradeOrderRepository orderRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final CreditProperties creditProperties;
    private final FulfilService fulfilService;
    private final NotificationService notificationService;
    private final UserCreditRepository creditRepository;
    private final SubscriptionService subscriptionService;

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
        TradePost post = buildBounty(publisherId, request, publishRequestId, null);
        notifySubscribers(post);
        return post;
    }

    /**
     * 定向邀请：复用公开悬赏的建帖、建 PENDING 订单与冻结链路，
     * 只多一个「仅他能接」标记和一条通知。
     *
     * <p>先查幂等再预检：同一 Idempotency-Key 重放时，即使被邀请人此刻资格变了，
     * 也应返回第一次创建的结果，而不是把一个已完成的发布变成一次新失败。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradePost publishInvite(Long inviterId, InviteReq request, UUID requestId) {
        userRepository.findByIdForUpdate(inviterId).orElseThrow(() -> new BizException("用户不存在"));
        String publishRequestId = requestId.toString();
        var existing = postRepository.findByPublisherIdAndPublishRequestId(inviterId, publishRequestId);
        if (existing.isPresent()) {
            return existing.get();
        }
        User invitee = requireInvitee(inviterId, request.getInviteeId(), request.getPrice());
        TradePost post = buildBounty(inviterId, request, publishRequestId, invitee.getId());
        notificationService.push(invitee.getId(), NotificationTypes.BOUNTY_INVITE,
                "「" + displayName(userRepository.findById(inviterId).orElse(null)) + "」邀请你接下悬赏「"
                        + post.getTitle() + "」", post.getId());
        return post;
    }

    private TradePost buildBounty(Long publisherId, PublishReq request, String publishRequestId,
                                  Long invitedSellerId) {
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
        post.setAddress(normalizeAddress(request.getAddress()));
        post.setInvitedSellerId(invitedSellerId);
        post.setDeadline(deadline);
        postRepository.save(post);

        TradeOrder order = new TradeOrder();
        order.setPostId(post.getId());
        order.setBuyerId(publisherId);
        order.setAmount(request.getPrice());
        order.setStatus(OrderStatus.PENDING);
        // 悬赏的约定完成时间从帖子截止时刻起算；没有 deadline 的帖子不产生该基准，
        // 宁缺毋滥——凭空造一个期限会让「按时」变成平台说了算
        order.setDueAt(deadline.plusHours(creditProperties.getBountyDueHours()));
        orderRepository.save(order);

        walletService.freeze(publisherId, request.getPrice(), order.getId());
        return post;
    }

    /** 邀请前预检，避免冻结一笔「接了必被拒」的钱；接单时仍会再走一次完整闸门 */
    private User requireInvitee(Long inviterId, Long inviteeId, BigDecimal price) {
        if (inviteeId == null || inviterId.equals(inviteeId)) {
            throw new BizException("不能邀请自己接单");
        }
        User invitee = userRepository.findById(inviteeId)
                .orElseThrow(() -> new BizException("被邀请人不存在"));
        if (!"ACTIVE".equals(invitee.getStatus()) || !"STUDENT".equals(invitee.getRole())) {
            throw new BizException("该用户当前不可被邀请");
        }
        FulfilService.Summary summary = fulfilService.summaryOf(inviteeId);
        long active = orderRepository.countActiveAsSeller(inviteeId);
        if (!summary.tier().canAccept((int) active, price)) {
            // 不写对方具体分数：被邀请人的信用明细不该在别人的发布流程里泄露
            throw new BizException("对方当前履约等级无法承接该赏金");
        }
        return invitee;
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
        TradePost saved = postRepository.save(post);
        notifySubscribers(saved);
        return saved;
    }

    /**
     * 新单订阅匹配。
     *
     * <p>不放在 {@code buildBounty} 里：那条路径同时服务于定向邀请，
     * 而定向邀请只对一个人有意义，不该触发任何订阅推送。
     *
     * <p>整体吞掉异常：赏金此时已经冻结、订单已经建立，
     * 让「匹配订阅」这种附加能力把一次成功发布回滚掉，是把配角当主角。
     */
    private void notifySubscribers(TradePost post) {
        try {
            subscriptionService.onPublished(post);
        } catch (RuntimeException error) {
            log.warn("Subscription match failed for post {}", post.getId(), error);
        }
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

    /**
     * 大厅分页。旧的 {@link #hall} 保留给首页、测试与管理脚本——它们按数组消费，
     * 换成分页对象等于把所有调用方一起改掉，而这个迭代不碰首页。
     */
    public HallPageView hallPage(PostType type, String category, String keyword, BigDecimal minPrice,
                                 BigDecimal maxPrice, String sort, String cursor, Integer size) {
        String normalizedSort = "time".equals(sort) ? "time" : "rank";
        String normalizedCategory = blankToNull(category);
        String normalizedKeyword = blankToNull(keyword);
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String fingerprint = HallCursor.fingerprint(type, normalizedCategory, normalizedKeyword,
                minPrice, maxPrice, normalizedSort);
        String pattern = LikePattern.contains(normalizedKeyword);
        LocalDateTime now = BountyDeadline.now();

        HallCursor position;
        if (cursor == null || cursor.isBlank()) {
            position = HallCursor.first(normalizedSort, postRepository.maxPostId(), tierEpochMillis(), fingerprint);
        } else {
            position = HallCursor.decode(cursor);
            position.requireCompatible(normalizedSort, fingerprint);
            if (position.tierEpochMillis() != tierEpochMillis()) {
                // 档位在翻页途中真的变了：静默继续会重复或漏项，明说比装作没事好
                throw new BizException("排序已更新，请重新翻页");
            }
        }

        boolean ranked = !"time".equals(normalizedSort);
        List<TradePost> rows = ranked
                ? postRepository.searchRankedPage(type, normalizedCategory, pattern, minPrice, maxPrice, now,
                        true, position.snapshotMaxId(), position.tier(), position.id(),
                        PageRequest.of(0, pageSize + 1))
                : postRepository.searchTimePage(type, normalizedCategory, pattern, minPrice, maxPrice, now,
                        position.snapshotMaxId(), position.id(), PageRequest.of(0, pageSize + 1));

        boolean hasMore = rows.size() > pageSize;
        List<TradePost> items = List.copyOf(hasMore ? rows.subList(0, pageSize) : rows);
        String nextCursor = null;
        if (hasMore && !items.isEmpty()) {
            TradePost last = items.get(items.size() - 1);
            nextCursor = new HallCursor(normalizedSort, ranked ? tierOf(last.getPublisherId()) : 0,
                    last.getId(), position.snapshotMaxId(), position.tierEpochMillis(), fingerprint).encode();
        }
        return new HallPageView(items, nextCursor, hasMore);
    }

    /** 分类计数。快照上界与分页一致，避免「列表少一条、计数多一条」 */
    public List<HallFacetView> facets(PostType type, String keyword, BigDecimal minPrice, BigDecimal maxPrice) {
        return postRepository.facets(type, LikePattern.contains(blankToNull(keyword)), minPrice, maxPrice,
                BountyDeadline.now(), postRepository.maxPostId());
    }

    /** 档位编号与 {@code searchRankedPage} 里的 CASE 必须一一对应 */
    private int tierOf(Long publisherId) {
        BigDecimal points = creditRepository.findByUserId(publisherId)
                .map(com.campus.bounty.credit.UserCredit::getFulfilPoints)
                .orElse(null);
        BigDecimal value = points == null ? new BigDecimal("12.0") : points;
        if (value.compareTo(new BigDecimal("10.0")) >= 0) {
            return 0;
        }
        if (value.compareTo(new BigDecimal("6.0")) >= 0) {
            return 1;
        }
        return value.compareTo(new BigDecimal("3.0")) >= 0 ? 2 : 3;
    }

    private long tierEpochMillis() {
        LocalDateTime last = creditRepository.maxUpdatedAt();
        return last == null ? 0L : last.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public PostView detail(Long id) {        TradePost post = postRepository.findById(id)
                .orElseThrow(() -> new BizException("悬赏不存在"));
        TradeOrder order = post.getType() == PostType.BOUNTY
                ? orderRepository.findByPostId(id).orElse(null)
                : null;
        return new PostView(post, order);
    }

    /**
     * 定向帖只对发布者与被邀请人开放。公开帖维持原样。
     *
     * <p>不展示不等于不存在：这里返回的是「不存在或未开放」，而不是断言它一定存在——
     * 定向邀请的收件人之外，不该能从直链确认「这个 id 被谁占用了」。
     */
    public PostView detailForViewer(Long id, Long viewerId) {
        PostView view = detail(id);
        Long invited = view.getPost().getInvitedSellerId();
        if (invited != null && !invited.equals(viewerId)
                && !view.getPost().getPublisherId().equals(viewerId)) {
            throw new BizException("悬赏不存在或未向你开放");
        }
        return view;
    }

    public List<TradePost> hallMine(Long publisherId) {
        return postRepository.findByPublisherIdOrderByIdDesc(publisherId);
    }

    /** 我收到的定向邀请。包含已接、已截止的历史，由状态字段区分。 */
    public List<InviteView> invitesFor(Long inviteeId) {
        List<TradePost> posts = postRepository.findByInvitedSellerIdOrderByIdDesc(inviteeId);
        if (posts.isEmpty()) {
            return List.of();
        }
        Map<Long, TradeOrder> orders = orderRepository.findByPostIdIn(
                        posts.stream().map(TradePost::getId).toList())
                .stream()
                .collect(Collectors.toMap(TradeOrder::getPostId, Function.identity(), (first, second) -> first));
        Map<Long, User> publishers = userRepository.findAllById(
                        posts.stream().map(TradePost::getPublisherId).distinct().toList())
                .stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return posts.stream().map(post -> {
            TradeOrder order = orders.get(post.getId());
            return new InviteView(post.getId(), order == null ? null : order.getId(),
                    post.getPublisherId(), displayName(publishers.get(post.getPublisherId())),
                    post.getTitle(), post.getPrice(), post.getCategory(), post.getDeadline(),
                    post.getStatus().name(), order == null ? null : order.getStatus().name(),
                    post.getCreatedAt());
        }).toList();
    }

    /** 昵称缺失时用中性标签，不回退 username（可能是学号） */
    private String displayName(User user) {
        if (user == null || user.getNickname() == null || user.getNickname().isBlank()) {
            return user == null ? "同学" : "同学 #" + user.getId();
        }
        return user.getNickname();
    }

    /** 地址是选填的自由文本：去首尾空白，空白视为未填。 */
    private String normalizeAddress(String address) {
        return address == null || address.isBlank() ? null : address.trim();
    }
}

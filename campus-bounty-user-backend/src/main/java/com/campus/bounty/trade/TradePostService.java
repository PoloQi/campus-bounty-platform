package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.common.LikePattern;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.provider.ServiceProviderService;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.subscription.SubscriptionService;
import com.campus.bounty.trade.dto.HallFacetView;
import com.campus.bounty.trade.dto.HallPageView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.trade.dto.UpdatePostReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.AbstractPageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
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
    /** 页码直跳的上限：正常校园数据到不了这里，只为挡住离谱的大 offset */
    static final int MAX_JUMP_PAGE = 200;

    private final TradePostRepository postRepository;
    private final TradeOrderRepository orderRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final CreditProperties creditProperties;
    private final FulfilService fulfilService;
    private final NotificationService notificationService;
    private final UserCreditRepository creditRepository;
    private final SubscriptionService subscriptionService;
    private final InviteService inviteService;
    private final ServiceProviderService providerService;
    private final ServiceSlotService slotService;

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
        // 资格预检之后才查屏蔽与配额：先说「他接不了」，再说「你今天发太多了」，
        // 顺序反了会让发布者以为是配额问题，反复重试
        inviteService.assertCanInvite(inviterId, invitee.getId());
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
        post.setCategory(TradeCategories.require(request.getCategory()));
        post.setAddress(normalizeAddress(request.getAddress()));
        post.setInvitedSellerId(invitedSellerId);
        post.setDeadline(deadline);
        if (invitedSellerId != null) {
            // 邀请与帖子同时诞生：状态与有效期都落库，过期调度才有判据
            post.setInviteStatus(InviteStatus.PENDING);
            post.setInviteExpireAt(deadline);
        }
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

    /**
     * 挂牌一项技能服务。
     *
     * <p>两道闸门顺序固定：<b>先看身份，再看额度</b>。没有服务者资格的人，无论履约分多高都发不了服务；
     * 反过来先报「金额上限」会让他以为自己只是赏金填大了，改完金额再提交一次，仍然失败。
     *
     * <p>发布成功不等于能卖：还需要补至少一个档期。这个提示交给前端在详情页展示，
     * 不在这里自动生成一个占位档期——凭空造一个时间，等于替服务者承诺了他没空的两个小时。
     */
    @Transactional
    public TradePost publishService(Long publisherId, ServicePublishReq request) {
        providerService.requireApproved(publisherId);
        requirePublishAllowed(publisherId, request.getPrice());
        TradePost post = new TradePost();
        post.setPublisherId(publisherId);
        post.setType(PostType.SERVICE);
        post.setTitle(request.getTitle());
        post.setDescription(request.getDescription());
        post.setImages(request.getImages());
        post.setPrice(request.getPrice());
        post.setCategory(TradeCategories.require(request.getCategory()));
        // 不传按预约固定价：老客户端只认识这一种，缺省不能变成别的方式
        post.setBillingMode(request.getBillingMode() == null
                ? ServiceBillingMode.FIXED_SLOT : request.getBillingMode());
        post.setStatus(PostStatus.OPEN);
        TradePost saved = postRepository.save(post);
        notifySubscribers(saved);
        return saved;
    }

    /**
     * 发布者修改交易帖。只允许在悬赏仍无人接单（订单 PENDING 且无卖家、帖子 OPEN）时修改；
     * 服务只要仍在架即可修改，已有订单按原金额独立结算。
     *
     * <p>锁顺序与接单一致：先锁订单、再锁帖子。否则编辑和接单交错时，
     * 编辑可能拿着旧快照把订单从 IN_PROGRESS 改回 PENDING，等于凭空撤回一次接单。
     *
     * <p>悬赏修改金额按差额调整托管：提高补冻、降低解冻。先完成资金校验再落字段，
     * 余额不足时整个事务回滚，帖子与订单都保持原值。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PostView update(Long postId, Long publisherId, UpdatePostReq request) {
        // 只读类型标量辨型，不预先加载实体：悬赏必须先锁订单再锁帖子，
        // 而先加载实体会让随后的加锁查询不刷新状态，校验读到加锁前的旧值
        PostType type = postRepository.findTypeById(postId)
                .orElseThrow(() -> new BizException("交易帖不存在"));
        TradeOrder order = type == PostType.BOUNTY
                ? orderRepository.findByPostIdForUpdate(postId)
                        .orElseThrow(() -> new BizException("悬赏订单不存在"))
                : null;
        TradePost post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new BizException("交易帖不存在"));
        if (!post.getPublisherId().equals(publisherId)) {
            throw new BizException("只有发布者可以修改");
        }
        String category = TradeCategories.require(request.getCategory());

        if (post.getType() == PostType.BOUNTY) {
            if (!isPendingBounty(order, post)) {
                throw new BizException("已有接单、已取消或已结束的悬赏不能修改");
            }
            LocalDateTime deadline = request.getDeadline();
            if (deadline == null || !deadline.isAfter(BountyDeadline.now())) {
                throw new BizException("接单截止时间必须晚于当前时间");
            }
            requirePublishAllowed(publisherId, request.getPrice());
            adjustEscrow(publisherId, order, request.getPrice());
            order.setAmount(request.getPrice());
            // 约定完成时间以新的接单截止时刻重算，与发布口径一致；
            // 否则改了截止时间，接单者仍按旧基准被判是否超时
            order.setDueAt(deadline.plusHours(creditProperties.getBountyDueHours()));
            order.setUpdatedAt(LocalDateTime.now());
            orderRepository.save(order);
            post.setDeadline(deadline);
            // 邀请有效期跟随接单截止后移，避免「帖子还能接、邀请已过期」
            if (post.getInviteStatus() == InviteStatus.PENDING) {
                post.setInviteExpireAt(deadline);
            }
            post.setAddress(normalizeAddress(request.getAddress()));
        } else {
            if (post.getStatus() != PostStatus.OPEN) {
                throw new BizException("已下架的服务不能修改");
            }
            // 发布时的资格闸门不覆盖编辑：被暂停的人不能靠改价继续维持「可买」的表象
            if (providerService.approvedOf(publisherId).isEmpty()) {
                throw new BizException("服务者资格当前不可用，暂时无法编辑该服务");
            }
            requirePublishAllowed(publisherId, request.getPrice());
            applyBillingModeChange(post, request.getBillingMode(), request.getPrice());
        }

        post.setTitle(request.getTitle());
        post.setDescription(request.getDescription());
        post.setImages(request.getImages());
        post.setPrice(request.getPrice());
        post.setCategory(category);
        postRepository.save(post);
        return new PostView(post, order);
    }

    /**
     * 切换成交方式：不排档期的卖法要收起旧档期，按时长计价要按新单价重算已有档期。
     *
     * <p>{@code requested == null} 表示「保持原样」——老客户端不认这个字段，
     * 把它当成「改成默认值」会让一次普通的改价把直购服务悄悄改成预约制。
     */
    private void applyBillingModeChange(TradePost post, ServiceBillingMode requested, BigDecimal price) {
        ServiceBillingMode target = requested == null ? ServiceBillingMode.of(post) : requested;
        if (!target.usesSlots()) {
            // 直购与按件都没有档期可卖：留着 OPEN 档期会让买家看到永远买不到的时段
            slotService.closeOpenSlotsForPost(post.getId());
        } else if (target == ServiceBillingMode.HOURLY_SLOT) {
            // 切成按小时计价后，每条在售档期的金额都会变：任何一条超过上限，
            // 这次编辑就整体拒绝，而不是留下一批「点进去才发现买不了」的时段
            slotService.assertOpenSlotsWithinHourlyCap(post.getId(), price);
        }
        post.setBillingMode(target);
    }

    /** 悬赏可编辑的前提：没被接单、也没被取消或结束 */
    private boolean isPendingBounty(TradeOrder order, TradePost post) {
        return order != null && order.getStatus() == OrderStatus.PENDING && order.getSellerId() == null
                && post.getType() == PostType.BOUNTY && post.getStatus() == PostStatus.OPEN;
    }

    /** 多退少补：提高赏金补冻差额，降低赏金解冻差额；金额不变时不动钱包 */
    private void adjustEscrow(Long publisherId, TradeOrder order, BigDecimal newPrice) {
        int comparison = newPrice.compareTo(order.getAmount());
        if (comparison > 0) {
            walletService.freeze(publisherId, newPrice.subtract(order.getAmount()), order.getId(),
                    "修改悬赏金额，补冻差额");
        } else if (comparison < 0) {
            walletService.unfreeze(publisherId, order.getAmount().subtract(newPrice), order.getId(),
                    "修改悬赏金额，退回差额");
        }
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
        return hallPage(type, category, keyword, minPrice, maxPrice, sort, cursor, size, 1);
    }

    /**
     * 带「按页码直跳」的大厅分页。
     *
     * <p>顺序翻页仍然只认 cursor；只有 cursor 为空时 {@code page} 才生效，
     * 用 offset 跳过前 (page-1) 页。offset 在 keyset 里是降级路径：跳页瞬间
     * 若有人接单，可能偏移一行——但用户点「第 3 页」要的是确定的页码而不是
     * 快照一致性，这个取舍是直跳语义本身，注释说明即可，不值得再发一次 count。
     */
    public HallPageView hallPage(PostType type, String category, String keyword, BigDecimal minPrice,
                                 BigDecimal maxPrice, String sort, String cursor, Integer size, Integer page) {
        String normalizedSort = "time".equals(sort) ? "time" : "rank";
        String normalizedCategory = blankToNull(category);
        String normalizedKeyword = blankToNull(keyword);
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String fingerprint = HallCursor.fingerprint(type, normalizedCategory, normalizedKeyword,
                minPrice, maxPrice, normalizedSort);
        String pattern = LikePattern.contains(normalizedKeyword);
        LocalDateTime now = BountyDeadline.now();

        HallCursor position;
        int offset = 0;
        if (cursor == null || cursor.isBlank()) {
            position = HallCursor.first(normalizedSort, postRepository.maxPostId(), tierEpochMillis(), fingerprint);
            // 直跳页码：上限挡住恶意的大 offset，页码越界时自然返回空页
            int jumpPage = Math.min(Math.max(page == null ? 1 : page, 1), MAX_JUMP_PAGE);
            offset = (jumpPage - 1) * pageSize;
        } else {
            position = HallCursor.decode(cursor);
            position.requireCompatible(normalizedSort, fingerprint);
            if (position.tierEpochMillis() != tierEpochMillis()) {
                // 档位在翻页途中真的变了：静默继续会重复或漏项，明说比装作没事好
                throw new BizException("排序已更新，请重新翻页");
            }
        }

        boolean ranked = !"time".equals(normalizedSort);
        Pageable request = offsetPageable(offset, pageSize + 1);
        List<TradePost> rows = ranked
                ? postRepository.searchRankedPage(type, normalizedCategory, pattern, minPrice, maxPrice, now,
                        true, position.snapshotMaxId(), position.tier(), position.id(), request)
                : postRepository.searchTimePage(type, normalizedCategory, pattern, minPrice, maxPrice, now,
                        position.snapshotMaxId(), position.id(), request);

        boolean hasMore = rows.size() > pageSize;
        List<TradePost> items = List.copyOf(hasMore ? rows.subList(0, pageSize) : rows);
        String nextCursor = null;
        if (hasMore && !items.isEmpty()) {
            TradePost last = items.get(items.size() - 1);
            nextCursor = new HallCursor(normalizedSort, ranked ? tierOf(last.getPublisherId()) : 0,
                    last.getId(), position.snapshotMaxId(), position.tierEpochMillis(), fingerprint).encode();
        }
        if (type == PostType.SERVICE && !items.isEmpty()) {
            // 服务卡片要的「认证徽标 + 最近可约」一次带够：一页 12 张卡各查两次，
            // 既慢又会出现「有的卡先亮徽标、有的卡后亮」的跳动
            List<Long> postIds = items.stream().map(TradePost::getId).toList();
            List<Long> publisherIds = items.stream().map(TradePost::getPublisherId).distinct().toList();
            return new HallPageView(items, nextCursor, hasMore,
                    providerService.summariesOf(publisherIds), slotService.nextSlotByPost(postIds));
        }
        return new HallPageView(items, nextCursor, hasMore);
    }

    /**
     * 带精确 offset 的分页请求。
     *
     * <p>{@code PageRequest.of(page, size)} 的第一个参数是「第几页」，内部 offset = 页码 × 每页条数；
     * 直跳页码要的是「跳过 (页码-1)×每页条数 行」，还要多取一行来判断 hasMore——
     * offset 的步长是每页条数、取数上限又多了一行，两者凑不进 PageRequest 的算术，
     * 硬把 offset 当页码传进去，第二页实际跳过的是 offset×(size+1) 行，直接把列表翻空。
     */
    private static Pageable offsetPageable(int offset, int limit) {
        return new AbstractPageRequest(0, limit) {
            @Override public Sort getSort() { return Sort.unsorted(); }
            @Override public long getOffset() { return offset; }
            @Override public Pageable next() { return this; }
            @Override public Pageable previous() { return this; }
            @Override public Pageable first() { return this; }
            @Override public Pageable withPage(int pageNumber) { return this; }
        };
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

    /**
     * 详情。
     *
     * <p>服务帖额外带两样：服务者摘要与可约档期。买家要在同一屏里判断
     * 「这个人靠不靠谱」和「我能不能约到时间」，拆成两个请求只会让页面闪两次。
     *
     * <p>服务帖不再附带订单：服务可以同时被多单购买，把「某一条订单」当成帖子的属性
     * 本来就是悬赏（一帖一单）遗留的形状，这里只返回帖子本身。
     */
    public PostView detail(Long id) {        TradePost post = postRepository.findById(id)
                .orElseThrow(() -> new BizException("悬赏不存在"));
        if (post.getType() == PostType.SERVICE) {
            // 大厅已把未认证服务挡在外面，这里堵住直链：买家不该能打开一家不能下单的店
            if (providerService.approvedOf(post.getPublisherId()).isEmpty()) {
                throw new BizException("该服务不存在或暂未开放");
            }
            PostView view = new PostView(post, null,
                    providerService.summaryOf(post.getPublisherId()),
                    slotService.bookableSlots(post.getId()));
            view.setServiceDueHours(creditProperties.getServiceDueHours());
            return view;
        }
        TradeOrder order = orderRepository.findByPostId(id).orElse(null);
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
        return inviteService.inbox(inviteeId, "received");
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

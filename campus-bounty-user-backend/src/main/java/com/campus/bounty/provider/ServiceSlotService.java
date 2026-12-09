package com.campus.bounty.provider;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.provider.dto.SlotUpdateReq;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.PostStatus;
import com.campus.bounty.trade.PostType;
import com.campus.bounty.trade.ServiceBillingMode;
import com.campus.bounty.trade.ServicePricing;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 档期的唯一写入口。
 *
 * <p>存在理由和其它「统一收口」的类一样：档期要在完成、取消、退款协商、争议退款四条路径上
 * 各自变化一次，散在 {@code TradeOrderService} 里写，一定会漏一条。漏掉的后果不是显示错误，
 * 而是<b>这个时段从此再也卖不出去</b>——服务者看到的只是「这段时间莫名其妙没了」。
 *
 * <p>锁顺序对外恒定：<b>先 trade_post，再 t_service_slot</b>。
 * 购买走的是这条路，档期增删只锁档期自身（不锁帖子时也不加帖锁），
 * 因此不会与购买构成反向环路。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ServiceSlotService {
    private final ServiceSlotRepository slotRepository;
    private final ServiceProviderRepository providerRepository;
    private final FulfilService fulfilService;
    private final TradePostRepository postRepository;

    // ---------------------------------------------------------------- 查询

    /** 公开可约档期：只返回还能买的（OPEN 且未开始），已售出的不占买家视线 */
    @Transactional(readOnly = true)
    public List<SlotView> bookableSlots(Long postId) {
        TradePost post = postRepository.findById(postId).orElse(null);
        // 未认证服务者与一口价直购都没有「可约档期」这件事：返回空而不是报错，
        // 让调用方拿到稳定的形状（详情页已经先一步拒绝未认证的帖子）
        if (post == null || !slotsApplyTo(post) || !providerAvailable(post.getPublisherId(), false)) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now();
        return slotRepository.findByPostIdOrderByStartAtAsc(postId).stream()
                .filter(slot -> slot.bookable(now))
                .map(slot -> SlotView.of(slot, now))
                .toList();
    }

    /** 该帖是否需要档期：只有按档期成交的服务帖才排时间，直购与按件计价都不排 */
    private boolean slotsApplyTo(TradePost post) {
        return post.getType() == PostType.SERVICE && ServiceBillingMode.of(post).usesSlots();
    }

    private boolean providerAvailable(Long userId, boolean strict) {
        boolean approved = providerRepository.findByUserId(userId)
                .map(ServiceProvider::canPublish).orElse(false);
        if (!approved && strict) {
            throw new BizException("该服务不存在或暂未开放");
        }
        return approved;
    }

    /**
     * 服务者自己的档期管理视图：连已售出、已关闭的一起给。
     *
     * <p>这里不给 {@code bookable} 之外的裁剪：服务者要判断「我这个时段卖出去了没有」，
     * 把 BOOKED 藏起来等于让他以为档期还空着。
     */
    @Transactional(readOnly = true)
    public List<SlotView> slotsOfPost(Long postId, Long userId) {
        TradePost post = postRepository.findById(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (!post.getPublisherId().equals(userId)) {
            throw new BizException("只有服务者本人可以查看档期管理");
        }
        LocalDateTime now = LocalDateTime.now();
        return slotRepository.findByPostIdOrderByStartAtAsc(postId).stream()
                .map(slot -> SlotView.of(slot, now))
                .toList();
    }

    /** 我的全部档期，按帖子分组。服务者中心一屏看完所有服务的时间安排 */
    @Transactional(readOnly = true)
    public Map<Long, List<SlotView>> slotsGroupedByPost(Long providerUserId) {
        LocalDateTime now = LocalDateTime.now();
        Map<Long, List<SlotView>> grouped = new HashMap<>();
        for (ServiceSlot slot : slotRepository.findByProviderIdOrderByStartAtAsc(providerUserId)) {
            grouped.computeIfAbsent(slot.getPostId(), key -> new java.util.ArrayList<>())
                    .add(SlotView.of(slot, now));
        }
        return grouped;
    }

    /**
     * 批量取「最近可约」。
     *
     * <p>大厅一页 12 张卡片，逐个查就是 12 次往返；这里一次查完按 postId 折叠成第一条。
     * 顺带把「还有几个时段可选」一起算出来，卡片就能直接显示「还可以约 3 次」。
     */
    @Transactional(readOnly = true)
    public Map<Long, SlotView> nextSlotByPost(Collection<Long> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Map.of();
        }
        LocalDateTime now = LocalDateTime.now();
        Map<Long, SlotView> next = new HashMap<>();
        for (ServiceSlot slot : slotRepository.findBookableForPosts(postIds, now)) {
            next.putIfAbsent(slot.getPostId(), SlotView.of(slot, now));
        }
        return next;
    }

    @Transactional(readOnly = true)
    public Map<Long, Integer> bookableCountByPost(Collection<Long> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Map.of();
        }
        LocalDateTime now = LocalDateTime.now();
        Map<Long, Integer> counts = new HashMap<>();
        for (ServiceSlot slot : slotRepository.findBookableForPosts(postIds, now)) {
            counts.merge(slot.getPostId(), 1, Integer::sum);
        }
        return counts;
    }

    @Transactional(readOnly = true)
    public Optional<ServiceSlot> findByOrderId(Long orderId) {
        return slotRepository.findByOrderId(orderId);
    }

    // ---------------------------------------------------------------- 服务者维护

    @Transactional
    public SlotView create(Long postId, Long userId, SlotCreateReq request) {
        TradePost post = postRepository.findById(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (post.getType() != PostType.SERVICE) {
            throw new BizException("只有服务帖可以设置档期");
        }
        if (!post.getPublisherId().equals(userId)) {
            throw new BizException("只有服务者本人可以设置档期");
        }
        if (post.getStatus() != PostStatus.OPEN) {
            throw new BizException("服务已下架，重新上架后再设置档期");
        }
        ServiceProvider provider = providerRepository.findByUserId(userId)
                .orElseThrow(() -> new BizException("你还没有通过服务者认证"));
        if (!provider.canPublish()) {
            throw new BizException("服务者资格当前不可用，无法设置档期");
        }
        // 不按时间卖的两种服务都不该排档期：排出来的时段没有任何买家入口会用到，
        // 只会让服务者困惑「我明明排了，为什么没人约」
        ServiceBillingMode mode = ServiceBillingMode.of(post);
        if (mode == ServiceBillingMode.DIRECT) {
            throw new BizException("一口价直购服务无需设置档期，同学可以直接下单");
        }
        if (mode == ServiceBillingMode.PER_ITEM) {
            throw new BizException("按件计价服务无需设置档期，同学选择件数即可下单");
        }

        LocalDateTime start = request.getStartAt();
        LocalDateTime end = request.getEndAt();
        LocalDateTime now = LocalDateTime.now();
        validateWindow(start, end, now);
        // 重叠检测不能只比 start_at：「9:00-12:00」与「10:00-11:00」的开始时间不同但确实冲突，
        // 放过它等于让服务者一天卖出两份重叠的时间
        assertStartNotTaken(postId, start, -1L);
        if (slotRepository.countOverlapping(postId, start, end) > 0) {
            throw new BizException("该时段与已有档期重叠，请调整时间");
        }
        if (ServiceBillingMode.of(post) == ServiceBillingMode.HOURLY_SLOT) {
            requireHourlyWithinCap(userId, post.getPrice(), start, end);
        }
        ServiceSlot slot = new ServiceSlot();
        slot.setPostId(postId);
        slot.setProviderId(userId);
        slot.setStartAt(start);
        slot.setEndAt(end);
        slot.setStatus(ServiceSlotStatus.OPEN);
        return SlotView.of(slotRepository.save(slot), now);
    }

    /**
     * 调整档期时间。
     *
     * <p>只动时间，不动状态：改期之后档期仍是 OPEN，买家能看到的仍然是同一行，
     * 只是时刻变了。已成交（BOOKED）的不许改——买家按那个时段安排了时间，
     * 服务者单方面挪走等于毁约，要改只能让买家取消订单后重新下单。
     *
     * <p>和 {@code close} 一样先拿档期行锁：改期与「同时有人下单」必须串行，
     * 否则买家可能付款成功、档期却在同一瞬间被挪到别处。
     */
    @Transactional
    public SlotView reschedule(Long postId, Long slotId, Long userId, SlotUpdateReq request) {
        TradePost post = postRepository.findById(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (post.getType() != PostType.SERVICE) {
            throw new BizException("只有服务帖可以调整档期");
        }
        if (!post.getPublisherId().equals(userId)) {
            throw new BizException("只有服务者本人可以调整档期");
        }
        // 下架服务的档期不该被改成新的可卖时段：上架状态与档期可售必须一起变
        if (post.getStatus() != PostStatus.OPEN) {
            throw new BizException("服务已下架，重新上架后再调整档期");
        }
        ServiceSlot slot = slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BizException("档期不存在"));
        if (!slot.getPostId().equals(postId)) {
            throw new BizException("档期不属于该服务");
        }
        if (slot.getStatus() == ServiceSlotStatus.BOOKED) {
            throw new BizException("该档期已被预约，改时间需要买家先取消订单");
        }
        if (slot.getStatus() == ServiceSlotStatus.COMPLETED) {
            throw new BizException("这条档期已经完成交割，不能再改时间");
        }
        if (slot.getOrderId() != null) {
            throw new BizException("该档期仍绑定着订单，不能改时间");
        }
        LocalDateTime start = request.getStartAt();
        LocalDateTime end = request.getEndAt();
        LocalDateTime now = LocalDateTime.now();
        validateWindow(start, end, now);
        assertStartNotTaken(postId, start, slot.getId());
        if (slotRepository.countOverlappingExcluding(postId, start, end, slot.getId()) > 0) {
            throw new BizException("该时段与已有档期重叠，请调整时间");
        }
        if (ServiceBillingMode.of(post) == ServiceBillingMode.HOURLY_SLOT) {
            requireHourlyWithinCap(userId, post.getPrice(), start, end);
        }
        slot.setStartAt(start);
        slot.setEndAt(end);
        // 改期顺手置回 OPEN：把一条关掉的、甚至已经过期的档期挪到未来，
        // 服务者的意思就是「这个时间我要卖」；只改时间不管状态，等于让他再点一次重新开放。
        slot.setStatus(ServiceSlotStatus.OPEN);
        return SlotView.of(slotRepository.save(slot), now);
    }

    /**
     * 重新开放一条已关闭的档期。
     *
     * <p>存在理由是两个真实的死路：误点「关闭」之后没有后悔药；
     * 服务下架会把在架档期全部关掉，重新上架时它们不会自己回来——
     * 服务者只能把未来一周的时间一条条重新敲一遍。
     *
     * <p>但开放不等于复活过期时间：时段已经过去的档期置回 OPEN 永远不会再被买，
     * 只会堆在列表里让人以为自己还有生意。这种情况让服务者先改时间。
     */
    @Transactional
    public SlotView reopen(Long postId, Long slotId, Long userId) {
        TradePost post = postRepository.findById(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (post.getType() != PostType.SERVICE) {
            throw new BizException("只有服务帖可以开放档期");
        }
        if (!post.getPublisherId().equals(userId)) {
            throw new BizException("只有服务者本人可以开放档期");
        }
        if (post.getStatus() != PostStatus.OPEN) {
            throw new BizException("服务已下架，重新上架后再开放档期");
        }
        ServiceProvider provider = providerRepository.findByUserId(userId)
                .orElseThrow(() -> new BizException("你还没有通过服务者认证"));
        if (!provider.canPublish()) {
            throw new BizException("服务者资格当前不可用，无法开放档期");
        }
        ServiceSlot slot = slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BizException("档期不存在"));
        if (!slot.getPostId().equals(postId)) {
            throw new BizException("档期不属于该服务");
        }
        if (slot.getStatus() != ServiceSlotStatus.CLOSED) {
            throw new BizException("只有已关闭的档期可以重新开放");
        }
        // 成交过的档期归订单生命周期管：这里放开就等于绕过取消/退款规则
        if (slot.getOrderId() != null) {
            throw new BizException("该档期仍绑定着订单，不能重新开放");
        }
        LocalDateTime now = LocalDateTime.now();
        if (slot.getStartAt() == null || !slot.getStartAt().isAfter(now)) {
            throw new BizException("这个时段已经过去，请把时间改到未来后再开放");
        }
        if (slotRepository.countOverlappingExcluding(postId, slot.getStartAt(), slot.getEndAt(), slot.getId()) > 0) {
            throw new BizException("该时段已被别的档期占用，请先调整时间");
        }
        if (ServiceBillingMode.of(post) == ServiceBillingMode.HOURLY_SLOT) {
            requireHourlyWithinCap(userId, post.getPrice(), slot.getStartAt(), slot.getEndAt());
        }
        slot.setStatus(ServiceSlotStatus.OPEN);
        return SlotView.of(slotRepository.save(slot), now);
    }

    /** 时间窗口的公共校验：新增、改期、重开三条路径必须是同一套口径 */
    private void validateWindow(LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        if (start == null || end == null) {
            throw new BizException("请填写开始和结束时间");
        }
        if (!start.isAfter(now)) {
            throw new BizException("档期开始时间必须晚于当前时间");
        }
        if (!end.isAfter(start)) {
            throw new BizException("档期结束时间必须晚于开始时间");
        }
    }

    /**
     * 同一开始时刻只能有一条档期（含已关闭的）。
     *
     * <p>服务层重叠检测跳过 CLOSED，但表上的唯一约束不跳：直接把冲突翻译成人话，
     * 免得改期撞上历史档期时抛出一个 500。
     */
    private void assertStartNotTaken(Long postId, LocalDateTime start, Long excludeId) {
        if (slotRepository.existsByPostIdAndStartAtAndIdNot(postId, start, excludeId)) {
            throw new BizException("同一开始时刻已有别的档期，请换一个时间");
        }
    }

    /**
     * 切成按小时计价前，检查已有在售档期是否仍然可买。
     *
     * <p>单价是可以事后调的：调高之后，一条 8 小时的档期可能就从合法变成超限。
     * 若不拦住这次编辑，服务者会看到「档期都排好了」，买家点进去却被告知金额超限。
     */
    @Transactional(readOnly = true)
    public void assertOpenSlotsWithinHourlyCap(Long postId, BigDecimal unitPrice) {
        LocalDateTime now = LocalDateTime.now();
        for (ServiceSlot slot : slotRepository.findBookableForPosts(List.of(postId), now)) {
            requireHourlyWithinCap(slot.getProviderId(), unitPrice, slot.getStartAt(), slot.getEndAt());
        }
    }

    /** 按小时算出来的金额必须落在服务者当前档位的发布上限内 */
    private void requireHourlyWithinCap(Long providerId, BigDecimal unitPrice, LocalDateTime start, LocalDateTime end) {
        BigDecimal amount = ServicePricing.hourlyAmount(unitPrice, start, end);
        FulfilTier tier = fulfilService.summaryOf(providerId).tier();
        if (tier.canPublish(amount)) {
            return;
        }
        throw new BizException("该时段按 " + Duration.between(start, end).toHours() + " 小时计费为 ¥"
                + amount.toPlainString() + "，超过当前单笔上限 ¥" + tier.publishCap().toPlainString()
                + "，请缩短时长或调整单价");
    }

    /**
     * 关闭一个未成交档期。
     *
     * <p>已成交（BOOKED）的不许关：买家已经付了钱、按这个时段安排了时间，
     * 服务者单方面撤下等于毁约。要改时间只能让买家取消订单（走违约金规则）后重新预约。
     */
    @Transactional
    public void close(Long postId, Long slotId, Long userId) {
        TradePost post = postRepository.findById(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (!post.getPublisherId().equals(userId)) {
            throw new BizException("只有服务者本人可以关闭档期");
        }
        ServiceSlot slot = slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BizException("档期不存在"));
        if (!slot.getPostId().equals(postId)) {
            throw new BizException("档期不属于该服务");
        }
        if (slot.getStatus() == ServiceSlotStatus.BOOKED) {
            throw new BizException("该档期已被预约，不能直接关闭；需买家取消订单后才会释放");
        }
        if (slot.getStatus() != ServiceSlotStatus.OPEN) {
            throw new BizException("该档期已经关闭或完成");
        }
        slot.setStatus(ServiceSlotStatus.CLOSED);
        slotRepository.save(slot);
    }

    // ---------------------------------------------------------------- 下单与收口

    /**
     * 下单时锁定档期。
     *
     * <p>调用方必须已经持有 {@code trade_post} 行锁——帖锁把同一帖的并发购买串行化，
     * 档期锁再保证「这一条档期」不会被两个线程同时判为可买。两层都在，
     * {@code uk_service_slot_order} 才是最后一道兜底，而不是唯一一道。
     */
    @Transactional
    public ServiceSlot lockForOrder(Long postId, Long slotId, TradePost post) {
        if (slotId == null) {
            throw new BizException("购买服务需要选择可预约的时段");
        }
        ServiceProvider provider = providerRepository.findByUserId(post.getPublisherId()).orElse(null);
        if (provider == null || !provider.canPublish()) {
            throw new BizException("该服务者当前不可接受预约");
        }
        ServiceSlot slot = slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BizException("时段不存在，请刷新后重新选择"));
        if (!slot.getPostId().equals(postId)) {
            throw new BizException("该时段不属于这个服务");
        }
        LocalDateTime now = LocalDateTime.now();
        if (slot.getStatus() == ServiceSlotStatus.BOOKED) {
            throw new BizException("这个时段已经被约走了，请换一个");
        }
        if (!slot.bookable(now)) {
            throw new BizException("该时段已不可预约，请换一个");
        }
        return slot;
    }

    /** 建单后把档期置为已售出并绑定订单；与建单同一事务，失败一起回滚 */
    @Transactional
    public void occupy(ServiceSlot slot, Long orderId) {
        slot.setStatus(ServiceSlotStatus.BOOKED);
        slot.setOrderId(orderId);
        slotRepository.save(slot);
    }

    /**
     * 订单落到终态时统一收口档期。
     *
     * <p>幂等：已 COMPLETED / 已 CLOSED 的档期一律不动。取消与退款可能被多条路径重复触达
     * （买家取消、协商一致、争议裁决、自动退款），重复释放会把一个「过期作废」的档期
     * 重新变回可售，那等于凭空多卖一次。
     */
    @Transactional
    public void onOrderTerminal(TradeOrder order, OrderStatus terminal) {
        if (order == null) {
            return;
        }
        ServiceSlot slot = slotRepository.findByOrderId(order.getId()).orElse(null);
        if (slot == null) {
            return;
        }
        if (terminal == OrderStatus.COMPLETED) {
            slot.setStatus(ServiceSlotStatus.COMPLETED);
            slotRepository.save(slot);
            return;
        }
        release(slot);
    }

    /**
     * 释放：时段还没到就重新开放，已经过了就作废。
     *
     * <p>把过期的时段置回 OPEN 是个陷阱——它永远不会再被买，只会一直堆在档期列表里，
     * 让服务者以为自己还有一堆时间没卖出去。
     */
    private void release(ServiceSlot slot) {
        if (slot.getStatus() != ServiceSlotStatus.BOOKED) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (slot.getStartAt() != null && slot.getStartAt().isAfter(now)) {
            slot.setStatus(ServiceSlotStatus.OPEN);
            // 置回 OPEN 必须解绑订单：uk_service_slot_order 是唯一约束，
            // 留着旧 order_id 会让下一个买家永远插不进来
            slot.setOrderId(null);
        } else {
            slot.setStatus(ServiceSlotStatus.CLOSED);
        }
        slotRepository.save(slot);
    }

    /** 服务下架：该帖全部 OPEN 档期关闭；BOOKED 不动，随各自订单处理 */
    @Transactional
    public void closeOpenSlotsForPost(Long postId) {
        slotRepository.closeOpenByPostId(postId, LocalDateTime.now());
    }

    /** 服务者暂停：其名下全部 OPEN 档期关闭 */
    @Transactional
    public void closeOpenSlotsForProvider(Long providerUserId) {
        slotRepository.closeOpenByProviderId(providerUserId, LocalDateTime.now());
    }
}

package com.campus.bounty.provider;

import com.campus.bounty.common.BizException;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.PostStatus;
import com.campus.bounty.trade.PostType;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    private final TradePostRepository postRepository;

    // ---------------------------------------------------------------- 查询

    /** 公开可约档期：只返回还能买的（OPEN 且未开始），已售出的不占买家视线 */
    @Transactional(readOnly = true)
    public List<SlotView> bookableSlots(Long postId) {
        LocalDateTime now = LocalDateTime.now();
        return slotRepository.findByPostIdOrderByStartAtAsc(postId).stream()
                .filter(slot -> slot.bookable(now))
                .map(slot -> SlotView.of(slot, now))
                .toList();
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

        LocalDateTime start = request.getStartAt();
        LocalDateTime end = request.getEndAt();
        LocalDateTime now = LocalDateTime.now();
        if (!start.isAfter(now)) {
            throw new BizException("档期开始时间必须晚于当前时间");
        }
        if (!end.isAfter(start)) {
            throw new BizException("档期结束时间必须晚于开始时间");
        }
        // 重叠检测不能只比 start_at：「9:00-12:00」与「10:00-11:00」的开始时间不同但确实冲突，
        // 放过它等于让服务者一天卖出两份重叠的时间
        if (slotRepository.countOverlapping(postId, start, end) > 0) {
            throw new BizException("该时段与已有档期重叠，请调整时间");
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

package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.TakerRowView;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 悬赏达人榜：面向接单人，按口碑分优先、完成单量门槛。
 *
 * <p>与 S6 的评审匿名表彰榜不同，这里必须可识别——榜上的用户要能被邀请接单。
 * 但匿名的替代不是「把身份字段全放出去」：DTO 只含 userId、昵称、头像与信用统计。
 *
 * <p>S7 起它从「荣誉墙」变成「入口」：加了分类筛选、接单余量与可邀标记，
 * 让「我想找人帮我做 X」能直接在榜上完成，而不是先记住昵称再去别处搜。
 */
@Service
@RequiredArgsConstructor
public class TakerBoardService {
    private static final int MAX_CATEGORIES = 2;

    private final UserCreditRepository creditRepository;
    private final TradeOrderRepository orderRepository;
    private final CreditProperties properties;

    public List<TakerRowView> board() {
        return board(null);
    }

    @Transactional(readOnly = true)
    public List<TakerRowView> board(String category) {
        String normalizedCategory = category == null || category.isBlank() ? null : category.trim();
        // 入榜评价门槛用 takerMinReviews，而不是展示用的 minSample：
        // 两者共用会让「信用页何时出分」与「达人榜何时曝光」被同一个数字绑死。
        List<TakerRow> rows = creditRepository.findTakerBoard(
                properties.getTakerMinReviews(), properties.getTakerMinOrders(), normalizedCategory,
                PageRequest.of(0, properties.getTakerBoardSize()));
        if (rows.isEmpty()) {
            return List.of();
        }

        List<Long> sellerIds = rows.stream().map(TakerRow::userId).toList();
        Map<Long, List<TakerCategoryRow>> bySeller = orderRepository.sellerCategoryStats(sellerIds)
                .stream()
                .collect(Collectors.groupingBy(TakerCategoryRow::sellerId));
        // 三条批量统计，禁止逐人 count：2 连接池下逐人查询会把整页请求拖成串行
        Map<Long, Long> recent = toMap(orderRepository.countRecentCompleted(
                sellerIds, LocalDateTime.now().minusDays(30)));
        Map<Long, Long> active = toMap(orderRepository.countActiveBySeller(sellerIds));
        Map<Long, LocalDateTime> lastActive = orderRepository.lastActiveBySeller(sellerIds).stream()
                .collect(Collectors.toMap(SellerActivityRow::sellerId, SellerActivityRow::lastActiveAt,
                        (first, second) -> first));

        List<TakerRowView> board = new ArrayList<>(rows.size());
        for (int index = 0; index < rows.size(); index++) {
            TakerRow row = rows.get(index);
            FulfilTier tier = FulfilTier.of(row.fulfilPoints());
            int activeOrders = (int) Math.min(Integer.MAX_VALUE, active.getOrDefault(row.userId(), 0L));
            board.add(new TakerRowView(index + 1, row.userId(),
                    displayName(row.nickname(), row.userId()), row.avatar(),
                    row.creditScore(), row.ordersCompleted(), row.ontimeRate(), tier.name(),
                    topCategories(bySeller.getOrDefault(row.userId(), List.of()), normalizedCategory),
                    (int) Math.min(Integer.MAX_VALUE, recent.getOrDefault(row.userId(), 0L)),
                    activeOrders, tier.concurrentOrders(),
                    // 可邀 = 档位允许再接一单；前端据此禁用按钮，后端仍会独立拒绝
                    tier.canAccept(activeOrders, null),
                    lastActive.get(row.userId())));
        }
        return board;
    }

    private Map<Long, Long> toMap(List<SellerCountRow> rows) {
        Map<Long, Long> map = new HashMap<>();
        for (SellerCountRow row : rows) {
            map.put(row.sellerId(), row.total());
        }
        return map;
    }

    /** 名字只来自昵称；昵称没填就用中性标签，绝不回退 username（可能是学号） */
    private String displayName(String nickname, Long userId) {
        return nickname == null || nickname.isBlank() ? "同学 #" + userId : nickname;
    }

    /**
     * 数量降序；并列按分类名字典序，保证同一份数据每次返回的顺序一致。
     *
     * <p>按分类筛选时把该分类强制放到首位：榜上每个人的擅长分类必须包含筛选项，
     * 否则「筛了跑腿却看到一个人只擅长设计」会让人怀疑筛选没生效。
     */
    private List<String> topCategories(List<TakerCategoryRow> rows, String preferred) {
        List<String> ranked = rows.stream()
                .sorted(Comparator.comparing(TakerCategoryRow::orders, Comparator.reverseOrder())
                        .thenComparing(TakerCategoryRow::category))
                .limit(MAX_CATEGORIES)
                .map(TakerCategoryRow::category)
                .collect(Collectors.toList());
        if (preferred == null) {
            return ranked;
        }
        List<String> adjusted = new ArrayList<>();
        adjusted.add(preferred);
        ranked.stream().filter(name -> !name.equals(preferred))
                .limit(MAX_CATEGORIES - 1L)
                .forEach(adjusted::add);
        return adjusted;
    }
}

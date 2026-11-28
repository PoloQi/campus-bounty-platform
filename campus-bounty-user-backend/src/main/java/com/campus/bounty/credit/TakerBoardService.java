package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.TakerRowView;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 悬赏达人榜：面向接单人，按口碑分优先、完成单量门槛。
 *
 * <p>与 S6 的评审匿名表彰榜不同，这里必须可识别——榜上的用户要能被邀请接单。
 * 但匿名的替代不是「把身份字段全放出去」：DTO 只含 userId、昵称、头像与信用统计。
 */
@Service
@RequiredArgsConstructor
public class TakerBoardService {
    private static final int MAX_CATEGORIES = 2;

    private final UserCreditRepository creditRepository;
    private final TradeOrderRepository orderRepository;
    private final CreditProperties properties;

    @Transactional(readOnly = true)
    public List<TakerRowView> board() {
        List<TakerRow> rows = creditRepository.findTakerBoard(
                properties.getMinSample(), properties.getTakerMinOrders(),
                PageRequest.of(0, properties.getTakerBoardSize()));
        if (rows.isEmpty()) {
            return List.of();
        }

        List<Long> sellerIds = rows.stream().map(TakerRow::userId).toList();
        Map<Long, List<TakerCategoryRow>> bySeller = orderRepository.sellerCategoryStats(sellerIds)
                .stream()
                .collect(Collectors.groupingBy(TakerCategoryRow::sellerId));

        List<TakerRowView> board = new ArrayList<>(rows.size());
        for (int index = 0; index < rows.size(); index++) {
            TakerRow row = rows.get(index);
            board.add(new TakerRowView(index + 1, row.userId(),
                    displayName(row.nickname(), row.userId()), row.avatar(),
                    row.creditScore(), row.ordersCompleted(), row.ontimeRate(),
                    FulfilTier.of(row.fulfilPoints()).name(),
                    topCategories(bySeller.getOrDefault(row.userId(), List.of()))));
        }
        return board;
    }

    /** 名字只来自昵称；昵称没填就用中性标签，绝不回退 username（可能是学号） */
    private String displayName(String nickname, Long userId) {
        return nickname == null || nickname.isBlank() ? "同学 #" + userId : nickname;
    }

    /** 数量降序；并列按分类名字典序，保证同一份数据每次返回的顺序一致 */
    private List<String> topCategories(List<TakerCategoryRow> rows) {
        return rows.stream()
                .sorted(Comparator.comparing(TakerCategoryRow::orders, Comparator.reverseOrder())
                        .thenComparing(TakerCategoryRow::category))
                .limit(MAX_CATEGORIES)
                .map(TakerCategoryRow::category)
                .toList();
    }
}
package com.campus.bounty.credit.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 用户信用主页。
 *
 * <p>不含学院、专业、年级、联系方式、认证状态——那些是个人信息，
 * 只用于统计与回避判定，不得出现在任何对外页面（规划文档 §九）。
 *
 * <p>{@code creditScore} 在样本量不足时返回 <b>null</b>，而不是返回 4.0 让前端自己藏：
 * 数据层藏住，前端就没有「忘了藏」这种失败模式。
 */
@Data
public class UserCreditView {
    private Long userId;
    private String nickname;
    private boolean showScore;
    private BigDecimal creditScore;
    private int reviewCount;
    private BigDecimal fulfilPoints;
    private String fulfilTier;
    private int ordersCompleted;
    /** 无 due_at 可测时为 null，不假装 100% 准时 */
    private BigDecimal ontimeRate;
    private BigDecimal disputeRate;
    /** 事件流水只有本人可见：「某人某日被扣 6 分」属于隐私 */
    private List<CreditEventRow> recentEvents;
}

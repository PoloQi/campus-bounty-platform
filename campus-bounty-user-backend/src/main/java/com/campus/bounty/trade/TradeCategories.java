package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 可发布的交易分类白名单。
 *
 * <p>前端改成下拉框只是第一道防线；后端仍要拦一次。自由文本会让人填出
 * 「1231312312」这种既不能筛选也不能聚合的值，而且取消/关闭后仍留在库里，
 * 每次统计都要为它单独解释一遍。
 *
 * <p>「跑腿 / 学习 / 学业辅导」是 S7 之前演示数据里已有的写法，保留为兼容别名，
 * 避免把历史数据变成发布不出来的孤儿；新表单只提供 {@link #BOUNTY} /
 * {@link #SERVICE} 里的标准值。
 */
public final class TradeCategories {
    public static final List<String> BOUNTY = List.of(
            "校园跑腿", "学习辅导", "设计制作", "生活互助", "物品借用", "其他");
    public static final List<String> SERVICE = List.of(
            "学习辅导", "摄影修图", "设计制作", "生活服务", "其他");
    private static final Set<String> LEGACY = Set.of("跑腿", "学习", "学业辅导");
    private static final Set<String> ALLOWED;

    static {
        Set<String> allowed = new LinkedHashSet<>(BOUNTY);
        allowed.addAll(SERVICE);
        allowed.addAll(LEGACY);
        ALLOWED = Set.copyOf(allowed);
    }

    private TradeCategories() {
    }

    /** 返回去掉首尾空白的标准值；不在白名单内直接拒绝，而不是静默改成「其他」。 */
    public static String require(String category) {
        String value = category == null ? "" : category.strip();
        if (!ALLOWED.contains(value)) {
            throw new BizException("请从分类列表中选择分类");
        }
        return value;
    }
}
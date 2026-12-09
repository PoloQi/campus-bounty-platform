package com.campus.bounty.trade;

/**
 * 大厅与搜索共用的 JPQL 片段。
 *
 * <p>写成编译期常量而不是在每个查询里复制一遍：这条件一旦哪处漏掉，就会出现
 * 「列表里没有、搜索却能搜到」或「分类写着 3 条、点进去只有 2 条」这种对不上账的页面，
 * 而漏掉的那处不会被任何编译错误提醒。
 */
final class TradePostQueries {
    private TradePostQueries() {
    }

    /**
     * 只有 APPROVED 服务者的 SERVICE 帖可见，悬赏不受影响。
     *
     * <p>查询别名必须叫 {@code p}。发布时的 requireApproved 只挡住新建，历史数据、
     * 状态漂移与并发窗口都可能留下「服务者已不合格、帖子仍为 OPEN」的行，这里是买家侧的兜底。
     */
    static final String APPROVED_SERVICE_VISIBLE =
            " and (p.type <> com.campus.bounty.trade.PostType.SERVICE"
                    + " or exists (select sp.id from com.campus.bounty.provider.ServiceProvider sp"
                    + " where sp.userId = p.publisherId"
                    + " and sp.status = com.campus.bounty.provider.ServiceProviderStatus.APPROVED)) ";
}
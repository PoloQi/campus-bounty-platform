package com.campus.bounty.review;

/**
 * 异常评价信号。写入评价时判定一次，之后不再由定时任务改写——
 * 夜间重算若覆盖这两列，就会把管理员的人工处置结论冲掉。
 */
public final class ReviewFlags {
    /** 纯打星、正文几乎没内容 */
    public static final String STAR_ONLY = "STAR_ONLY";
    /** 评价人自己一笔完成单都没有 */
    public static final String NEW_REVIEWER = "NEW_REVIEWER";
    /** 同一被评价人短时间集中收到评价 */
    public static final String BURST = "BURST";

    private ReviewFlags() {
    }
}

package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 大厅翻页游标。
 *
 * <p>不用 offset：大厅的排序键是（履约档位, id desc），档位每天夜里才变一次，
 * 但一旦变化，第二页的 offset 就会把某些行跳过去或重复出来。
 * keyset 只依赖「上一页最后一行」，行被接单移出大厅时也不会连带错位。
 *
 * <p>游标里带三样额外信息，缺一样就会出现无法解释的重复：
 * <ul>
 *   <li>{@code snapshotMaxId}：首屏时刻的最大 id。翻页期间新发的帖子不插进后续页，
 *       否则用户第二页会看到「刚才还没有」的新单，并因为 id 更大而挤掉真正的第二页内容；</li>
 *   <li>{@code tierEpochMillis}：信用快照最后更新时间。档位真的变了就拒绝继续翻，
 *       而不是静默给出重复或漏项；</li>
 *   <li>{@code filterFp}：筛选条件指纹。换了分类还用旧游标，结果是两套条件拼在一起。</li>
 * </ul>
 */
public record HallCursor(String sort, int tier, long id, long snapshotMaxId,
                        long tierEpochMillis, String filterFp) {
    private static final String VERSION = "v1";
    private static final int PARTS = 7;

    public static HallCursor first(String sort, long snapshotMaxId, long tierEpochMillis, String filterFp) {
        return new HallCursor(sort, -1, -1L, snapshotMaxId, tierEpochMillis, filterFp);
    }

    public String encode() {
        String raw = String.join("|", VERSION, sort, String.valueOf(tier), String.valueOf(id),
                String.valueOf(snapshotMaxId), String.valueOf(tierEpochMillis), filterFp);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static HallCursor decode(String raw) {
        try {
            String text = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
            String[] parts = text.split("\\|", -1);
            if (parts.length != PARTS || !VERSION.equals(parts[0])) {
                throw invalid();
            }
            return new HallCursor(parts[1], Integer.parseInt(parts[2]), Long.parseLong(parts[3]),
                    Long.parseLong(parts[4]), Long.parseLong(parts[5]), parts[6]);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    /** 排序方式或筛选条件变了就拒绝：同一个游标不能跨查询复用 */
    public void requireCompatible(String expectedSort, String expectedFilterFp) {
        if (!expectedSort.equals(sort) || !expectedFilterFp.equals(filterFp)) {
            throw invalid();
        }
    }

    /**
     * 筛选条件指纹。
     *
     * <p>只取前 12 位十六进制：这是一个防误用标记，不是安全凭据——
     * 需要防的是「换了分类还带着旧游标」，不是伪造。
     */
    public static String fingerprint(PostType type, String category, String keyword,
                                     BigDecimal minPrice, BigDecimal maxPrice, String sort) {
        String raw = String.join("|",
                type == null ? "" : type.name(),
                category == null ? "" : category,
                keyword == null ? "" : keyword.trim(),
                minPrice == null ? "" : minPrice.stripTrailingZeros().toPlainString(),
                maxPrice == null ? "" : maxPrice.stripTrailingZeros().toPlainString(),
                sort);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    private static BizException invalid() {
        return new BizException("翻页游标无效，请回到第一页重新筛选");
    }
}

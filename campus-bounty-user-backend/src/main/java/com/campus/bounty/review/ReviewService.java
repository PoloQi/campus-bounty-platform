package com.campus.bounty.review;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditRecalcService;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.review.dto.ReviewView;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ReviewService {
    /** 评价窗口：确认完成后 7 天内可评，逾期不可评（对标美团外卖 7×24h） */
    static final int REVIEW_WINDOW_DAYS = 7;
    /** 追加一次，同样是评价后 7 天内 */
    static final int APPEND_DAYS = 7;
    /** 被评价方可回复，14 天内最多改 3 次 */
    static final int REPLY_DAYS = 14;
    static final int REPLY_MAX_EDITS = 3;

    private static final int MAX_TAGS = 5;
    private static final int MAX_TAG_LENGTH = 10;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_CONTENT_LENGTH = 500;
    /** 只收站内上传路径。放开外链会让评价墙变成任意图床的跳板，也毁掉演示离线可跑 */
    private static final String UPLOAD_PREFIX = "/uploads/";

    private final ReviewRepository reviewRepository;
    private final TradeOrderRepository orderRepository;
    private final UserRepository userRepository;
    /**
     * 评价落库后立刻重算，且<b>留在同一个事务里</b>。
     *
     * <p>不是为了「快」，而是不存在中间态：若改成提交后异步补偿，就会出现
     * 「评价已经发布、信用主页还是旧分」的窗口，答辩现场一旦撞上就解释不清。
     */
    private final CreditRecalcService creditRecalcService;
    private final ReviewRiskService riskService;

    @Transactional
    public Review submit(Long orderId, Long fromUserId, ReviewSubmitReq request) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("订单未完成，不能评价");
        }
        // 窗口从确认完成时间起算，不是 updatedAt：updatedAt 会被售后、备注等任何写入推进，
        // 用它等于把评价权无限续期。
        LocalDateTime deadline = reviewDeadline(order);
        if (deadline != null && deadline.isBefore(LocalDateTime.now())) {
            throw new BizException("该订单已超过 " + REVIEW_WINDOW_DAYS + " 天评价期限");
        }

        Long toUserId;
        if (fromUserId.equals(order.getBuyerId())) {
            toUserId = order.getSellerId();
        } else if (fromUserId.equals(order.getSellerId())) {
            toUserId = order.getBuyerId();
        } else {
            throw new BizException("你不是该订单参与方");
        }
        if (reviewRepository.existsByOrderIdAndFromUserId(orderId, fromUserId)) {
            throw new BizException("你已评价过该订单");
        }

        String content = normalizeContent(request.getContent());
        Integer score = request.getScore();
        if (score == null) {
            throw new BizException("请先给出星级");
        }
        validateStar(score, "综合星级");
        validateSubScores(request);

        Review review = new Review();
        review.setOrderId(orderId);
        review.setFromUserId(fromUserId);
        review.setToUserId(toUserId);
        review.setContent(content);
        review.setScore(score);
        review.setScoreQuality(request.getScoreQuality());
        review.setScoreSpeed(request.getScoreSpeed());
        review.setScoreAttitude(request.getScoreAttitude());
        review.setTags(joinTags(request.getTags()));
        review.setImages(joinImages(request.getImages()));
        // 异常信号只在写入期判定一次。之后夜间重算只读这两列、绝不回写，
        // 否则定时任务会把管理员的人工处置结论覆盖掉
        ReviewRiskService.RiskOutcome risk = riskService.assess(review, LocalDateTime.now());
        review.setStatus(risk.status());
        review.setWeight(risk.weight());
        review.setFlags(risk.flags());
        Review saved = reviewRepository.save(review);
        // 同事务重算。追加与回复不改分数，所以只有这里触发
        creditRecalcService.recalcOne(toUserId);
        return saved;
    }

    /**
     * 评价墙。排序规则在 SQL 里（有图有文优先、折叠沉底），
     * 且 HIDDEN 已经在查询层排除，所以这里不再做二次过滤。
     */
    public List<ReviewView> ofUser(Long userId) {
        return withNames(reviewRepository.findWallFor(userId));
    }

    public List<ReviewView> ofOrder(Long orderId, Long viewerId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!viewerId.equals(order.getBuyerId()) && !viewerId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        return visibleTo(reviewRepository.findByOrderIdOrderByIdAsc(orderId));
    }

    /**
     * 评价截止时间。S6 之前完成的订单没有 confirmed_at，返回 null 表示不设限——
     * 那批数据没有可信起点，宁可允许评价也不要静默拒绝。
     */
    public static LocalDateTime reviewDeadline(TradeOrder order) {
        return order.getConfirmedAt() == null ? null : order.getConfirmedAt().plusDays(REVIEW_WINDOW_DAYS);
    }

    /** 追加一次。落在原行，不新建记录 */
    @Transactional
    public Review append(Long reviewId, Long fromUserId, String content) {
        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new BizException("评价不存在"));
        if (!fromUserId.equals(review.getFromUserId())) {
            throw new BizException("只有评价作者可以追加");
        }
        if (review.getAppendedAt() != null) {
            throw new BizException("每条评价只能追加一次");
        }
        if (review.getCreatedAt().plusDays(APPEND_DAYS).isBefore(LocalDateTime.now())) {
            throw new BizException("超过 " + APPEND_DAYS + " 天不能追加");
        }
        if (content == null || content.isBlank()) {
            throw new BizException("追加内容不能为空");
        }
        review.setAppendContent(normalizeContent(content));
        review.setAppendedAt(LocalDateTime.now());
        return reviewRepository.save(review);
    }

    /**
     * 被评价方回复。首次回复建立，之后 14 天内最多改 3 次。
     *
     * <p>回复不计入口碑分，也不改变评价状态——它只是把另一方的说法放在一起，
     * 免得「申诉成功」和「口头解释」被混成同一件事。
     */
    @Transactional
    public Review reply(Long reviewId, Long replierId, String content) {
        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new BizException("评价不存在"));
        if (!replierId.equals(review.getToUserId())) {
            throw new BizException("只有被评价方可以回复");
        }
        if (content == null || content.isBlank()) {
            throw new BizException("回复内容不能为空");
        }
        if (review.getRepliedAt() == null) {
            if (review.getCreatedAt().plusDays(REPLY_DAYS).isBefore(LocalDateTime.now())) {
                throw new BizException("超过 " + REPLY_DAYS + " 天不能回复");
            }
            review.setReply(normalizeContent(content));
            review.setRepliedAt(LocalDateTime.now());
            return reviewRepository.save(review);
        }
        if (review.getReplyEditCount() >= REPLY_MAX_EDITS) {
            throw new BizException("回复最多修改 " + REPLY_MAX_EDITS + " 次");
        }
        review.setReply(normalizeContent(content));
        review.setReplyEditCount(review.getReplyEditCount() + 1);
        review.setRepliedAt(LocalDateTime.now());
        return reviewRepository.save(review);
    }

    /**
     * HIDDEN 一律不返回，而不是带着 status 发出去让前端自己藏。
     * 被判定虚假或恶意的评价，其正文本身就不该再流通。
     */
    private List<ReviewView> visibleTo(List<Review> reviews) {
        List<Review> visible = reviews.stream()
                .filter(review -> review.getStatus() != ReviewStatus.HIDDEN)
                .toList();
        return withNames(visible);
    }

    /**
     * 批量解析评价方展示名。评价墙与订单评价都走这里，
     * 前端拿到的就是可直接展示的名字，不必把编号当名字拼。
     */
    private List<ReviewView> withNames(List<Review> reviews) {
        if (reviews.isEmpty()) {
            return List.of();
        }
        Set<Long> authorIds = reviews.stream().map(Review::getFromUserId).collect(Collectors.toSet());
        Map<Long, String> names = userRepository.findAllById(authorIds).stream()
                .collect(Collectors.toMap(User::getId, user -> displayName(user.getNickname(), user.getId())));
        return reviews.stream()
                .map(review -> ReviewView.of(review,
                        names.getOrDefault(review.getFromUserId(), "同学 #" + review.getFromUserId())))
                .toList();
    }

    /** 名字只来自昵称；昵称没填就用中性标签，绝不回退 username（可能是学号） */
    private static String displayName(String nickname, Long userId) {
        return nickname == null || nickname.isBlank() ? "同学 #" + userId : nickname;
    }

    private String normalizeContent(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String stripped = content.strip();
        if (stripped.length() > MAX_CONTENT_LENGTH) {
            throw new BizException("评价内容不能超过" + MAX_CONTENT_LENGTH + "字");
        }
        return stripped;
    }

    /**
     * 三项子分要么全填要么全空。
     * 半填（只填质量不填时效）说明用户没看懂表单，此时默默按均值补齐会造出一个
     * 用户从没打过的分数，比拒绝更糟。
     */
    private void validateSubScores(ReviewSubmitReq request) {
        int filled = 0;
        if (request.getScoreQuality() != null) {
            filled++;
        }
        if (request.getScoreSpeed() != null) {
            filled++;
        }
        if (request.getScoreAttitude() != null) {
            filled++;
        }
        if (filled == 0) {
            return;
        }
        if (filled != 3) {
            throw new BizException("质量 / 时效 / 沟通三项子分需同时填写，或都不填");
        }
        validateStar(request.getScoreQuality(), "质量子分");
        validateStar(request.getScoreSpeed(), "时效子分");
        validateStar(request.getScoreAttitude(), "沟通子分");
    }

    private void validateStar(Integer value, String label) {
        if (value == null || value < 1 || value > 5) {
            throw new BizException(label + "必须是 1-5");
        }
    }

    private String joinTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        if (tags.size() > MAX_TAGS) {
            throw new BizException("标签最多" + MAX_TAGS + "个");
        }
        List<String> cleaned = new ArrayList<>();
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                throw new BizException("标签不能为空");
            }
            String value = tag.strip();
            if (value.length() > MAX_TAG_LENGTH) {
                throw new BizException("单个标签不能超过" + MAX_TAG_LENGTH + "字");
            }
            // 逗号是存储分隔符，标签里再出现就会把自己拆成两个
            if (value.contains(",")) {
                throw new BizException("标签不能包含逗号");
            }
            cleaned.add(value);
        }
        return String.join(",", cleaned);
    }

    private String joinImages(List<String> images) {
        if (images == null || images.isEmpty()) {
            return null;
        }
        if (images.size() > MAX_IMAGES) {
            throw new BizException("配图最多" + MAX_IMAGES + "张");
        }
        List<String> cleaned = new ArrayList<>();
        for (String image : images) {
            if (image == null || image.isBlank()) {
                throw new BizException("配图地址不能为空");
            }
            String value = image.strip();
            if (!value.startsWith(UPLOAD_PREFIX)) {
                throw new BizException("配图只能使用平台上传后的地址");
            }
            cleaned.add(value);
        }
        return String.join(",", cleaned);
    }
}

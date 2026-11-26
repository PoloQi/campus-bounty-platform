package com.campus.bounty.review;

import com.campus.bounty.common.BizException;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.review.dto.ReviewView;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ReviewService {
    private static final int MAX_TAGS = 5;
    private static final int MAX_TAG_LENGTH = 10;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_CONTENT_LENGTH = 500;
    /** 只收站内上传路径。放开外链会让评价墙变成任意图床的跳板，也毁掉演示离线可跑 */
    private static final String UPLOAD_PREFIX = "/uploads/";

    private final ReviewRepository reviewRepository;
    private final TradeOrderRepository orderRepository;

    @Transactional
    public Review submit(Long orderId, Long fromUserId, ReviewSubmitReq request) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("订单未完成，不能评价");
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
        review.setStatus(ReviewStatus.VISIBLE);
        review.setWeight(new BigDecimal("1.00"));
        return reviewRepository.save(review);
    }

    public List<ReviewView> ofUser(Long userId) {
        return visibleTo(reviewRepository.findByToUserIdOrderByIdDesc(userId));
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
     * HIDDEN 一律不返回，而不是带着 status 发出去让前端自己藏。
     * 被判定虚假或恶意的评价，其正文本身就不该再流通。
     */
    private List<ReviewView> visibleTo(List<Review> reviews) {
        List<ReviewView> views = new ArrayList<>();
        for (Review review : reviews) {
            if (review.getStatus() == ReviewStatus.HIDDEN) {
                continue;
            }
            views.add(ReviewView.of(review));
        }
        return views;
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

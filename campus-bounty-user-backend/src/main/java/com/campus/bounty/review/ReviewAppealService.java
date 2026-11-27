package com.campus.bounty.review;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditRecalcService;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.review.dto.ReviewAppealReq;
import com.campus.bounty.review.dto.ReviewHandleReq;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * 评价申诉的受理与处置。
 *
 * <p>三档处置对应的美团是五档（不予展示 / 折叠 / 不计分 / 打码 / 置底）。这里收敛成三档，
 * 因为敏感词打码与置底排序需要另一套内容管线，硬做只会变成两个没人看的开关。
 *
 * <p>关键约束：<b>处置与重算必须在同一个事务里</b>。分成两段就会出现
 * 「评价已折叠、分数还是旧的」，而演示现场恰好会点这一步。
 */
@Service
@RequiredArgsConstructor
public class ReviewAppealService {
    static final int APPEAL_WINDOW_DAYS = 30;
    private static final int PAGE_SIZE = 20;
    private static final Set<String> TYPES = Set.of("FALSE", "MALICIOUS", "IRRELEVANT", "ABUSIVE");
    private static final int MAX_REASON_LENGTH = 500;

    private final ReviewRepository reviewRepository;
    private final ReviewAppealRepository appealRepository;
    private final AdminAuditService adminAuditService;
    private final NotificationService notificationService;
    private final CreditRecalcService creditRecalcService;

    @Transactional
    public ReviewAppeal apply(Long reviewId, Long applicantId, ReviewAppealReq request) {
        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new BizException("评价不存在"));
        // 只有被评价方有权申诉。评价作者「申诉自己收到的差评」听起来合理，
        // 但那是在要求删除对方的表达，属于另一件事，不在本流程里
        if (!applicantId.equals(review.getToUserId())) {
            throw new BizException("只有被评价方可以申诉该评价");
        }
        if (review.getCreatedAt().plusDays(APPEAL_WINDOW_DAYS).isBefore(LocalDateTime.now())) {
            throw new BizException("超过 " + APPEAL_WINDOW_DAYS + " 天的评价不再受理申诉");
        }
        if (request == null || request.getType() == null || !TYPES.contains(request.getType())) {
            throw new BizException("请选择申诉类型");
        }
        if (request.getReason() == null || request.getReason().isBlank()) {
            throw new BizException("请填写申诉理由");
        }
        String reason = request.getReason().strip();
        if (reason.length() > MAX_REASON_LENGTH) {
            throw new BizException("申诉理由不能超过" + MAX_REASON_LENGTH + "字");
        }
        if (appealRepository.existsByReviewIdAndApplicantId(reviewId, applicantId)) {
            throw new BizException("每条评价仅可申诉一次");
        }

        ReviewAppeal appeal = new ReviewAppeal();
        appeal.setReviewId(reviewId);
        appeal.setApplicantId(applicantId);
        appeal.setType(request.getType());
        appeal.setReason(reason);
        appeal.setEvidence(cleanOptional(request.getEvidence(), 1000));
        return appealRepository.save(appeal);
    }

    @Transactional
    public ReviewAppeal handle(Long appealId, ReviewHandleReq request, Long adminId) {
        ReviewAppeal appeal = appealRepository.findByIdForUpdate(appealId)
                .orElseThrow(() -> new BizException("申诉不存在"));
        if (ReviewAppeal.STATUS_HANDLED.equals(appeal.getStatus())) {
            throw new BizException("该申诉已处理，不能重复受理");
        }
        if (request == null || request.getResult() == null) {
            throw new BizException("请填写处置结论");
        }
        String result = request.getResult().strip().toUpperCase();
        if (!Set.of(ReviewAppeal.RESULT_UPHELD, ReviewAppeal.RESULT_FOLD_OR_HIDE,
                ReviewAppeal.RESULT_REJECTED).contains(result)) {
            throw new BizException("处置结论只能是 UPHELD / FOLD_OR_HIDE / REJECTED");
        }
        String comment = request.getComment() == null || request.getComment().isBlank()
                ? null : request.getComment().strip();
        if (comment != null && comment.length() > 300) {
            throw new BizException("处理意见不能超过 300 字");
        }

        Review review = reviewRepository.findByIdForUpdate(appeal.getReviewId())
                .orElseThrow(() -> new BizException("评价不存在"));
        applyDisposal(review, result);

        appeal.setStatus(ReviewAppeal.STATUS_HANDLED);
        appeal.setResult(result);
        appeal.setHandlerId(adminId);
        appeal.setComment(comment);
        appeal.setHandledAt(LocalDateTime.now());
        appealRepository.save(appeal);

        // 分数必须在同一事务里跟着动，否则管理端点完「折叠」看不到回升，演示当场翻车
        creditRecalcService.recalcOne(review.getToUserId());

        adminAuditService.record(adminId, "HANDLE_REVIEW_APPEAL", "REVIEW", review.getId(),
                "申诉 #" + appealId + " · " + result + (comment == null ? "" : " · " + comment));
        notificationService.push(appeal.getApplicantId(), "REVIEW_APPEAL_HANDLED",
                "你对评价 #" + review.getId() + " 的申诉已有结论：" + resultLabel(result)
                        + (comment == null ? "" : "。处理意见：" + comment), review.getOrderId());
        return appeal;
    }

    /**
     * 折叠与隐藏的差别只在「还能不能看见」，两者都不计分。
     *
     * <p>之所以折叠必须等于零权重：文档 §6.3 说「被举报成立权重 0」，
     * §6.8 又说「FOLDED 后分数回升」，两条要求合起来只有一种解释——折叠即不计分。
     */
    private void applyDisposal(Review review, String result) {
        switch (result) {
            case ReviewAppeal.RESULT_UPHELD -> {
                review.setStatus(ReviewStatus.HIDDEN);
                review.setWeight(BigDecimal.ZERO);
            }
            case ReviewAppeal.RESULT_FOLD_OR_HIDE -> {
                review.setStatus(ReviewStatus.FOLDED);
                review.setWeight(BigDecimal.ZERO);
            }
            default -> {
                // 驳回不动评价：申诉失败不该反过来给评价加戏或减戏
            }
        }
    }

    private String resultLabel(String result) {
        return switch (result) {
            case ReviewAppeal.RESULT_UPHELD -> "成立，该评价已隐藏";
            case ReviewAppeal.RESULT_FOLD_OR_HIDE -> "部分成立，该评价已折叠且不计分";
            default -> "驳回";
        };
    }

    /** 管理端待处理队列，page 与其他管理端接口一致从 0 开始 */
    public Page<ReviewAppeal> pending(int page) {
        return appealRepository.findByStatusOrderByIdDesc(ReviewAppeal.STATUS_PENDING,
                PageRequest.of(Math.max(0, page), PAGE_SIZE));
    }

    private String cleanOptional(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.length() > max) {
            throw new BizException("内容过长");
        }
        return stripped;
    }
}

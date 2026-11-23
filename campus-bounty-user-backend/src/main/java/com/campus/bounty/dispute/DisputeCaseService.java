package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.EvidenceView;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.AppealRepository;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DisputeCaseService {
    /** 小法庭受理上限。超过这个金额的纠纷不交给随机评审 */
    static final BigDecimal JURY_AMOUNT_LIMIT = new BigDecimal("500.00");

    /** 举证答辩期 */
    static final int EVIDENCE_HOURS = 24;

    private static final List<CaseStatus> ACTIVE_STATUSES = List.of(
            CaseStatus.OPEN, CaseStatus.EVIDENCE, CaseStatus.VOTING, CaseStatus.VERDICT);

    private final DisputeCaseRepository caseRepository;
    private final CaseEvidenceRepository evidenceRepository;
    private final VerdictRepository verdictRepository;
    private final JuryTaskRepository juryTaskRepository;
    private final TradeOrderRepository orderRepository;
    private final AppealRepository appealRepository;
    private final NotificationService notificationService;
    private final UserRepository userRepository;

    @Transactional
    public DisputeCase open(Long orderId, Long userId, OpenDisputeReq request) {
        if (request.reason() == null || request.reason().isBlank()) {
            throw new BizException("请说明争议事实");
        }
        if (request.caseType() == CaseType.AFTER_SALE) {
            throw new BizException("售后追索将在下一迭代开放，当前只能发起交易争议");
        }
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getStatus() != OrderStatus.IN_PROGRESS && order.getStatus() != OrderStatus.CONFIRMING) {
            throw new BizException("当前订单状态不允许发起争议");
        }
        boolean isBuyer = userId.equals(order.getBuyerId());
        boolean isSeller = userId.equals(order.getSellerId());
        if (!isBuyer && !isSeller) {
            throw new BizException("只有订单交易双方可以发起争议");
        }
        // 新旧两套流程不能同时跑，否则两边各改各的订单状态
        if (caseRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(orderId, ACTIVE_STATUSES).isPresent()) {
            throw new BizException("该订单已有进行中的争议");
        }
        if (appealRepository.findFirstByOrderIdAndStatusOrderByIdDesc(orderId, "OPEN").isPresent()) {
            throw new BizException("该订单已有进行中的申诉，请先撤回");
        }

        DisputeCase dispute = new DisputeCase();
        dispute.setOrderId(orderId);
        dispute.setCaseType(CaseType.APPEAL);
        // 金额超过上限直接进管理员，不浪费随机评审的公信力
        dispute.setStage(order.getAmount().compareTo(JURY_AMOUNT_LIMIT) <= 0 ? CaseStage.L2 : CaseStage.L3);
        dispute.setStatus(CaseStatus.EVIDENCE);
        dispute.setFromStatus(order.getStatus().name());
        dispute.setAppellantId(userId);
        dispute.setRespondentId(isBuyer ? order.getSellerId() : order.getBuyerId());
        dispute.setAppellantRole(isBuyer ? PartyRole.BUYER : PartyRole.SELLER);
        dispute.setReasonCode(request.reasonCode());
        dispute.setReason(request.reason().strip());
        dispute.setRespondDeadline(LocalDateTime.now().plusHours(EVIDENCE_HOURS));
        DisputeCase saved = caseRepository.save(dispute);

        order.setStatus(OrderStatus.DISPUTED);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);

        Long counterpart = isBuyer ? order.getSellerId() : order.getBuyerId();
        if (counterpart != null) {
            notificationService.push(counterpart, "DISPUTE_OPENED",
                    "对方已就订单 #" + orderId + " 发起争议，请在 " + EVIDENCE_HOURS + " 小时内提交证据",
                    orderId);
        }
        return saved;
    }

    @Transactional
    public CaseEvidence submitEvidence(Long caseId, Long userId, EvidenceReq request) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isParticipant(userId)) {
            throw new BizException("只有争议双方可以提交证据");
        }
        if (dispute.getStatus() != CaseStatus.EVIDENCE) {
            throw new BizException("举证期已结束，不能再提交");
        }
        if (request.type() == null) {
            throw new BizException("请选择证据类型");
        }
        String content = request.content() == null ? null : request.content().strip();
        String url = request.url() == null ? null : request.url().strip();
        if (content != null && content.length() > 500) {
            throw new BizException("陈述内容不超过 500 字");
        }
        if (url != null && url.length() > 300) {
            throw new BizException("附件地址过长");
        }
        if (request.type() == EvidenceType.STATEMENT) {
            if (content == null || content.isEmpty()) {
                throw new BizException("文字陈述不能为空");
            }
        } else if (url == null || url.isEmpty()) {
            throw new BizException("图片/文件/聊天快照必须提供地址");
        }

        CaseEvidence evidence = new CaseEvidence();
        evidence.setCaseId(caseId);
        evidence.setUploaderId(userId);
        evidence.setParty(dispute.roleOf(userId));
        evidence.setType(request.type());
        evidence.setContent(content);
        evidence.setUrl(url);
        CaseEvidence saved = evidenceRepository.save(evidence);

        Long counterpart = userId.equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        if (counterpart != null) {
            notificationService.push(counterpart, "DISPUTE_EVIDENCE",
                    "对方在案件 #" + caseId + " 中提交了新证据", dispute.getOrderId());
        }
        return saved;
    }

    /**
     * 案件详情。参与者、陪审员、管理员看到的是同一份脱敏视图，
     * 计票只在结案后才出现——投票期间连管理者也看不到实时票数。
     */
    public CaseView view(Long caseId, Long viewerId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        boolean participant = viewerId != null && dispute.isParticipant(viewerId);
        boolean juror = viewerId != null
                && juryTaskRepository.findByCaseIdAndJurorId(caseId, viewerId).isPresent();
        boolean admin = viewerId != null && userRepository.findById(viewerId)
                .map(user -> "ADMIN".equals(user.getRole())).orElse(false);
        if (!participant && !juror && !admin) {
            throw new BizException("无权查看该案件");
        }
        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));

        CaseView view = new CaseView();
        view.setId(dispute.getId());
        view.setOrderId(dispute.getOrderId());
        view.setCaseType(dispute.getCaseType().name());
        view.setStage(dispute.getStage().name());
        view.setStatus(dispute.getStatus().name());
        view.setReasonCode(dispute.getReasonCode().name());
        view.setReason(dispute.getReason());
        view.setAmount(order.getAmount());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        view.setAppellantParty(dispute.getAppellantRole());
        view.setRespondDeadline(dispute.getRespondDeadline());
        view.setVoteDeadline(dispute.getVoteDeadline());
        view.setCreatedAt(dispute.getCreatedAt());
        view.setClosedAt(dispute.getClosedAt());

        view.setParticipant(participant);
        view.setMyRole(participant ? dispute.roleOf(viewerId) : null);
        view.setCanSubmitEvidence(participant && dispute.getStatus() == CaseStatus.EVIDENCE);

        view.setEvidences(evidenceRepository.findByCaseIdOrderByIdAsc(caseId).stream()
                .map(this::toEvidenceView).collect(Collectors.toList()));

        boolean closed = dispute.getStatus() == CaseStatus.RESOLVED;
        if (closed) {
            view.setVoteSummary(voteSummary(caseId));
            verdictRepository.findFirstByCaseIdAndStatusInOrderByIdDesc(caseId, List.of(VerdictStatus.EXECUTED))
                    .ifPresent(verdict -> view.setVerdictSummary(
                            "退款 ¥" + verdict.getRefundAmount().setScale(2).toPlainString()
                                    + "，放款 ¥" + verdict.getReleaseAmount().setScale(2).toPlainString()
                                    + "（来源 " + verdict.getSource() + "）"));
        }
        return view;
    }

    private String voteSummary(Long caseId) {
        long total = juryTaskRepository.countByCaseId(caseId);
        if (total == 0) {
            return null;
        }
        long buyer = juryTaskRepository.countByCaseIdAndVote(caseId, PartyRole.BUYER);
        long seller = juryTaskRepository.countByCaseIdAndVote(caseId, PartyRole.SELLER);
        return "买方 " + buyer + " : " + seller + " 卖方（共 " + total + " 名陪审员）";
    }

    private EvidenceView toEvidenceView(CaseEvidence evidence) {
        EvidenceView view = new EvidenceView();
        view.setParty(evidence.getParty());
        view.setType(evidence.getType());
        view.setContent(evidence.getContent());
        view.setUrl(evidence.getUrl());
        view.setCreatedAt(evidence.getCreatedAt());
        return view;
    }

    @Transactional
    public DisputeCase withdraw(Long caseId, Long userId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.getAppellantId().equals(userId)) {
            throw new BizException("只有申请人可以撤回争议");
        }
        if (!dispute.isActive()) {
            throw new BizException("案件已结束");
        }
        if (dispute.getStatus() == CaseStatus.VERDICT) {
            throw new BizException("裁决单已生成，请等待复核结果");
        }
        TradeOrder order = orderRepository.findByIdForUpdate(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getStatus() == OrderStatus.DISPUTED) {
            order.setStatus(OrderStatus.valueOf(dispute.getFromStatus()));
            order.setUpdatedAt(LocalDateTime.now());
            orderRepository.save(order);
        }
        dispute.setStatus(CaseStatus.WITHDRAWN);
        dispute.setClosedAt(LocalDateTime.now());
        caseRepository.save(dispute);

        Long counterpart = userId.equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        if (counterpart != null) {
            notificationService.push(counterpart, "DISPUTE_WITHDRAWN",
                    "对方已撤回案件 #" + caseId + " 的争议", dispute.getOrderId());
        }
        return dispute;
    }

    public List<DisputeCase> listMine(Long userId) {
        return caseRepository.findByAppellantIdOrRespondentIdOrderByIdDesc(userId, userId);
    }

    public List<DisputeCase> listByOrder(Long orderId, Long viewerId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!viewerId.equals(order.getBuyerId()) && !viewerId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        return caseRepository.findByOrderIdOrderByIdDesc(orderId);
    }
}

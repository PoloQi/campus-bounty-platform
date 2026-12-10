package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.message.MessageRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.EvidenceView;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.dispute.dto.RelationWarning;
import com.campus.bounty.trade.AppealRepository;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.RefundClaimRepository;
import com.campus.bounty.trade.RefundClaimStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.user.Roles;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DisputeCaseService {
    /** 小法庭受理上限。超过这个金额的纠纷不交给社区自愿评审 */
    static final BigDecimal JURY_AMOUNT_LIMIT = new BigDecimal("500.00");

    /**
     * 举证答辩期：24 小时。
     *
     * <p>从 48h 收紧回 24h：双方首轮材料交齐就会立刻开审（见 {@code openVotingWhenFirstRoundReady}），
     * 这个窗口只在「有人迟迟不交」时才真正起作用，留两天等于让一个不回应的账号把案子压住两天。
     * 真要取证，页面上的举证截止时刻是明确的，24 小时够走完一轮。
     */
    static final int EVIDENCE_HOURS = 24;

    /** 每方举证轮次：首发 1 轮 + 补充 1 轮，同一轮可传多条（多图/多文件） */
    static final int MAX_EVIDENCE_ROUND = 2;

    private static final List<CaseStatus> ACTIVE_STATUSES = List.of(
            CaseStatus.OPEN, CaseStatus.EVIDENCE, CaseStatus.VOTING, CaseStatus.VERDICT);

    private final DisputeCaseRepository caseRepository;
    private final CaseEvidenceRepository evidenceRepository;
    private final VerdictRepository verdictRepository;
    private final JuryTaskRepository juryTaskRepository;
    private final TradeOrderRepository orderRepository;
    private final AppealRepository appealRepository;
    private final RefundClaimRepository refundClaimRepository;
    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final AdminAuditService adminAuditService;
    private final MessageRepository messageRepository;
    private final RuleSuggestionService ruleSuggestionService;
    private final ClaimImpactResolver claimImpactResolver;
    private final TradeOrderService orderService;
    /**
     * 举证齐即开审要由这里触发，所以争议服务要能叫得动小法庭。
     * 方向是单向的（{@link JuryService} 只依赖仓库，不认识本类），不会成环。
     */
    private final JuryService juryService;

    @Transactional
    public DisputeCase open(Long orderId, Long userId, OpenDisputeReq request) {
        return open(orderId, userId, request, null);
    }

    /**
     * @param refundClaimId 从退款协商升级而来时带上协商单 id，便于案件页回放协商经过；
     *                      卖家直接立案或管理端补录时为 null
     */
    @Transactional
    public DisputeCase open(Long orderId, Long userId, OpenDisputeReq request, Long refundClaimId) {
        if (request.reason() == null || request.reason().isBlank()) {
            throw new BizException("请说明争议事实");
        }
        /*
         * 两条输入路径与协商单一致：结构化字段（子原因 + 影响范围）优先，
         * damageLevel 只在旧客户端 / 旧调用点作为事实来源。
         * 结构化时由派生器算档位，请求里的 damageLevel 不再采信——它决定退款比例与扣分。
         * 注意 structured 只看「事实」两列：只给了诉求（旧协商单升级时会带上 remedyType）
         * 不算结构化输入，否则旧案子会被硬塞进某个默认叶子。
         */
        boolean structured = request.subReasonCode() != null || request.impactScope() != null;
        SubReasonCode subReason = null;
        ImpactScope impact = null;
        DamageLevel damage;
        if (structured) {
            if (request.subReasonCode() == null || request.impactScope() == null) {
                throw new BizException("请选择具体是哪种情况和影响范围");
            }
            subReason = claimImpactResolver.resolveSubReason(request.reasonCode(), request.subReasonCode().name());
            impact = claimImpactResolver.resolveImpact(request.impactScope().name(), subReason);
            damage = claimImpactResolver.deriveDamage(request.reasonCode(), subReason, impact);
        } else if (request.damageLevel() != null && request.damageLevel() != DamageLevel.ANY) {
            damage = request.damageLevel();
        } else {
            throw new BizException("请选择问题类型和影响范围");
        }
        RemedyType remedy = claimImpactResolver.resolveRemedy(
                request.remedyType() == null ? null : request.remedyType().name());

        CaseType caseType = request.caseType() == null ? CaseType.APPEAL : request.caseType();
        boolean afterSale = caseType == CaseType.AFTER_SALE;
        boolean reclaim = caseType == CaseType.RECLAIM;
        // 没有可用规则就别开门：这种案子注定只能原路升级，白耗双方 24 小时举证期。
        // 卖家申诉例外：它不套退款比例表（方向相反），由管理员按金额人工裁决
        if (!reclaim && !ruleSuggestionService.hasRule(request.reasonCode(), subReason, impact, damage)) {
            // 「其他」是唯一注定没有规则的叶子：明确告诉用户下一步，而不是笼统地说「档位不支持」
            throw new BizException(request.reasonCode() == ReasonCode.OTHER
                    ? "「其他问题」暂不支持小法庭，请先与对方协商，或联系管理员处理"
                    : "该争议类型不支持所选损害程度，请调整后重新发起");
        }

        TradeOrder order;
        if (afterSale) {
            // 售后走独立的入口校验：状态必须是 COMPLETED、在 7 天窗口内、还有可退余额
            order = orderService.markAfterSale(orderId, userId);
        } else if (reclaim) {
            // 卖家申诉：只认「系统超时自动退款」且没过 7 天，且这单还没申诉过
            if (caseRepository.countByOrderIdAndCaseType(orderId, CaseType.RECLAIM) > 0) {
                throw new BizException("该退款已申诉过，同一笔退款只能申诉一次");
            }
            order = orderService.markSellerReclaim(orderId, userId);
        } else {
            order = orderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new BizException("订单不存在"));
            if (order.getStatus() != OrderStatus.IN_PROGRESS && order.getStatus() != OrderStatus.CONFIRMING) {
                throw new BizException("当前订单状态不允许发起争议");
            }
        }
        boolean isBuyer = userId.equals(order.getBuyerId());
        boolean isSeller = userId.equals(order.getSellerId());
        if (!isBuyer && !isSeller) {
            throw new BizException("只有订单交易双方可以发起争议");
        }
        // 角色与场景校验要等知道「谁在发起、是不是售后」之后才能做：
        // 「买家未到场」只能接单者提，「迟到」只能在服务进行中提。
        if (structured) {
            claimImpactResolver.validateSelection(request.reasonCode(), subReason, impact,
                    isBuyer ? PartyRole.BUYER : PartyRole.SELLER, afterSale);
        }
        // 新旧两套流程不能同时跑，否则两边各改各的订单状态
        if (caseRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(orderId, ACTIVE_STATUSES).isPresent()) {
            throw new BizException("该订单已有进行中的争议");
        }
        if (refundClaimRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(
                orderId, List.of(RefundClaimStatus.PENDING)).isPresent()) {
            // 协商还没结束就立案，会留下一张永远没人答复的协商单
            throw new BizException("退款协商还在进行中，请等协商结束再申请平台介入");
        }
        if (appealRepository.findFirstByOrderIdAndStatusOrderByIdDesc(orderId, "OPEN").isPresent()) {
            throw new BizException("该订单已有进行中的申诉，请先撤回");
        }

        DisputeCase dispute = new DisputeCase();
        dispute.setOrderId(orderId);
        dispute.setCaseType(caseType);
        // 金额超过上限直接进管理员，不浪费社区评审的公信力；
        // 售后与卖家申诉一律 L3：钱已经离场，没有"再让陪审员投一次"的正当性，
        // 而且这两种都是在两个已结算的余额之间划账，需要管理员签字背责
        dispute.setStage(afterSale || reclaim || order.getAmount().compareTo(JURY_AMOUNT_LIMIT) > 0
                ? CaseStage.L3 : CaseStage.L2);
        dispute.setStatus(CaseStatus.EVIDENCE);
        // 钱已经离开托管的两种（售后、申诉）没有"回滚到某个运行态"这回事，
        // 记下他们本该回到的状态即可：售后回 COMPLETED，申诉回退款前的 CANCELLED / COMPLETED
        dispute.setFromStatus(afterSale ? OrderStatus.COMPLETED.name()
                : reclaim ? orderService.reclaimRestoreStatus(order).name() : order.getStatus().name());
        dispute.setAppellantId(userId);
        dispute.setRespondentId(isBuyer ? order.getSellerId() : order.getBuyerId());
        dispute.setAppellantRole(isBuyer ? PartyRole.BUYER : PartyRole.SELLER);
        dispute.setReasonCode(request.reasonCode());
        dispute.setDamageLevel(damage);
        dispute.setSubReasonCode(subReason);
        dispute.setImpactScope(impact);
        dispute.setRemedyType(remedy);
        dispute.setReason(request.reason().strip());
        dispute.setRefundClaimId(refundClaimId);
        dispute.setRespondDeadline(LocalDateTime.now().plusHours(EVIDENCE_HOURS));
        DisputeCase saved = caseRepository.save(dispute);

        // 只有仍然握着托管款的那种争议才把订单推进 DISPUTED：
        // 售后与申诉的钱都已经离场，订单该停在「已完成 / 已取消」，等裁决回来再动余额
        if (caseType == CaseType.APPEAL) {
            order.setStatus(OrderStatus.DISPUTED);
            order.setUpdatedAt(LocalDateTime.now());
            orderRepository.save(order);
        }

        Long counterpart = isBuyer ? order.getSellerId() : order.getBuyerId();
        if (counterpart != null) {
            notificationService.push(counterpart, noticeType(caseType),
                    switch (caseType) {
                        case AFTER_SALE -> "对方就订单 #" + orderId + " 发起售后追索，请在 "
                                + EVIDENCE_HOURS + " 小时内说明情况";
                        case RECLAIM -> "对方不服订单 #" + orderId + " 的自动退款，已申请平台复核，请在 "
                                + EVIDENCE_HOURS + " 小时内提交证据";
                        default -> "对方已就订单 #" + orderId + " 发起争议，请在 "
                                + EVIDENCE_HOURS + " 小时内提交证据";
                    },
                    orderId);
        }
        return saved;
    }

    /** 通知类型列只有 VARCHAR(24)，这里集中起名，避免哪天又写超长 */
    private String noticeType(CaseType caseType) {
        return switch (caseType) {
            case AFTER_SALE -> "AFTER_SALE_OPENED";
            case RECLAIM -> "SELLER_RECLAIM_OPENED";
            default -> "DISPUTE_OPENED";
        };
    }

    @Transactional
    public CaseEvidence submitEvidence(Long caseId, Long userId, EvidenceReq request) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isParticipant(userId)) {
            throw new BizException("只有争议双方可以提交证据");
        }
        int roundNo = request.roundNo() == null ? 1 : request.roundNo();
        if (roundNo < 1 || roundNo > MAX_EVIDENCE_ROUND) {
            throw new BizException("举证轮次只有第 1 轮和第 2 轮");
        }
        /*
         * 首发证据只在举证期提交；补充证据在仲裁开始后仍收。
         *
         * 双方首轮材料一齐就会当场开审（见下），若补充举证也只认举证期，
         * 这一轮在实际流程里永远不会被用上——按钮点得到，接口一律拒。
         * 把关的是「每方一次」和「裁决单未生成」，不是那个已经结束的时间窗。
         */
        boolean evidenceOpen = dispute.getStatus() == CaseStatus.EVIDENCE;
        boolean supplementOpen = dispute.getStatus() == CaseStatus.VOTING
                && dispute.getVerdictId() == null
                && dispute.getVoteDeadline() != null
                && dispute.getVoteDeadline().isAfter(LocalDateTime.now());
        if (!evidenceOpen && !(supplementOpen && roundNo == MAX_EVIDENCE_ROUND)) {
            throw new BizException(!evidenceOpen && supplementOpen
                    ? "仲裁已开始，只能提交补充证据"
                    : "举证期已结束，不能再提交");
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

        PartyRole party = dispute.roleOf(userId);
        long submittedRoundTwo = evidenceRepository.countByCaseIdAndPartyAndRoundNo(caseId, party, MAX_EVIDENCE_ROUND);
        if (roundNo == 1 && submittedRoundTwo > 0) {
            throw new BizException("已提交过补充举证，不能再回到第 1 轮");
        }
        if (roundNo == MAX_EVIDENCE_ROUND && submittedRoundTwo > 0) {
            throw new BizException("补充举证每方只有一次机会");
        }

        CaseEvidence evidence = new CaseEvidence();
        evidence.setCaseId(caseId);
        evidence.setUploaderId(userId);
        evidence.setParty(party);
        evidence.setType(request.type());
        evidence.setContent(content);
        evidence.setUrl(url);
        evidence.setRoundNo(roundNo);
        CaseEvidence saved = evidenceRepository.save(evidence);

        Long counterpart = userId.equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        if (counterpart != null) {
            notificationService.push(counterpart, "DISPUTE_EVIDENCE",
                    "对方就订单 #" + dispute.getOrderId() + " 的争议提交了新证据", dispute.getOrderId());
        }
        // 双方首轮材料齐 ⟶ 48 小时仲裁窗口从现在开始计时，不再干等举证截止
        openVotingWhenFirstRoundReady(dispute);
        return saved;
    }

    /**
     * 双方都交过首轮材料就当场开审。
     *
     * <p>旧流程是「举证 48h 到期 → 再开 48h 仲裁」，双方当晚就把材料交齐也要白等两天；
     * 现在改成材料齐即进仲裁，把等待还给真正需要等待的那一半。
     * 只有一方交（或都不交）时仍由 {@link DisputeScheduler} 在到期时兜底，
     * 否则一个不回应的账号就能把案子永远钉在举证期。
     */
    private void openVotingWhenFirstRoundReady(DisputeCase dispute) {
        if (dispute.getStage() != CaseStage.L2 || dispute.getStatus() != CaseStatus.EVIDENCE) {
            return;
        }
        if (!firstRoundReady(dispute.getId())) {
            return;
        }
        // 金额上限、层级、状态在这里都已满足；若仍抛错，说明数据本身不自洽，宁可让提交失败也不要吞掉
        juryService.openVoting(dispute.getId());
    }

    private boolean firstRoundReady(Long caseId) {
        return hasFirstRound(caseId, PartyRole.BUYER) && hasFirstRound(caseId, PartyRole.SELLER);
    }

    private boolean hasFirstRound(Long caseId, PartyRole party) {
        return evidenceRepository.countByCaseIdAndPartyAndRoundNo(caseId, party, 1) > 0;
    }

    /**
     * 举证到期时给被诉方打「逾期未答辩」标记。
     *
     * <p>逾期不等于直接判负——只是视为放弃抗辩，裁决时会写进理由。
     * 真正判负仍然是规则库的事，否则又变成了「谁没上线谁输」。
     *
     * <p>幂等：定时器每轮都会扫到同一批到期案件，重复盖章没有意义。
     */
    @Transactional
    public void markLateRespond(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.isLateRespond() || dispute.getRespondentId() == null) {
            return;
        }
        long respondentEvidence = evidenceRepository.countByCaseIdAndParty(
                caseId, dispute.roleOf(dispute.getRespondentId()));
        if (respondentEvidence > 0) {
            return;
        }
        dispute.setLateRespond(true);
        caseRepository.save(dispute);
    }

    /**
     * 举证到期但案子还没进小法庭（L3 及以上）：转管理员，不替人做决定。
     *
     * <p>幂等：非举证中状态直接返回，避免定时器重复扫描时把已升级的案件再改一次。
     */
    @Transactional
    public void escalateEvidenceDeadline(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.EVIDENCE) {
            return;
        }
        dispute.setStatus(CaseStatus.ESCALATED);
        caseRepository.save(dispute);
    }

    /**
     * 揭示真实身份。只有超管能调用，且每次揭示都写入审计。
     *
     * <p>必须是可写事务：{@link AdminAuditService#record} 是 MANDATORY 传播，
     * 没有活动事务会直接抛异常。
     */
    @Transactional
    public Long revealIdentity(Long caseId, Long adminId, String reason) {
        String note = reason == null ? "" : reason.strip();
        if (note.length() < 4) {
            throw new BizException("请填写揭示真实身份的理由（至少 4 个字）");
        }
        if (note.length() > 200) {
            throw new BizException("理由不超过 200 字");
        }
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        adminAuditService.record(adminId, "REVEAL_IDENTITY", "CASE", caseId,
                "订单 #" + dispute.getOrderId() + " · " + note);
        return dispute.getOrderId();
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
        boolean staff = viewerId != null && userRepository.findById(viewerId)
                .map(user -> Roles.isStaff(user.getRole())).orElse(false);
        if (!participant && !juror && !staff) {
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
        view.setRefundedAmount(order.getRefundedAmount());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        view.setAppellantParty(dispute.getAppellantRole());
        view.setRespondDeadline(dispute.getRespondDeadline());
        view.setVoteDeadline(dispute.getVoteDeadline());
        view.setCreatedAt(dispute.getCreatedAt());
        view.setClosedAt(dispute.getClosedAt());
        view.setLiability(dispute.getLiability());
        view.setDamageLevel(dispute.getDamageLevel());
        view.setSubReasonCode(dispute.getSubReasonCode());
        view.setImpactScope(dispute.getImpactScope());
        view.setRemedyType(dispute.getRemedyType());
        view.setRuleCode(dispute.getRuleCode());
        view.setRuleVersion(dispute.getRuleVersion());
        view.setLiabilityNote(dispute.getLiabilityNote());
        view.setLateRespond(dispute.isLateRespond());
        view.setAppealDeadline(dispute.getAppealDeadline());
        // 倒计时以服务端时间为准：用户机器时钟随手一改，7 天窗口就多出或少掉几小时
        view.setServerNow(LocalDateTime.now());

        view.setParticipant(participant);
        view.setMyRole(participant ? dispute.roleOf(viewerId) : null);
        boolean evidenceStage = dispute.getStatus() == CaseStatus.EVIDENCE;
        boolean votingStage = dispute.getStatus() == CaseStatus.VOTING && dispute.getVerdictId() == null;
        view.setCanSubmitEvidence(participant && (evidenceStage || votingStage));
        view.setCanSubmitFirstRound(participant && evidenceStage);
        view.setFirstRoundReady(firstRoundReady(caseId));
        if (participant) {
            PartyRole mine = dispute.roleOf(viewerId);
            PartyRole other = mine == PartyRole.BUYER ? PartyRole.SELLER : PartyRole.BUYER;
            boolean mineIn = hasFirstRound(caseId, mine);
            view.setMyFirstRoundSubmitted(mineIn);
            view.setCounterpartFirstRoundSubmitted(hasFirstRound(caseId, other));
            view.setCanSubmitSupplement(participant && (evidenceStage || votingStage)
                    && evidenceRepository.countByCaseIdAndPartyAndRoundNo(caseId, mine, MAX_EVIDENCE_ROUND) == 0);
        }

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
        view.setRoundNo(evidence.getRoundNo());
        view.setCreatedAt(evidence.getCreatedAt());
        return view;
    }

    @Transactional
    public DisputeCase withdraw(Long caseId, Long userId) {
        // 加锁顺序统一为「订单 → 案件」：先无锁读一次拿到 orderId，
        // 反序加锁会和 execute / handle 交叉成环，而这种死锁只在并发下出现
        Long orderId = caseRepository.findOrderIdById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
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
        if (dispute.getCaseType() == CaseType.AFTER_SALE) {
            orderService.restoreFromAfterSale(order.getId());
        } else if (dispute.getCaseType() == CaseType.RECLAIM) {
            // 撤案等于卖家放弃追回：退款结果原样保留，订单回到退款前的状态
            orderService.restoreFromReclaim(order.getId(), OrderStatus.valueOf(dispute.getFromStatus()));
        } else if (order.getStatus() == OrderStatus.DISPUTED) {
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
                    "对方已撤回订单 #" + dispute.getOrderId() + " 的争议", dispute.getOrderId());
        }
        return dispute;
    }

    public List<DisputeCase> listMine(Long userId) {
        return caseRepository.findByAppellantIdOrRespondentIdOrderByIdDesc(userId, userId);
    }

    /**
     * 助手用：我参与的最近若干条案件。
     *
     * <p>刻意<b>不</b>复用 {@link #view}：案件详情要拉举证、裁决、时间线与陪审任务，
     * 一次五到七条查询，而助手只需要「阶段 / 状态 / 截止时间」这几个字段。
     */
    public List<DisputeCase> listMineForAssistant(Long userId, int limit) {
        int safe = Math.max(1, Math.min(20, limit));
        return caseRepository.findByAppellantIdOrRespondentIdOrderByIdDesc(userId, userId,
                PageRequest.of(0, safe));
    }

    /**
     * 当事人否决权：每方一次，无理由更换裁判者。
     *
     * <p>这是整套公平性设计里最便宜也最有效的一环。系统只能算出可观测的关系
     * （有交易、常私信），室友、老乡、社团这些关系在数据里根本不存在；
     * 而当事人自己知道。把"谁该回避"的判断权分一半给他们，比任何关系图谱都管用。
     */
    @Transactional
    public DisputeCase challenge(Long caseId, Long userId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isParticipant(userId)) {
            throw new BizException("只有争议双方可以申请更换裁判者");
        }
        if (dispute.getStatus() == CaseStatus.VOTING || dispute.getStatus() == CaseStatus.VERDICT) {
            throw new BizException("投票已开始，不能再更换裁判者");
        }
        if (!dispute.isActive() || dispute.getStatus() == CaseStatus.RESOLVED) {
            throw new BizException("案件已结束");
        }
        boolean buyer = dispute.roleOf(userId) == PartyRole.BUYER;
        if (buyer ? dispute.isBuyerChallengeUsed() : dispute.isSellerChallengeUsed()) {
            throw new BizException("每方只有一次更换裁判者的机会，你已使用过");
        }
        if (buyer) {
            dispute.setBuyerChallengeUsed(true);
        } else {
            dispute.setSellerChallengeUsed(true);
        }

        // 旧随机任务兼容清理；自愿评审在投票开始后本就不允许否决。
        List<JuryTask> tasks = juryTaskRepository.findByCaseIdOrderByIdAsc(caseId);
        if (!tasks.isEmpty()) {
            juryTaskRepository.deleteAll(tasks);
            dispute.setStatus(CaseStatus.EVIDENCE);
            dispute.setVoteDeadline(null);
        }
        dispute.setAssigneeId(null);
        caseRepository.save(dispute);

        Long counterpart = userId.equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        if (counterpart != null) {
            notificationService.push(counterpart, "DISPUTE_CHALLENGE",
                    "对方已申请更换本案裁判者，将重新指定承办人", dispute.getOrderId());
        }
        return dispute;
    }

    /**
     * 关联预警：检查这一批陪审员里有没有人与当事人有可观测关联。
     * 只返回任务 id 与原因，不返回身份——管理员需要判断的是"这一票要不要作废"。
     */
    public RelationWarning relations(Long caseId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        List<Long> parties = new ArrayList<>();
        parties.add(dispute.getAppellantId());
        if (dispute.getRespondentId() != null) {
            parties.add(dispute.getRespondentId());
        }
        Set<Long> tradeLinked = new HashSet<>(orderRepository.findCounterparties(parties));
        LocalDateTime since = LocalDateTime.now().minusDays(90);

        RelationWarning warning = new RelationWarning();
        for (JuryTask task : juryTaskRepository.findByCaseIdOrderByIdAsc(caseId)) {
            Long juror = task.getJurorId();
            if (tradeLinked.contains(juror)) {
                warning.getFlags().add(flag(task.getId(), "TRADE_HISTORY"));
                continue;
            }
            for (Long party : parties) {
                if (!party.equals(juror) && messageRepository.countBetweenSince(juror, party, since) >= 10) {
                    warning.getFlags().add(flag(task.getId(), "FREQUENT_CHAT"));
                    break;
                }
            }
        }
        warning.setSummary(warning.getFlags().isEmpty()
                ? "未发现陪审员与当事人存在可观测关联"
                : "发现 " + warning.getFlags().size() + " 名陪审员与当事人存在关联记录，建议管理员复核关联预警");
        return warning;
    }

    private RelationWarning.Flag flag(Long taskId, String reason) {
        RelationWarning.Flag flag = new RelationWarning.Flag();
        flag.setTaskId(taskId);
        flag.setReason(reason);
        return flag;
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

package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.JuryTaskView;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 校园小法庭：随机抽人、盲投、计票、超时流判。
 *
 * <p>它解决的不是"谁更懂规则"，而是"一个人说了算"。
 * 当事人不知道另外四个人是谁，也没法挨个打招呼；收买五个人的成本远高于收买一个管理员。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JuryService {
    /** 陪审人数，不足则降为 3 人，再不足直接升级 L3 */
    static final int JURY_SIZE = 5;
    static final int JURY_MIN = 3;

    /** 投票时限 */
    static final int VOTE_HOURS = 24;

    /** 入池门槛：至少完成过 3 笔订单，证明他真的用过这个平台 */
    static final long MIN_COMPLETED_ORDERS = 3;

    /** 连续缺席多少次暂停陪审资格 */
    static final int MAX_CONSECUTIVE_MISSED = 3;
    static final int SUSPEND_DAYS = 30;

    private final DisputeCaseRepository caseRepository;
    private final JuryTaskRepository taskRepository;
    private final JurorStatRepository statRepository;
    private final VerdictRepository verdictRepository;
    private final TradeOrderRepository orderRepository;
    private final VerdictService verdictService;
    private final NotificationService notificationService;

    /**
     * 抽陪审团。返回实际抽到的人数；抽不满 3 人时案件升级 L3，不让它无限期挂着。
     */
    @Transactional
    public int assign(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.EVIDENCE && dispute.getStatus() != CaseStatus.OPEN) {
            throw new BizException("当前案件状态不能开小法庭");
        }
        if (dispute.getStage() != CaseStage.L2) {
            throw new BizException("该案件不在小法庭层级");
        }
        if (taskRepository.countByCaseId(caseId) > 0) {
            throw new BizException("该案件已经抽过陪审团");
        }

        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getAmount().compareTo(DisputeCaseService.JURY_AMOUNT_LIMIT) > 0) {
            throw new BizException("金额超过小法庭受理上限，请转管理员处理");
        }

        List<Long> jurors = drawJurors(dispute);
        if (jurors.size() < JURY_MIN) {
            escalate(dispute, "可抽陪审员不足 " + JURY_MIN + " 人");
            return jurors.size();
        }

        LocalDateTime expireAt = LocalDateTime.now().plusHours(VOTE_HOURS);
        for (Long jurorId : jurors) {
            JuryTask task = new JuryTask();
            task.setCaseId(caseId);
            task.setJurorId(jurorId);
            task.setAssignedAt(LocalDateTime.now());
            task.setExpireAt(expireAt);
            taskRepository.save(task);
            notificationService.push(jurorId, "JURY_ASSIGNED",
                    "你被抽中评审案件 #" + caseId + "，请在 " + VOTE_HOURS + " 小时内独立投票", dispute.getOrderId());
        }
        dispute.setStatus(CaseStatus.VOTING);
        dispute.setVoteDeadline(expireAt);
        caseRepository.save(dispute);
        return jurors.size();
    }

    /** 候选池排除：当事人本人 + 与当事人有历史交易的人 */
    private List<Long> drawJurors(DisputeCase dispute) {
        List<Long> parties = new ArrayList<>();
        parties.add(dispute.getAppellantId());
        if (dispute.getRespondentId() != null) {
            parties.add(dispute.getRespondentId());
        }
        List<Long> excluded = new ArrayList<>(parties);
        excluded.addAll(orderRepository.findCounterparties(parties));
        // 空集合会让 not in () 变成语法错误，塞一个不存在的 id 兜底
        if (excluded.isEmpty()) {
            excluded.add(-1L);
        }
        return statRepository.drawJurors(MIN_COMPLETED_ORDERS, LocalDateTime.now(), excluded,
                PageRequest.of(0, JURY_SIZE));
    }

    /**
     * 投票。不可撤销、不可改票、不看票数。
     * 锁案件行而不是任务行，是为了让"某方达到票数"与"生成裁决单"在同一个串行段里发生，
     * 否则两名陪审员同时投下关键票会各自生成一张裁决单。
     */
    @Transactional
    public JuryTask vote(Long taskId, Long jurorId, PartyRole vote, String reason) {
        if (vote == null) {
            throw new BizException("请选择支持买方还是卖方");
        }
        JuryTask task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new BizException("陪审任务不存在"));
        if (!task.getJurorId().equals(jurorId)) {
            throw new BizException("这不是你的陪审任务");
        }
        if (task.hasVoted()) {
            throw new BizException("你已经投过票，投票不可修改");
        }
        if (task.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BizException("投票已截止");
        }
        DisputeCase dispute = caseRepository.findByIdForUpdate(task.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING) {
            throw new BizException("案件当前不在投票阶段");
        }

        task.setVote(vote);
        task.setVotedAt(LocalDateTime.now());
        task.setReason(reason == null ? null : reason.strip().substring(0, Math.min(300, reason.strip().length())));
        JuryTask saved = taskRepository.save(task);

        JurorStat stat = statOf(jurorId);
        stat.setVotedCount(stat.getVotedCount() + 1);
        stat.setConsecutiveMissed(0);
        statRepository.save(stat);

        tallyIfSettled(dispute);
        return saved;
    }

    private void tallyIfSettled(DisputeCase dispute) {
        if (dispute.getStatus() != CaseStatus.VOTING) {
            return;
        }
        int size = (int) taskRepository.countByCaseId(dispute.getId());
        if (size == 0) {
            return;
        }
        long buyer = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.BUYER);
        long seller = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.SELLER);
        int required = size / 2 + 1;
        if (buyer >= required || seller >= required) {
            conclude(dispute, size, buyer, seller);
        }
    }

    /** 计票并生成裁决单。买方胜 = 全额退款；卖方胜 = 全额放款 */
    private void conclude(DisputeCase dispute, int size, long buyerVotes, long sellerVotes) {
        if (buyerVotes == sellerVotes) {
            escalate(dispute, "票数持平：" + buyerVotes + " : " + sellerVotes);
            return;
        }
        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        BigDecimal amount = order.getAmount();
        boolean buyerWins = buyerVotes > sellerVotes;
        BigDecimal refund = buyerWins ? amount : BigDecimal.ZERO;
        BigDecimal release = buyerWins ? BigDecimal.ZERO : amount;
        String comment = "小法庭 " + size + " 名陪审员投票，买方 " + buyerVotes + " : " + sellerVotes + " 卖方，"
                + (buyerWins ? "支持退款" : "支持放款");

        verdictService.createAutoReviewed(dispute.getId(), release, refund, dispute.getReasonCode(), comment);
        // createAutoReviewed 已把案件置为 VERDICT，这里只补投票一致率。
        // 未投的人不记缺席——案件提前结案不等于他们失职，缺席只在超时流判时算。
        recordAgreement(dispute.getId(), buyerWins ? PartyRole.BUYER : PartyRole.SELLER);
        log.info("Jury case {} settled: buyer {} vs seller {}", dispute.getId(), buyerVotes, sellerVotes);
    }

    /** 与终局一致则 agree_count +1，这是淘汰"闭眼投票"的唯一依据 */
    private void recordAgreement(Long caseId, PartyRole winner) {
        for (JuryTask task : taskRepository.findByCaseIdOrderByIdAsc(caseId)) {
            if (task.hasVoted() && task.getVote() == winner) {
                JurorStat stat = statOf(task.getJurorId());
                stat.setAgreeCount(stat.getAgreeCount() + 1);
                statRepository.save(stat);
            }
        }
    }

    /** 超时未投的记为缺席，连续 3 次暂停 30 天 */
    private void markMissing(DisputeCase dispute) {
        for (JuryTask task : taskRepository.findByCaseIdOrderByIdAsc(dispute.getId())) {
            if (!task.hasVoted()) {
                JurorStat stat = statOf(task.getJurorId());
                stat.setMissedCount(stat.getMissedCount() + 1);
                stat.setConsecutiveMissed(stat.getConsecutiveMissed() + 1);
                if (stat.getConsecutiveMissed() >= MAX_CONSECUTIVE_MISSED) {
                    stat.setSuspendedUntil(LocalDateTime.now().plusDays(SUSPEND_DAYS));
                    stat.setConsecutiveMissed(0);
                }
                statRepository.save(stat);
            }
        }
    }

    private void escalate(DisputeCase dispute, String why) {
        dispute.setStatus(CaseStatus.ESCALATED);
        dispute.setStage(CaseStage.L3);
        caseRepository.save(dispute);
        log.info("Case {} escalated to L3: {}", dispute.getId(), why);
        notificationService.push(dispute.getAppellantId(), "DISPUTE_ESCALATED",
                "案件 #" + dispute.getId() + " 已转管理员处理：" + why, dispute.getOrderId());
        if (dispute.getRespondentId() != null) {
            notificationService.push(dispute.getRespondentId(), "DISPUTE_ESCALATED",
                    "案件 #" + dispute.getId() + " 已转管理员处理：" + why, dispute.getOrderId());
        }
    }

    /**
     * 投票截止处理。已投票的按多数流判；一票未投则不猜，直接升级——
     * 让"没人愿意审"变成显式的管理员待办，而不是自动给某个随机结果。
     */
    @Transactional
    public void sweepExpired(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING) {
            return;
        }
        if (dispute.getVoteDeadline() != null && dispute.getVoteDeadline().isAfter(LocalDateTime.now())) {
            return;
        }
        int size = (int) taskRepository.countByCaseId(caseId);
        long buyer = taskRepository.countByCaseIdAndVote(caseId, PartyRole.BUYER);
        long seller = taskRepository.countByCaseIdAndVote(caseId, PartyRole.SELLER);
        markMissing(dispute);
        if (buyer + seller == 0) {
            escalate(dispute, "投票期结束仍无人投票");
            return;
        }
        conclude(dispute, size, buyer, seller);
    }

    private JurorStat statOf(Long userId) {
        return statRepository.findByUserId(userId).orElseGet(() -> {
            JurorStat stat = new JurorStat();
            stat.setUserId(userId);
            return statRepository.save(stat);
        });
    }

    public List<JuryTaskView> myTasks(Long jurorId) {
        return taskRepository.findByJurorIdAndVoteIsNullOrderByExpireAtAsc(jurorId).stream()
                .map(this::toView).collect(Collectors.toList());
    }

    private JuryTaskView toView(JuryTask task) {
        JuryTaskView view = new JuryTaskView();
        view.setTaskId(task.getId());
        view.setCaseId(task.getCaseId());
        view.setExpireAt(task.getExpireAt());
        view.setVoted(task.hasVoted());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        caseRepository.findById(task.getCaseId()).ifPresent(dispute -> {
            view.setReasonCode(dispute.getReasonCode().name());
            view.setReason(dispute.getReason());
            orderRepository.findById(dispute.getOrderId())
                    .ifPresent(order -> view.setAmount(order.getAmount()));
        });
        return view;
    }

    /** 投票前校验：该陪审员在这案子上确实有待投任务 */
    public boolean hasPendingTask(Long caseId, Long jurorId) {
        return taskRepository.findByCaseIdAndJurorId(caseId, jurorId)
                .map(task -> !task.hasVoted()).orElse(false);
    }

    public List<Verdict> verdicts(Long caseId) {
        return verdictRepository.findByCaseIdOrderByIdDesc(caseId);
    }
}

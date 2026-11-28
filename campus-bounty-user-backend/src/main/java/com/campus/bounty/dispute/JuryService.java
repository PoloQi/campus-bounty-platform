package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.dispute.dto.EvidenceView;
import com.campus.bounty.dispute.dto.JuryCaseView;
import com.campus.bounty.dispute.dto.JuryEligibilityView;
import com.campus.bounty.dispute.dto.JuryPublicCaseView;
import com.campus.bounty.dispute.dto.JuryPublicReviewView;
import com.campus.bounty.dispute.dto.JuryReviewView;
import com.campus.bounty.dispute.dto.JuryTaskView;
import com.campus.bounty.dispute.dto.JuryVoteResult;
import com.campus.bounty.dispute.dto.RuleMatch;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 校园小法庭：公开待评案件、自愿投票、固定三票定案与三天匿名公示。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JuryService {
    static final int JURY_SIZE = 5;
    static final int REQUIRED_VOTES = 3;
    static final int VOTE_HOURS = 24;
    static final int PUBLIC_DAYS = 3;
    static final long MIN_COMPLETED_ORDERS = 3;
    static final int MAX_CONSECUTIVE_MISSED = 3;
    /** 评审门槛：评价分与履约分。刻意不含 verify_status（PB-55 已砍，校园内使用） */
    static final BigDecimal MIN_REPUTE = new BigDecimal("4.0");
    static final int SUSPEND_DAYS = 30;

    private final DisputeCaseRepository caseRepository;
    private final JuryTaskRepository taskRepository;
    private final JurorStatRepository statRepository;
    private final VerdictRepository verdictRepository;
    private final TradeOrderRepository orderRepository;
    private final CaseEvidenceRepository evidenceRepository;
    private final UserRepository userRepository;
    private final VerdictService verdictService;
    private final NotificationService notificationService;
    private final JuryRewardService rewardService;
    private final RuleSuggestionService suggestionService;
    private final FulfilService fulfilService;
    private final EntityManager entityManager;

    /** 举证结束后开放案件池，不再给任何用户随机派发任务。 */
    @Transactional
    public int openVoting(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.EVIDENCE && dispute.getStatus() != CaseStatus.OPEN) {
            throw new BizException("当前案件状态不能开小法庭");
        }
        if (dispute.getStage() != CaseStage.L2) {
            throw new BizException("该案件不在小法庭层级");
        }
        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getAmount().compareTo(DisputeCaseService.JURY_AMOUNT_LIMIT) > 0) {
            throw new BizException("金额超过小法庭受理上限，请转管理员处理");
        }
        dispute.setStatus(CaseStatus.VOTING);
        dispute.setVoteDeadline(LocalDateTime.now().plusHours(VOTE_HOURS));
        caseRepository.save(dispute);
        // 陪审是自愿报名，开审时通常还没人接手，返回 0 是正常结果
        return (int) taskRepository.countByCaseId(caseId);
    }

    public JuryEligibilityView eligibility(Long userId) {
        String rejection = globalDisqualification(userId);
        BigDecimal today = rewardService.todayGranted(userId);
        FulfilService.Summary credit = fulfilService.summaryOf(userId);
        JuryEligibilityView view = new JuryEligibilityView();
        view.setReputeScore(credit.repute());
        view.setFulfilPoints(credit.fulfilPoints());
        view.setShowScore(credit.showScore());
        view.setEligible(rejection == null);
        view.setMessage(rejection == null ? "你已获得自愿评审资格" : rejection);
        view.setRewardAmount(rewardService.rewardAmount());
        view.setDailyRewardCap(rewardService.dailyRewardCap());
        view.setTodayRewardAmount(today);
        view.setRemainingRewardAmount(rewardService.dailyRewardCap().subtract(today).max(BigDecimal.ZERO));
        return view;
    }

    public List<JuryCaseView> openCases(Long userId) {
        if (globalDisqualification(userId) != null) {
            return List.of();
        }
        return caseRepository.findByStageAndStatusAndVoteDeadlineAfterAndVerdictIdIsNullOrderByVoteDeadlineAsc(
                        CaseStage.L2, CaseStatus.VOTING, LocalDateTime.now()).stream()
                .filter(item -> taskRepository.countByCaseId(item.getId()) < JURY_SIZE)
                .filter(item -> taskRepository.findByCaseIdAndJurorId(item.getId(), userId).isEmpty())
                .filter(item -> caseDisqualification(item, userId) == null)
                .map(item -> juryCaseView(item, userId, false))
                .collect(Collectors.toList());
    }

    public JuryCaseView juryCase(Long caseId, Long userId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING || dispute.getVerdictId() != null
                || dispute.getVoteDeadline() == null || !dispute.getVoteDeadline().isAfter(LocalDateTime.now())) {
            throw new BizException("案件不在可自愿评审的时间范围内");
        }
        String rejection = caseDisqualification(dispute, userId);
        if (rejection != null) {
            throw new BizException(rejection);
        }
        return juryCaseView(dispute, userId, true);
    }

    public List<JuryReviewView> myReviews(Long userId) {
        return taskRepository.findByJurorIdOrderByIdDesc(userId).stream().map(task -> {
            JuryReviewView view = new JuryReviewView();
            view.setTaskId(task.getId());
            view.setCaseId(task.getCaseId());
            view.setVote(task.getVote());
            view.setReason(task.getReason());
            view.setVotedAt(task.getVotedAt());
            view.setExpireAt(task.getExpireAt());
            view.setRewardStatus(task.getRewardStatus());
            view.setRewardAmount(task.getRewardAmount());
            caseRepository.findById(task.getCaseId()).ifPresent(dispute -> {
                view.setReasonCode(dispute.getReasonCode().name());
                view.setCaseStatus(dispute.getStatus().name());
                orderRepository.findById(dispute.getOrderId())
                        .ifPresent(order -> view.setAmount(order.getAmount()));
            });
            return view;
        }).collect(Collectors.toList());
    }

    /** 投票即参评。案件锁串行化席位、第三票与裁决生成，钱包锁保护奖励日限额。 */
    @Transactional
    public JuryVoteResult vote(Long caseId, Long jurorId, PartyRole vote, String reason) {
        if (vote == null) {
            throw new BizException("请选择支持买方还是卖方");
        }
        if (reason == null || reason.isBlank()) {
            throw new BizException("请填写评审理由");
        }
        String cleanReason = reason.strip();
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        JuryTask existing = taskRepository.findByCaseIdAndJurorId(caseId, jurorId).orElse(null);
        if (existing != null && existing.hasVoted()) {
            if (existing.getVote() == vote && Objects.equals(existing.getReason(), cleanReason)) {
                return voteResult(existing);
            }
            throw new BizException("你已经投过票，投票不可修改");
        }
        if (dispute.getStatus() != CaseStatus.VOTING || dispute.getStage() != CaseStage.L2
                || dispute.getVerdictId() != null) {
            throw new BizException("案件当前不在自愿评审阶段");
        }
        LocalDateTime now = LocalDateTime.now();
        if (dispute.getVoteDeadline() == null || !dispute.getVoteDeadline().isAfter(now)) {
            throw new BizException("投票已截止");
        }
        String rejection = caseDisqualification(dispute, jurorId);
        if (rejection != null) {
            throw new BizException(rejection);
        }
        if (existing == null && taskRepository.countByCaseId(caseId) >= JURY_SIZE) {
            throw new BizException("本案评审席位已满");
        }

        JuryTask task = existing == null ? new JuryTask() : existing;
        task.setCaseId(caseId);
        task.setJurorId(jurorId);
        task.setVote(vote);
        task.setReason(cleanReason);
        task.setAssignedAt(now);
        task.setVotedAt(now);
        task.setExpireAt(dispute.getVoteDeadline());
        task = taskRepository.saveAndFlush(task);

        rewardService.grant(task, dispute.getOrderId());
        tallyIfSettled(dispute);
        JurorStat stat = statOf(jurorId);
        stat.setVotedCount(stat.getVotedCount() + 1);
        stat.setConsecutiveMissed(0);
        statRepository.save(stat);
        return voteResult(task);
    }

    /** 已有随机任务的兼容入口；新流程不会再创建这种待投任务。 */
    @Transactional
    public JuryTask voteLegacy(Long taskId, Long jurorId, PartyRole vote, String reason) {
        if (vote == null || reason == null || reason.isBlank()) {
            throw new BizException("请选择支持方并填写评审理由");
        }
        JuryTask task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new BizException("陪审任务不存在"));
        if (!task.getJurorId().equals(jurorId) || task.hasVoted()) {
            throw new BizException("任务不存在或投票不可修改");
        }
        DisputeCase dispute = caseRepository.findByIdForUpdate(task.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING || !task.getExpireAt().isAfter(LocalDateTime.now())) {
            throw new BizException("投票已截止");
        }
        task.setVote(vote);
        task.setReason(reason.strip());
        task.setVotedAt(LocalDateTime.now());
        JuryTask saved = taskRepository.saveAndFlush(task);
        rewardService.grant(saved, dispute.getOrderId());
        JurorStat stat = statOf(jurorId);
        stat.setVotedCount(stat.getVotedCount() + 1);
        stat.setConsecutiveMissed(0);
        statRepository.save(stat);
        tallyIfSettled(dispute);
        return saved;
    }

    private JuryVoteResult voteResult(JuryTask task) {
        JuryVoteResult result = new JuryVoteResult();
        result.setTaskId(task.getId());
        result.setCaseId(task.getCaseId());
        result.setVote(task.getVote());
        result.setRewardStatus(task.getRewardStatus());
        result.setRewardAmount(task.getRewardAmount());
        return result;
    }

    private void tallyIfSettled(DisputeCase dispute) {
        if (dispute.getStatus() != CaseStatus.VOTING) {
            return;
        }
        long buyer = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.BUYER);
        long seller = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.SELLER);
        if (buyer >= REQUIRED_VOTES || seller >= REQUIRED_VOTES) {
            try {
                conclude(dispute, buyer, seller);
            } catch (BizException noRule) {
                // 第三票已经落库、评审奖励已经发出。判不了责是这个案子的命，不是投票人的错——
                // 抛出去会让这一票连同奖励一起回滚，投票人会以为自己没投成功。
                escalate(dispute, "未找到适用的判责规则，转管理员处理：" + noRule.getMessage());
            }
        }
    }

    /**
     * 小法庭只定「谁担责」，赔多少由规则库算。
     *
     * <p>陪审员判断的是事实与责任，不是金额刻度——让他们直接选金额，等于让五个路人
     * 各自定一个百分比，同一件事每次判出来都不一样。规则比例让结论可复现。
     */
    private void conclude(DisputeCase dispute, long buyerVotes, long sellerVotes) {
        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        boolean buyerWins = buyerVotes >= REQUIRED_VOTES;
        PartyRole winner = buyerWins ? PartyRole.BUYER : PartyRole.SELLER;
        // party_role 记的是违约方：陪审支持买家 => 卖家违约
        RuleParty atFault = buyerWins ? RuleParty.SELLER : RuleParty.BUYER;
        RuleMatch rule = suggestionService.matchFor(
                dispute.getReasonCode(), dispute.getDamageLevel(), atFault);

        BigDecimal amount = order.getAmount();
        BigDecimal refund = amount.multiply(rule.ratio()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal release = amount.subtract(refund);
        String comment = "小法庭自愿评审，买方 " + buyerVotes + " : " + sellerVotes + " 卖方，"
                + "认定 " + rule.liability() + " 担责，按规则 " + rule.ruleCode()
                + " 退款 " + refund.toPlainString() + "，放款 " + release.toPlainString();
        verdictService.createAutoReviewed(dispute.getId(), release, refund, dispute.getReasonCode(), comment,
                new VerdictFacts(rule.liability(), dispute.getDamageLevel(),
                        rule.ruleCode(), rule.ruleVersion(), rule.ratio()));
        recordAgreement(dispute.getId(), winner);
        log.info("Jury case {} settled: buyer {} vs seller {}, rule {} ratio {}",
                dispute.getId(), buyerVotes, sellerVotes, rule.ruleCode(), rule.ratio());
    }

    private void recordAgreement(Long caseId, PartyRole winner) {
        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(caseId).stream()
                .filter(JuryTask::hasVoted)
                .sorted(java.util.Comparator.comparing(JuryTask::getJurorId))
                .toList();
        for (JuryTask task : tasks) {
            // 评审事实统一在定案这一刻记录：投票时案件通常还没结论，
            // 那时既不知道谁「投中」，也会让同一案件同一个人留下两条互相矛盾的记录
            fulfilService.recordJuryFact(task.getJurorId(), caseId, task.getVote() == winner);
            if (task.getVote() == winner) {
                JurorStat stat = statOf(task.getJurorId());
                stat.setAgreeCount(stat.getAgreeCount() + 1);
                statRepository.save(stat);
            }
        }
    }

    /** 自愿评审没有待投义务；此方法只处理旧随机任务的历史缺席记录。 */
    private void markLegacyMissing(DisputeCase dispute) {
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

    @Transactional
    public void sweepExpired(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING || dispute.getVoteDeadline() == null
                || dispute.getVoteDeadline().isAfter(LocalDateTime.now())) {
            return;
        }
        markLegacyMissing(dispute);
        escalate(dispute, "评审期结束时买方或卖方均未达到 " + REQUIRED_VOTES + " 票");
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

    private String globalDisqualification(Long userId) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !"STUDENT".equals(user.getRole()) || !"ACTIVE".equals(user.getStatus())) {
            return "当前账号不具备评审资格";
        }
        if (statRepository.countCompletedOrders(userId) < MIN_COMPLETED_ORDERS) {
            return "完成至少 3 笔订单后才可参与评审";
        }
        // S6 起门槛用真实分数。注意用的是<b>算分值</b>而不是「展示分」：
        // 一个 0 条评价的人算分值恰为先验 4.00，刚好过线——这是设计，
        // 否则门槛会在一夜之间把所有人都挡在外面。
        // 反过来，长期被差评的人即使完成单数够也进不来。
        FulfilService.Summary credit = fulfilService.summaryOf(userId);
        if (credit.repute().compareTo(MIN_REPUTE) < 0) {
            return "评价分不足 " + MIN_REPUTE.toPlainString() + "，暂不能参与评审";
        }
        if (!credit.tier().juryAllowed()) {
            // 数字取自档位定义本身，不在这里再写一遍 6.0——否则改档位会漏改文案
            return "履约分不足 " + FulfilTier.GOOD.floor().toPlainString() + " 分，暂不能参与评审";
        }
        if (statRepository.findByUserId(userId).map(JurorStat::getSuspendedUntil)
                .map(until -> until.isAfter(LocalDateTime.now())).orElse(false)) {
            return "评审资格仍在暂停期";
        }
        return null;
    }

    private String caseDisqualification(DisputeCase dispute, Long userId) {
        String global = globalDisqualification(userId);
        if (global != null) {
            return global;
        }
        if (dispute.isParticipant(userId)) {
            return "争议当事人不能评审自己的案件";
        }
        List<Long> parties = new ArrayList<>();
        parties.add(dispute.getAppellantId());
        if (dispute.getRespondentId() != null) {
            parties.add(dispute.getRespondentId());
        }
        if (orderRepository.findCounterparties(parties).contains(userId)) {
            return "你与当事人存在历史交易，需要回避本案";
        }
        return null;
    }

    private JuryCaseView juryCaseView(DisputeCase dispute, Long userId, boolean detail) {
        JuryCaseView view = new JuryCaseView();
        view.setCaseId(dispute.getId());
        view.setCaseStatus(dispute.getStatus().name());
        view.setReasonCode(dispute.getReasonCode().name());
        view.setReason(dispute.getReason());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        view.setVoteDeadline(dispute.getVoteDeadline());
        orderRepository.findById(dispute.getOrderId()).ifPresent(order -> view.setAmount(order.getAmount()));
        view.setEvidences(detail ? evidenceRepository.findByCaseIdOrderByIdAsc(dispute.getId()).stream()
                .map(this::evidenceView).collect(Collectors.toList()) : List.of());
        taskRepository.findByCaseIdAndJurorId(dispute.getId(), userId).ifPresent(task -> {
            view.setMyVote(task.getVote());
            view.setMyReason(task.getReason());
        });
        view.setCanVote(detail && dispute.getStatus() == CaseStatus.VOTING && view.getMyVote() == null
                && dispute.getVoteDeadline() != null && dispute.getVoteDeadline().isAfter(LocalDateTime.now())
                && taskRepository.countByCaseId(dispute.getId()) < JURY_SIZE);
        return view;
    }

    public List<JuryPublicCaseView> publicCases() {
        return verdictRepository.findBySourceAndStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
                        VerdictSource.JURY, List.of(VerdictStatus.APPROVED, VerdictStatus.EXECUTED),
                        LocalDateTime.now().minusDays(PUBLIC_DAYS)).stream()
                .filter(this::isCurrentVerdict)
                .map(verdict -> publicView(verdict, false))
                .collect(Collectors.toList());
    }

    public JuryPublicCaseView publicCase(Long caseId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getVerdictId() == null) {
            throw new BizException("案件尚未形成公示结果");
        }
        Verdict verdict = verdictRepository.findById(dispute.getVerdictId())
                .orElseThrow(() -> new BizException("裁决单不存在"));
        if (!isCurrentVerdict(verdict) || verdict.getCreatedAt().isBefore(LocalDateTime.now().minusDays(PUBLIC_DAYS))) {
            throw new BizException("公示尚未开始或已结束");
        }
        return publicView(verdict, true);
    }

    private boolean isCurrentVerdict(Verdict verdict) {
        return caseRepository.findById(verdict.getCaseId())
                .map(dispute -> verdict.getId().equals(dispute.getVerdictId())).orElse(false);
    }

    private JuryPublicCaseView publicView(Verdict verdict, boolean detail) {
        DisputeCase dispute = caseRepository.findById(verdict.getCaseId()).orElseThrow();
        TradeOrder order = orderRepository.findById(dispute.getOrderId()).orElseThrow();
        JuryPublicCaseView view = new JuryPublicCaseView();
        view.setCaseId(dispute.getId());
        view.setReasonCode(dispute.getReasonCode().name());
        view.setReason(dispute.getReason());
        view.setAmount(order.getAmount());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        view.setVerdictSummary("退款 ¥" + verdict.getRefundAmount().setScale(2).toPlainString()
                + "，放款 ¥" + verdict.getReleaseAmount().setScale(2).toPlainString());
        long buyer = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.BUYER);
        long seller = taskRepository.countByCaseIdAndVote(dispute.getId(), PartyRole.SELLER);
        view.setVoteSummary("买方 " + buyer + " : " + seller + " 卖方");
        view.setPublicUntil(verdict.getCreatedAt().plusDays(PUBLIC_DAYS));
        view.setEvidences(detail ? evidenceRepository.findByCaseIdOrderByIdAsc(dispute.getId()).stream()
                .map(this::evidenceView).collect(Collectors.toList()) : List.of());
        if (detail) {
            List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId()).stream()
                    .filter(JuryTask::hasVoted).toList();
            List<JuryPublicReviewView> reviews = new ArrayList<>();
            for (int i = 0; i < tasks.size(); i++) {
                JuryTask task = tasks.get(i);
                JuryPublicReviewView review = new JuryPublicReviewView();
                review.setReviewerLabel("评审员 " + (i + 1));
                review.setVote(task.getVote());
                review.setReason(task.getReason());
                review.setVotedAt(task.getVotedAt());
                reviews.add(review);
            }
            view.setReviews(reviews);
        } else {
            view.setReviews(List.of());
        }
        return view;
    }

    private EvidenceView evidenceView(CaseEvidence evidence) {
        EvidenceView view = new EvidenceView();
        view.setParty(evidence.getParty());
        view.setType(evidence.getType());
        view.setContent(evidence.getContent());
        view.setUrl(evidence.getUrl());
        view.setCreatedAt(evidence.getCreatedAt());
        return view;
    }

    /**
     * 加锁读必须紧跟一次回读。
     *
     * <p>本事务在资格判定里已经用无锁的 findByUserId 把同一行读进了持久化上下文，
     * 而 Hibernate 对已托管实体执行锁定查询时只加锁、不刷新状态——
     * 于是 votedCount 的 +1 加在旧快照上，并发投票互相覆盖（5 票只落 2～3 票）。
     */
    private JurorStat statOf(Long userId) {
        return statRepository.findByUserIdForUpdate(userId).map(this::reloadUnderLock).orElseGet(() -> {
            JurorStat stat = new JurorStat();
            stat.setUserId(userId);
            return statRepository.save(stat);
        });
    }

    private JurorStat reloadUnderLock(JurorStat stat) {
        entityManager.refresh(stat, LockModeType.PESSIMISTIC_WRITE);
        return stat;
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

    public boolean hasPendingTask(Long caseId, Long jurorId) {
        return taskRepository.findByCaseIdAndJurorId(caseId, jurorId)
                .map(task -> !task.hasVoted()).orElse(false);
    }

    public List<Verdict> verdicts(Long caseId) {
        return verdictRepository.findByCaseIdOrderByIdDesc(caseId);
    }
}

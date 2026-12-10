package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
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
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.user.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 校园小法庭：公开待评案件、自愿投票、固定三票定案与三天匿名公示。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JuryService {
    static final int JURY_SIZE = 5;
    static final int REQUIRED_VOTES = 3;
    static final int PUBLIC_DAYS = 3;
    static final int MAX_CONSECUTIVE_MISSED = 3;
    /** 候选池一次最多取多少人。校园规模下一个年级也不过数千人，500 足够且不会撑爆内存 */
    static final int CANDIDATE_POOL_SIZE = 500;

    private final DisputeCaseRepository caseRepository;
    private final JuryTaskRepository taskRepository;
    private final JuryInviteRepository inviteRepository;
    private final JurorStatRepository statRepository;
    private final VerdictRepository verdictRepository;
    private final TradeOrderRepository orderRepository;
    private final TradePostRepository postRepository;
    private final CaseEvidenceRepository evidenceRepository;
    private final UserRepository userRepository;
    private final VerdictService verdictService;
    private final NotificationService notificationService;
    private final JuryRewardService rewardService;
    private final RuleSuggestionService suggestionService;
    private final FulfilService fulfilService;
    private final JuryEligibilityService eligibilityService;
    private final JuryProperties juryProperties;
    private final com.campus.bounty.credit.CreditProperties creditProperties;
    private final EntityManager entityManager;

    /**
     * 开放案件池，不再给任何用户随机派发任务。
     *
     * <p>现在有两个入口会调它：双方首轮举证齐全时由举证流程当场开审，
     * 以及举证窗口到期时由调度器兜底开审。两条路会撞到同一个案件，
     * 所以这里必须幂等——重复开审若把 T0 与截止时间重算一遍，
     * 等于给已经开审的案件白送一个完整窗口。
     */
    @Transactional
    public int openVoting(Long caseId) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() == CaseStatus.VOTING && dispute.getVerdictId() == null) {
            return (int) taskRepository.countByCaseId(caseId);
        }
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
        LocalDateTime now = LocalDateTime.now();
        dispute.setStatus(CaseStatus.VOTING);
        // T0 与轮次都要落库：轮次靠 T0 算，T0 靠真实开审时刻定；
        // 用 voteDeadline 反推会在窗口长度调整后把所有在途案件一起算错。
        dispute.setVotingStartedAt(now);
        dispute.setJuryRound(0);
        dispute.setVoteDeadline(now.plusHours(juryProperties.getVoteWindowHours()));
        caseRepository.save(dispute);
        // 陪审是自愿报名，开审时通常还没人接手，返回 0 是正常结果
        return (int) taskRepository.countByCaseId(caseId);
    }

    public JuryEligibilityView eligibility(Long userId) {
        String rejection = eligibilityService.globalReason(userId);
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

    /**
     * 待评案件池。
     *
     * <p>「看得到」与「投得了票」是两件事：案件本身是脱敏的公开事实，人人可读；
     * 能不能投票由资格判定给出原因，逐条一起返回。旧实现把没资格的人整个列表清空，
     * 结果是一个刚注册的同学点进小法庭只看到「此刻没有等你判断的案件」，
     * 既不知道有没有案子，也不知道自己差在哪。
     */
    public List<JuryCaseView> openCases(Long userId) {
        // 平台级资格只算一次；列表里每个案件重算一遍会把 2 连接池打满
        JuryEligibilityService.CaseFilter filter = eligibilityService.filterFor(userId);
        return caseRepository.findByStageAndStatusAndVoteDeadlineAfterAndVerdictIdIsNullOrderByVoteDeadlineAsc(
                        CaseStage.L2, CaseStatus.VOTING, LocalDateTime.now()).stream()
                .filter(item -> taskRepository.countByCaseId(item.getId()) < JURY_SIZE)
                // 当事人不进大厅：他看自己那场争议应该去「我的争议」，那里才有举证入口
                .filter(item -> !item.isParticipant(userId))
                .filter(item -> taskRepository.findByCaseIdAndJurorId(item.getId(), userId).isEmpty())
                .map(item -> juryCaseView(item, userId, false, filter.reasonFor(item)))
                .collect(Collectors.toList());
    }

    public JuryCaseView juryCase(Long caseId, Long userId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING || dispute.getVerdictId() != null
                || dispute.getVoteDeadline() == null || !dispute.getVoteDeadline().isAfter(LocalDateTime.now())) {
            throw new BizException("案件不在可自愿评审的时间范围内");
        }
        // 没资格也能读事实：只有投票会被挡住，并把原因写在票箱位置上
        return juryCaseView(dispute, userId, true, eligibilityService.caseReason(dispute, userId));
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
        String rejection = eligibilityService.caseReason(dispute, jurorId);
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
        // Phase 2：比例由「子原因 + 影响范围」决定；旧案件这两列为空时，
        // 新重载会自动退回旧的 reason × damage × party 口径
        RuleMatch rule = suggestionService.matchFor(
                dispute.getReasonCode(), dispute.getSubReasonCode(), dispute.getImpactScope(),
                dispute.getDamageLevel(), atFault);

        BigDecimal amount = order.getAmount();
        BigDecimal refund = amount.multiply(rule.ratio()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal release = amount.subtract(refund);
        String comment = "小法庭自愿评审，买方 " + buyerVotes + " : " + sellerVotes + " 卖方，"
                + "认定 " + rule.liability() + " 担责，按规则 " + rule.ruleCode()
                + " 退款 " + refund.toPlainString() + "，放款 " + release.toPlainString();
        verdictService.createAutoReviewed(dispute.getId(), release, refund, dispute.getReasonCode(), comment,
                new VerdictFacts(rule.liability(), dispute.getDamageLevel(),
                        rule.ruleCode(), rule.ruleVersion(), rule.ratio()));
        // 定案即在投票路径内作废剩余邀请：等到调度器下一轮再清，
        // 被邀请人这一小时里看到的仍是「待回应」，点进去却已经被判完了
        cancelPendingInvites(dispute.getId());
        recordAgreement(dispute.getId(), winner);
        log.info("Jury case {} settled: buyer {} vs seller {}, rule {} ratio {}",
                dispute.getId(), buyerVotes, sellerVotes, rule.ruleCode(), rule.ratio());
    }

    private void recordAgreement(Long caseId, PartyRole winner) {
        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(caseId).stream()
                .filter(JuryTask::hasVoted)
                .sorted(Comparator.comparing(JuryTask::getJurorId))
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
                    stat.setSuspendedUntil(LocalDateTime.now()
                            .plusDays(JuryEligibilityService.SUSPEND_DAYS));
                    stat.setConsecutiveMissed(0);
                }
                statRepository.save(stat);
            }
        }
    }

    /** 兼容旧入口：等价于「按当前时刻推进一次」，测试与调度器都可以直接调它。 */
    @Transactional
    public void sweepExpired(Long caseId) {
        sweepVoting(caseId, LocalDateTime.now());
    }

    /**
     * 推进一个投票中的案件：先判截止，再看是否已定案，最后决定要不要再喊一轮人。
     *
     * <p>顺序不能颠倒：48h 已经到时不得再补发邀请——那一轮发出去也来不及投，
     * 只会给被邀请人留下「点进去就过期」的坏体验。
     */
    @Transactional
    public void sweepVoting(Long caseId, LocalDateTime now) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (dispute.getStatus() != CaseStatus.VOTING || dispute.getVerdictId() != null
                || dispute.getVoteDeadline() == null) {
            return;
        }
        if (!now.isBefore(dispute.getVoteDeadline())) {
            cancelPendingInvites(caseId);
            markLegacyMissing(dispute);
            escalate(dispute, "评审期结束时买方或卖方均未达到 " + REQUIRED_VOTES + " 票");
            return;
        }
        long buyer = taskRepository.countByCaseIdAndVote(caseId, PartyRole.BUYER);
        long seller = taskRepository.countByCaseIdAndVote(caseId, PartyRole.SELLER);
        // 单边 3 票已定案（正常由 vote() 当场结案，这里只是兜底）
        if (Math.max(buyer, seller) >= REQUIRED_VOTES) {
            cancelPendingInvites(caseId);
            return;
        }
        LocalDateTime start = votingStart(dispute);
        // 调度器停机错过 36h 时，同一轮里先补首轮再补次轮；48h 的分支已经在上面拦掉了
        if (dispute.getJuryRound() < 1 && !now.isBefore(start.plusHours(juryProperties.getRound1AfterHours()))) {
            issueRound(dispute, 1, juryProperties.getRound1Size(), now);
        }
        if (dispute.getJuryRound() < 2 && !now.isBefore(start.plusHours(juryProperties.getRound2AfterHours()))) {
            issueRound(dispute, 2, juryProperties.getRound2Size(), now);
        }
    }

    /**
     * 发一轮邀请。
     *
     * <p>即使候选为 0 也要推进 {@code juryRound}：不推进的话每个扫描周期都会重算一遍
     * 同一个空池，日志被刷满，而且看不出「这一轮已经发过了」。
     */
    private void issueRound(DisputeCase dispute, int round, int size, LocalDateTime now) {
        List<Long> excluded = new ArrayList<>(JuryEligibilityService.partiesOf(dispute));
        excluded.addAll(orderRepository.findCounterparties(JuryEligibilityService.partiesOf(dispute)));
        excluded.addAll(taskRepository.findJurorIdsByCaseId(dispute.getId()));
        excluded.addAll(inviteRepository.findInvitedJurorIds(dispute.getId()));
        // 空 IN 列表在 H2/MySQL 上行为不一致，塞一个不可能命中的 id
        excluded.add(-1L);

        List<JurorCandidate> pool = taskRepository.findEligibleJurors(
                juryProperties.getDefaultFulfilPoints(),
                com.campus.bounty.credit.FulfilTier.GOOD.floor(),
                creditProperties.getPriorMean(),
                JuryEligibilityService.MIN_REPUTE,
                Math.max(0, juryProperties.getMinCompletedOrders()),
                juryProperties.getMaxPendingInvites(),
                now,
                excluded,
                PageRequest.of(0, CANDIDATE_POOL_SIZE));

        List<JurorCandidate> chosen = rank(pool, dispute, now).stream()
                .limit(Math.max(0, size))
                .toList();

        for (JurorCandidate candidate : chosen) {
            JuryInvite invite = new JuryInvite();
            invite.setCaseId(dispute.getId());
            invite.setJurorId(candidate.userId());
            invite.setRoundNo(round);
            invite.setStatus(JuryInviteStatus.PENDING);
            invite.setInvitedAt(now);
            invite.setExpireAt(dispute.getVoteDeadline());
            inviteRepository.save(invite);
            notificationService.push(candidate.userId(), NotificationTypes.JURY_INVITE,
                    "一起校内交易争议邀请你参与评审，可忽略、不影响信用；"
                            + "邀请不是派单，席位满后仍可能无法投票", dispute.getId());
        }

        dispute.setJuryRound(round);
        caseRepository.save(dispute);
        log.info("Jury case {} round {} issued {} invitations (pool {}, excluded {})",
                dispute.getId(), round, chosen.size(), pool.size(), excluded.size());
    }

    /**
     * 擅长度排序：同分类权重 2、同事由权重 1。
     *
     * <p>不做「分类→事由」的字典映射：项目里没有那张表，手写一张就等于凭空发明业务口径。
     * 用历史投票的真实分布代替，能被数据解释，也不需要维护。
     */
    private List<JurorCandidate> rank(List<JurorCandidate> pool, DisputeCase dispute, LocalDateTime now) {
        if (pool.isEmpty()) {
            return List.of();
        }
        List<Long> ids = pool.stream().map(JurorCandidate::userId).toList();
        String category = categoryOf(dispute);
        Map<Long, Long> byCategory = category == null ? Map.of()
                : toMap(taskRepository.countEffectiveVotesByCategory(ids, category));
        Map<Long, Long> byReason = toMap(
                taskRepository.countEffectiveVotesByReasonCode(ids, dispute.getReasonCode()));
        Map<Long, Long> recent = toMap(
                taskRepository.countRecentVotes(ids, now.minusDays(30)));

        record Ranked(JurorCandidate candidate, long matchScore, long recentVotes) {
        }
        List<Ranked> ranked = new ArrayList<>(pool.size());
        for (JurorCandidate candidate : pool) {
            long score = byCategory.getOrDefault(candidate.userId(), 0L) * 2
                    + byReason.getOrDefault(candidate.userId(), 0L);
            ranked.add(new Ranked(candidate, score, recent.getOrDefault(candidate.userId(), 0L)));
        }
        ranked.sort(Comparator.comparingLong(Ranked::matchScore).reversed()
                .thenComparing(item -> item.candidate().fulfilPoints(), Comparator.reverseOrder())
                .thenComparing(Comparator.comparingLong(Ranked::recentVotes).reversed())
                .thenComparing(item -> item.candidate().userId()));
        return ranked.stream().map(Ranked::candidate).toList();
    }

    private Map<Long, Long> toMap(List<JurorMatchRow> rows) {
        Map<Long, Long> map = new HashMap<>();
        for (JurorMatchRow row : rows) {
            map.put(row.jurorId(), row.total());
        }
        return map;
    }

    private String categoryOf(DisputeCase dispute) {
        return orderRepository.findById(dispute.getOrderId())
                .flatMap(order -> postRepository.findById(order.getPostId()))
                .map(TradePost::getCategory)
                .filter(category -> category != null && !category.isBlank())
                .orElse(null);
    }

    /** 历史案件可能没有 T0（迁移回填只覆盖当时的在途案件），退回按窗口长度反推 */
    private LocalDateTime votingStart(DisputeCase dispute) {
        return dispute.getVotingStartedAt() != null ? dispute.getVotingStartedAt()
                : dispute.getVoteDeadline().minusHours(juryProperties.getVoteWindowHours());
    }

    private void cancelPendingInvites(Long caseId) {
        inviteRepository.cancelPending(caseId);
    }

    private void escalate(DisputeCase dispute, String why) {
        dispute.setStatus(CaseStatus.ESCALATED);
        dispute.setStage(CaseStage.L3);
        caseRepository.save(dispute);
        cancelPendingInvites(dispute.getId());
        log.info("Case {} escalated to L3: {}", dispute.getId(), why);
        notificationService.push(dispute.getAppellantId(), "DISPUTE_ESCALATED",
                "订单 #" + dispute.getOrderId() + " 的争议已转管理员处理：" + why, dispute.getOrderId());
        if (dispute.getRespondentId() != null) {
            notificationService.push(dispute.getRespondentId(), "DISPUTE_ESCALATED",
                    "订单 #" + dispute.getOrderId() + " 的争议已转管理员处理：" + why, dispute.getOrderId());
        }
    }

    private JuryCaseView juryCaseView(DisputeCase dispute, Long userId, boolean detail, String voteBlockReason) {
        JuryCaseView view = new JuryCaseView();
        view.setCaseId(dispute.getId());
        view.setCaseStatus(dispute.getStatus().name());
        view.setReasonCode(dispute.getReasonCode().name());
        view.setReason(dispute.getReason());
        view.setBuyerLabel("买家 A");
        view.setSellerLabel("卖家 B");
        view.setVoteDeadline(dispute.getVoteDeadline());
        view.setVotingStartedAt(dispute.getVotingStartedAt());
        view.setInviteRound(dispute.getJuryRound());
        view.setExpectedCloseAt(dispute.getVoteDeadline());
        view.setInviteeCount((int) inviteRepository.countByCaseIdAndStatus(
                dispute.getId(), JuryInviteStatus.PENDING));
        orderRepository.findById(dispute.getOrderId()).ifPresent(order -> view.setAmount(order.getAmount()));
        view.setEvidences(detail ? evidenceRepository.findByCaseIdOrderByIdAsc(dispute.getId()).stream()
                .map(this::evidenceView).collect(Collectors.toList()) : List.of());
        taskRepository.findByCaseIdAndJurorId(dispute.getId(), userId).ifPresent(task -> {
            view.setMyVote(task.getVote());
            view.setMyReason(task.getReason());
        });
        view.setVoteBlockReason(voteBlockReason);
        view.setCanVote(detail && voteBlockReason == null
                && dispute.getStatus() == CaseStatus.VOTING && view.getMyVote() == null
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

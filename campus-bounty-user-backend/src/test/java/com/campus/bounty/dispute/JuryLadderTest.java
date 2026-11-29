package com.campus.bounty.dispute;

import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.JuryCaseView;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 小法庭三级递补（O-1）。
 *
 * <p>时间全部用 JDBC 改 voting_started_at / vote_deadline 造出来，不 sleep：
 * 睡 24 小时的测试等于没有测试。所有断言直接调 sweepVoting，
 * 不经过任何按钮，也不依赖调度器线程真的跑起来。
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:jury_ladder;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
class JuryLadderTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();
    /** 与 JuryProperties.voteWindowHours 默认值一致：本测试固定按 48h 窗口造场景 */
    private static final int WINDOW_HOURS = 48;

    @Autowired JuryService juryService;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired JuryInviteRepository inviteRepository;
    @Autowired JuryTaskRepository taskRepository;
    @Autowired JurorStatRepository statRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;

    @Test
    void zero_vote_case_sends_five_invites_after_twenty_four_hours() {
        User buyer = register("ladder_zero_buyer");
        User seller = register("ladder_zero_seller");
        List<User> jurors = jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        List<JuryInvite> invites = pendingInvites(dispute.getId());
        assertEquals(5, invites.size(), "首轮应发 5 条邀请");
        assertTrue(invites.stream().allMatch(invite -> invite.getRoundNo() == 1));
        assertTrue(invites.stream().allMatch(invite -> invite.getExpireAt() != null));
        assertEquals(1, caseRepository.findById(dispute.getId()).orElseThrow().getJuryRound(),
                "轮次必须落库，否则重启后会重复发");
        Set<Long> invitedIds = new HashSet<>(invites.stream().map(JuryInvite::getJurorId).toList());
        assertTrue(jurors.stream().anyMatch(juror -> invitedIds.contains(juror.getId())),
                "邀请必须从合格候选池里出");
        assertEquals(CaseStatus.VOTING, caseRepository.findById(dispute.getId()).orElseThrow().getStatus());
    }

    @Test
    void two_vote_case_sends_ten_more_at_thirty_six_hours_without_overlap() {
        User buyer = register("ladder_two_buyer");
        User seller = register("ladder_two_seller");
        jurors(18);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        List<Long> round1 = pendingInvites(dispute.getId()).stream().map(JuryInvite::getJurorId).toList();
        assertEquals(5, round1.size());

        // 首轮邀请里挑两人投票（2 票，单边未达 3，不定案）
        juryService.vote(dispute.getId(), round1.get(0), PartyRole.BUYER, "证据显示未按时交付");
        juryService.vote(dispute.getId(), round1.get(1), PartyRole.BUYER, "聊天记录承认延迟");

        shiftTo(dispute.getId(), 37);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        List<JuryInvite> all = inviteRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        List<JuryInvite> round2 = all.stream().filter(invite -> invite.getRoundNo() == 2).toList();
        assertEquals(10, round2.size(), "次轮应再发 10 条");
        Set<Long> round1Ids = new HashSet<>(round1);
        assertTrue(round2.stream().noneMatch(invite -> round1Ids.contains(invite.getJurorId())),
                "次轮候选必须排除首轮已推者");
        assertEquals(2, caseRepository.findById(dispute.getId()).orElseThrow().getJuryRound());
        assertEquals(CaseStatus.VOTING, caseRepository.findById(dispute.getId()).orElseThrow().getStatus(),
                "2 票不定案，继续投票");
    }

    @Test
    void three_vote_case_settles_early_and_sends_no_invitation() {
        User buyer = register("ladder_three_buyer");
        User seller = register("ladder_three_seller");
        List<User> jurors = jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        for (User juror : jurors.subList(0, 3)) {
            juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "交付与约定不符");
        }
        DisputeCase settled = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VERDICT, settled.getStatus());
        assertNotNull(settled.getVerdictId());

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        assertEquals(0, inviteRepository.countByCaseIdAndStatus(dispute.getId(), JuryInviteStatus.PENDING),
                "已定案的案件不得再发邀请");
        assertEquals(0, inviteRepository.findByCaseIdOrderByIdAsc(dispute.getId()).size());
    }

    @Test
    void split_two_one_does_not_settle() {
        User buyer = register("ladder_split_buyer");
        User seller = register("ladder_split_seller");
        List<User> jurors = jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        juryService.vote(dispute.getId(), jurors.get(0).getId(), PartyRole.BUYER, "理由一");
        juryService.vote(dispute.getId(), jurors.get(1).getId(), PartyRole.BUYER, "理由二");
        juryService.vote(dispute.getId(), jurors.get(2).getId(), PartyRole.SELLER, "理由三");

        DisputeCase split = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VOTING, split.getStatus(), "2:1 不能定案，必须继续投票");
        assertNull(split.getVerdictId());

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        assertEquals(5, pendingInvites(dispute.getId()).size(), "未定案才需要递补");
    }

    @Test
    void zero_vote_case_escalates_at_forty_eight_hours_with_reason() {
        User buyer = register("ladder_expire_buyer");
        User seller = register("ladder_expire_seller");
        jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 49);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        DisputeCase escalated = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, escalated.getStatus());
        assertEquals(CaseStage.L3, escalated.getStage());
        assertEquals(0, inviteRepository.countByCaseIdAndStatus(dispute.getId(), JuryInviteStatus.PENDING),
                "升级时待回应邀请必须作废");
        List<String> contents = jdbcTemplate.queryForList(
                "select content from t_notification where type = 'DISPUTE_ESCALATED' and ref_id = ? order by id",
                String.class, dispute.getOrderId());
        assertEquals(2, contents.size(), "双方都应收到升级通知");
        assertTrue(contents.stream().allMatch(text -> text.contains("未达到")),
                "通知必须写明原因：" + contents);
    }

    @Test
    void invitations_create_no_credit_events_or_penalties() {
        User buyer = register("ladder_credit_buyer");
        User seller = register("ladder_credit_seller");
        jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        List<Long> invited = pendingInvites(dispute.getId()).stream().map(JuryInvite::getJurorId).toList();
        assertEquals(5, invited.size());

        for (Long jurorId : invited) {
            long juryEvents = jdbcTemplate.queryForObject("""
                    select count(*) from t_credit_event
                    where user_id = ? and event_type in ('JURY', 'JURY_AGREE')
                    """, Long.class, jurorId);
            assertEquals(0, juryEvents, "只收到邀请不产生评审事实");
            long missed = jdbcTemplate.queryForObject("""
                    select coalesce(sum(missed_count), 0) from t_juror_stat where user_id = ?
                    """, Long.class, jurorId);
            assertEquals(0, missed, "邀请不是派单，缺席不加计");
        }
    }

    @Test
    void same_juror_is_never_invited_twice_for_one_case() {
        User buyer = register("ladder_once_buyer");
        User seller = register("ladder_once_seller");
        jurors(18);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        shiftTo(dispute.getId(), 37);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        List<Long> invited = inviteRepository.findByCaseIdOrderByIdAsc(dispute.getId()).stream()
                .map(JuryInvite::getJurorId).toList();
        assertEquals(15, invited.size(), "5 + 10 两轮各发满");
        assertEquals(15, new HashSet<>(invited).size(), "同一案同一人只推一次");
    }

    @Test
    void pending_invite_cap_is_respected() {
        User buyer = register("ladder_cap_buyer");
        User seller = register("ladder_cap_seller");
        List<User> pool = jurors(8);
        User busy = pool.get(0);
        // 三个别的案件的待回应邀请，已占满 max-pending-invites
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into t_jury_invite (case_id, juror_id, round_no, status, invited_at, expire_at)
                    values (?, ?, 1, 'PENDING', ?, ?)
                    """, -100L - index, busy.getId(), LocalDateTime.now(), LocalDateTime.now().plusHours(6));
        }
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        List<Long> invited = pendingInvites(dispute.getId()).stream().map(JuryInvite::getJurorId).toList();
        assertFalse(invited.contains(busy.getId()), "在持邀请已满的人不该再被邀请");
        assertEquals(5, invited.size(), "其余候选人仍要发满");
    }

    @Test
    void ineligible_party_and_counterparty_are_excluded() {
        User buyer = register("ladder_exclude_buyer");
        User seller = register("ladder_exclude_seller");
        User related = register("ladder_exclude_related");
        // related 与买家有过一笔已完成交易 → 必须回避
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                """, -1L, buyer.getId(), related.getId(), new BigDecimal("2.00"),
                LocalDateTime.now(), LocalDateTime.now());
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        List<Long> invited = pendingInvites(dispute.getId()).stream().map(JuryInvite::getJurorId).toList();
        assertFalse(invited.contains(buyer.getId()), "当事人不能评审自己的案件");
        assertFalse(invited.contains(seller.getId()), "当事人不能评审自己的案件");
        assertFalse(invited.contains(related.getId()), "与当事人有过交易的人必须回避");
    }

    @Test
    void empty_candidate_pool_still_advances_the_round() {
        User buyer = register("ladder_empty_buyer");
        User seller = register("ladder_empty_seller");
        // 不创建任何合格评审员
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        assertEquals(1, caseRepository.findById(dispute.getId()).orElseThrow().getJuryRound(),
                "候选为 0 也要推进轮次，否则每个扫描周期都会重试");
        assertEquals(0, inviteRepository.findByCaseIdOrderByIdAsc(dispute.getId()).size());
    }

    @Test
    void voting_view_exposes_stage_markers() {
        User buyer = register("ladder_view_buyer");
        User seller = register("ladder_view_seller");
        List<User> jurors = jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        JuryCaseView view = juryService.juryCase(dispute.getId(), jurors.get(7).getId());
        assertEquals(1, view.getInviteRound());
        assertEquals(5, view.getInviteeCount());
        assertNotNull(view.getVotingStartedAt(), "T0 要给出，前端才能算阶段");
        assertEquals(view.getVoteDeadline(), view.getExpectedCloseAt());
    }

    @Test
    void round_markers_survive_scheduler_restart() {        User buyer = register("ladder_restart_buyer");
        User seller = register("ladder_restart_seller");
        jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        assertEquals(5, pendingInvites(dispute.getId()).size());

        // 模拟重启：真实重启发生在事务提交之后，所以先 flush 再清一级缓存
        entityManager.flush();
        entityManager.clear();
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());

        assertEquals(5, inviteRepository.findByCaseIdOrderByIdAsc(dispute.getId()).size(),
                "轮次标记在库里，重启不会重复发");
    }

    // ---------------------------------------------------------------- helpers

    private DisputeCase openVoting(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        PublishReq request = new PublishReq();
        request.setTitle("递补测试 " + SEQUENCE.incrementAndGet());
        request.setDescription("小法庭票源递补测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(order.getId(), seller.getId());
        DisputeCase dispute = caseService.open(accepted.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "交付内容与约定不符"));
        caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "买家陈述", null));
        juryService.openVoting(dispute.getId());
        return caseRepository.findById(dispute.getId()).orElseThrow();
    }

    /** 把案件平移到「开审后第 N 小时」，窗口固定 48h */
    private void shiftTo(Long caseId, int sinceStartHours) {
        // 先把 openVoting 写的 VOTING 落库：clear() 只丢一级缓存，不会替我们 flush，
        // 直接清会让状态停在 EVIDENCE，后面的扫描全部提前返回
        entityManager.flush();
        LocalDateTime start = LocalDateTime.now().minusHours(sinceStartHours);
        jdbcTemplate.update("update t_dispute_case set voting_started_at = ?, vote_deadline = ? where id = ?",
                start, start.plusHours(WINDOW_HOURS), caseId);
        entityManager.clear();
    }

    private List<JuryInvite> pendingInvites(Long caseId) {
        return inviteRepository.findByCaseIdAndStatusOrderByIdAsc(caseId, JuryInviteStatus.PENDING);
    }

    private List<User> jurors(int count) {
        List<User> created = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            created.add(createJuror("ladder_juror_" + index));
        }
        return created;
    }

    private User createJuror(String prefix) {
        User juror = register(prefix);
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                             cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -1L, juror.getId(), admin().getId(), new BigDecimal("1.00"), now, now);
        }
        return juror;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "递补测试");
    }
}

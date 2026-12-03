package com.campus.bounty.provider;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.provider.dto.ProviderAdminView;
import com.campus.bounty.provider.dto.ProviderApplyReq;
import com.campus.bounty.provider.dto.ProviderUpdateReq;
import com.campus.bounty.provider.dto.ProviderView;
import com.campus.bounty.provider.dto.StoreView;
import com.campus.bounty.trade.PostStatus;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务者认证：初筛、审核、暂停与恢复。
 *
 * <p>这里刻意<b>不</b>走 {@code ProviderFixtures}：夹具会直接落 APPROVED，
 * 而这组用例要验的正是「能不能通过那道门」，所以每一步都必须走真实的业务服务。
 */
@SpringBootTest
@ActiveProfiles("test")
class ServiceProviderApplyTest {
    @Autowired
    ServiceProviderService providerService;
    @Autowired
    ServiceProviderRepository providerRepository;
    @Autowired
    ServiceSlotService slotService;
    @Autowired
    TradePostService postService;
    @Autowired
    TradePostRepository postRepository;
    @Autowired
    UserService userService;
    @Autowired
    UserRepository userRepository;
    @Autowired
    UserCreditRepository creditRepository;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    NotificationService notificationService;
    @Autowired
    WalletService walletService;

    @Test
    void fresh_account_is_not_eligible_because_it_has_no_track_record() {
        User newcomer = register("provider_newcomer");

        ProviderView view = providerService.me(newcomer.getId());

        assertNull(view.status(), "从未申请时 status 必须为空，而不是伪造一个 PENDING");
        assertFalse(view.eligible());
        assertFalse(view.canPublish());
        // 缺口要说清是哪一条：新号差的是「评价或单量」，不是履约分
        ProviderView.Gap experience = view.gaps().stream()
                .filter(gap -> gap.key().equals("experience")).findFirst().orElseThrow();
        assertFalse(experience.met());

        BizException rejected = assertThrows(BizException.class,
                () -> providerService.apply(newcomer.getId(), apply("新同学的小铺")));
        assertTrue(rejected.getMessage().contains("还不满足开店条件"), rejected.getMessage());
        assertTrue(providerRepository.findByUserId(newcomer.getId()).isEmpty(),
                "初筛不通过时不应该留下任何申请记录");
    }

    @Test
    void experienced_user_applies_then_waits_for_review() {
        User candidate = register("provider_candidate");
        grantTrackRecord(candidate.getId());

        ProviderView applied = providerService.apply(candidate.getId(), apply("数理小课堂"));

        assertEquals(ServiceProviderStatus.PENDING.name(), applied.status());
        assertFalse(applied.canPublish(), "审核中不能发布服务");
        // 申请时把信用快照落库，管理员三天后看到的仍是「他当时多少分」
        ServiceProvider saved = providerRepository.findByUserId(candidate.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("12.0").compareTo(saved.getSnapshotFulfilPoints()));
        assertEquals(5, saved.getSnapshotOrdersCompleted());
        assertNotNull(saved.getAppliedAt());

        // 审核中重复提交：应被告知「等结果」，而不是生成一份新的缺口清单
        BizException again = assertThrows(BizException.class,
                () -> providerService.apply(candidate.getId(), apply("再申请一次")));
        assertTrue(again.getMessage().contains("审核中"), again.getMessage());

        // 审核中也不允许改店铺名：审核员看的材料必须是最终挂牌的那份
        ProviderUpdateReq update = new ProviderUpdateReq();
        update.setShopName("偷偷改名");
        assertThrows(BizException.class, () -> providerService.updateShop(candidate.getId(), update));
    }

    @Test
    void approval_unlocks_publishing_and_suspension_locks_it_again() {
        User candidate = register("provider_approved");
        User admin = admin();
        grantTrackRecord(candidate.getId());
        providerService.apply(candidate.getId(), apply("版式工坊"));
        Long providerId = providerRepository.findByUserId(candidate.getId()).orElseThrow().getId();

        ProviderAdminView approved = providerService.approve(admin.getId(), providerId, "材料齐全");
        assertEquals(ServiceProviderStatus.APPROVED.name(), approved.status());
        assertNotNull(approved.reviewedAt());
        assertEquals(1, notificationService.list(candidate.getId()).stream()
                .filter(item -> NotificationTypes.PROVIDER_APPROVED.equals(item.getType())).count());

        // 通过后能挂牌，店铺页也能被访问
        walletService.recharge(candidate.getId(), new BigDecimal("50.00"));
        TradePost post = postService.publishService(candidate.getId(), serviceRequest());
        assertEquals(PostStatus.OPEN, post.getStatus());
        StoreView store = providerService.store(candidate.getId());
        assertEquals("版式工坊", store.provider().shopName());
        assertEquals(1, store.serviceCount());
        assertEquals(0, store.services().get(0).openSlotCount(), "未排档期的服务不能被约");

        // 暂停：在架服务必须一起下架，但已成交订单不受影响（本用例没有订单）
        ProviderAdminView suspended = providerService.suspend(admin.getId(), providerId, "多次交付不符");
        assertEquals(ServiceProviderStatus.SUSPENDED.name(), suspended.status());
        assertEquals(PostStatus.CLOSED, postRepository.findById(post.getId()).orElseThrow().getStatus());
        assertThrows(BizException.class, () -> postService.publishService(candidate.getId(), serviceRequest()));
        // 暂停期间店铺视同不存在，避免买家逛到一家不能下单的店
        assertThrows(BizException.class, () -> providerService.store(candidate.getId()));
        assertEquals(1, notificationService.list(candidate.getId()).stream()
                .filter(item -> NotificationTypes.PROVIDER_SUSPENDED.equals(item.getType())).count());

        // 恢复只恢复资格，不自动重新上架——什么时候重新营业由服务者自己决定
        ProviderAdminView reinstated = providerService.reinstate(admin.getId(), providerId, "整改完成");
        assertEquals(ServiceProviderStatus.APPROVED.name(), reinstated.status());
        assertEquals(PostStatus.CLOSED, postRepository.findById(post.getId()).orElseThrow().getStatus());
        assertNotNull(postService.publishService(candidate.getId(), serviceRequest()));
    }

    @Test
    void rejection_requires_reason_and_allows_reapplying_after_fix() {
        User candidate = register("provider_rejected");
        User admin = admin();
        grantTrackRecord(candidate.getId());
        providerService.apply(candidate.getId(), apply("待驳回的小铺"));
        Long providerId = providerRepository.findByUserId(candidate.getId()).orElseThrow().getId();

        BizException blank = assertThrows(BizException.class,
                () -> providerService.reject(admin.getId(), providerId, "   "));
        assertTrue(blank.getMessage().contains("审核意见"), blank.getMessage());

        ProviderAdminView rejected = providerService.reject(admin.getId(), providerId, "店铺简介与实际服务不符");
        assertEquals(ServiceProviderStatus.REJECTED.name(), rejected.status());
        assertEquals("店铺简介与实际服务不符", rejected.reviewComment());
        assertThrows(BizException.class, () -> postService.publishService(candidate.getId(), serviceRequest()));

        // 驳回后可以重新申请，且上一轮的审核痕迹要清掉，否则「这次为什么被拒」会两段历史叠在一起
        ProviderView reapplied = providerService.apply(candidate.getId(), apply("整改后的小铺"));
        assertEquals(ServiceProviderStatus.PENDING.name(), reapplied.status());
        assertNull(reapplied.reviewComment());
    }

    @Test
    void admin_queue_puts_pending_first_and_filters_by_keyword() {
        User candidate = register("provider_queue");
        grantTrackRecord(candidate.getId());
        providerService.apply(candidate.getId(), apply("排队小铺"));

        ProviderAdminView.Page page = providerService.page(null, "排队小铺", 0);
        assertTrue(page.items().stream().anyMatch(item -> "排队小铺".equals(item.shopName())));
        assertEquals(ServiceProviderStatus.PENDING.name(), page.items().get(0).status(),
                "待审必须排在最前：审核台第一屏应该是「有人在等你」");

        ProviderAdminView.Page pending = providerService.page(ServiceProviderStatus.PENDING, null, 0);
        assertTrue(pending.pendingCount() >= 1);
        assertTrue(pending.items().stream()
                .allMatch(item -> ServiceProviderStatus.PENDING.name().equals(item.status())));
    }

    // ---------------------------------------------------------------- 辅助

    /**
     * 造「3 条评价或 5 笔完成单」。
     *
     * <p>新号无法靠自己攒出完成单（要先开店才能挂服务），所以这里直接把
     * {@code orders_completed} 写成 5——它是重算任务的产出列，不涉及资金与账本，
     * 测试里改它不会破坏任何恒等式。
     */
    private void grantTrackRecord(Long userId) {
        fulfilService.ensure(userId);
        UserCredit credit = creditRepository.findByUserId(userId).orElseThrow();
        credit.setOrdersCompleted(5);
        creditRepository.save(credit);
    }

    private ProviderApplyReq apply(String shopName) {
        ProviderApplyReq request = new ProviderApplyReq();
        request.setShopName(shopName);
        request.setShopIntro("校内长期服务");
        request.setApplyReason("想把这些技能长期提供出来");
        return request;
    }

    private ServicePublishReq serviceRequest() {
        ServicePublishReq request = new ServicePublishReq();
        request.setTitle("PPT 美化");
        request.setDescription("按页美化，交付可编辑源文件");
        request.setPrice(new BigDecimal("30.00"));
        request.setCategory("设计制作");
        return request;
    }

    private User admin() {
        // 同一个上下文里多个用例共用一个库：管理员只建一次，不要每个用例都注册一个新名字
        return userRepository.findByUsername("provider_review_admin").orElseGet(() -> {
            User admin = register("provider_review_admin");
            admin.setRole("ADMIN");
            return userRepository.save(admin);
        });
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "服务者审核测试");
    }
}

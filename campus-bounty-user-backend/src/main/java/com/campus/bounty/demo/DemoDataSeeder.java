package com.campus.bounty.demo;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.EvidenceType;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.review.ReviewService;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.provider.ServiceProvider;
import com.campus.bounty.provider.ServiceProviderRepository;
import com.campus.bounty.provider.ServiceProviderStatus;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.PaymentService;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 答辩演示数据播种器。
 *
 * <p><b>默认关闭</b>，只有显式加 {@code --app.demo.enabled=true} 才会执行：
 * <pre>java -jar app.jar --app.demo.enabled=true</pre>
 *
 * <p>三条约束：
 * <ol>
 *   <li>全部走真实业务服务（注册、充值、发布、接单、交付、确认），
 *       不直接 INSERT 任何表——否则演示数据本身就是一笔坏账，
 *       跑一次完整性校验就会露馅；</li>
 *   <li>幂等：只要 demo_buyer 已存在就整体跳过，重复启动不会翻倍；</li>
 *   <li>可删除：所有账号前缀统一为 {@code demo_}，配套清理 SQL 见
 *       {@code db/migrations/2026-11-23-s4-demo-cleanup.sql}。</li>
 * </ol>
 *
 * <p>产出数据（密码统一 123456）：
 * <ul>
 *   <li>{@code demo_buyer} 买家：余额 ¥500，发布 2 条悬赏（1 条待接单、1 条进行中）</li>
 *   <li>{@code demo_seller} 卖家：已接单 1 条，演示"提交交付凭证"</li>
 *   <li>{@code demo_juror1..6} 陪审员：各有 3 笔已完成订单，满足入池条件</li>
 *   <li>{@code demo_escort} 陪跑：专门给陪审员造已完成订单，不出现在演示主线</li>
 * </ul>
 *
 * <p>播种后资金状态：冻结 ¥80 = 在途订单 ¥80（60 待接单 + 20 进行中），
 * 双分录自洽、日终对账应为 BALANCED。
 */
@Component
@Order(100)
@RequiredArgsConstructor
@Slf4j
public class DemoDataSeeder implements ApplicationRunner {
    private static final String PASSWORD = "123456";
    private static final String BUYER = "demo_buyer";
    private static final String SELLER = "demo_seller";
    private static final String ESCORT = "demo_escort";
    private static final int JUROR_COUNT = 6;
    private static final int MIN_COMPLETED_PER_JUROR = 3;

    /**
     * 演示服务目录：科目、分类与价格都不同。
     *
     * <p>之前六个陪审员各发三条同名同价的「辅导一次高数（示例）」，大厅里一眼看去
     * 像同一件东西被刷了 18 次——技能服务与悬赏的区别（长期、可预约、可复购）
     * 在这种数据里完全看不出来。价格保持在 1~1.5 元是为了控制陪跑账号的消耗。
     */
    private static final String[][] SERVICE_CATALOG = {
            {"高数期末串讲", "学习辅导", "1.00", "数理小课堂"},
            {"英语四级作文批改", "学习辅导", "1.20", "四六级写作铺"},
            {"PPT 排版美化", "设计制作", "1.50", "版式工坊"},
            {"校园人像约拍", "摄影修图", "1.00", "光影小馆"},
            {"简历逐条修改", "学习辅导", "1.20", "简历门诊"},
            {"宿舍收纳整理", "生活服务", "1.50", "收纳小站"},
    };

    private final Environment environment;
    private final UserRepository userRepository;
    private final UserService userService;
    private final PaymentService paymentService;
    private final WalletService walletService;
    private final TradePostService postService;
    private final TradeOrderService orderService;
    private final TradeOrderRepository orderRepository;
    private final DisputeCaseService disputeCaseService;
    private final JuryService juryService;
    private final FulfilService fulfilService;
    private final ReviewService reviewService;
    private final com.campus.bounty.trade.InviteService inviteService;
    private final com.campus.bounty.subscription.SubscriptionService subscriptionService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    private final ServiceProviderRepository providerRepository;
    private final ServiceSlotService slotService;

    @Override
    public void run(ApplicationArguments args) {
        if (!environment.getProperty("app.demo.enabled", Boolean.class, false)) {
            return;
        }
        if (userRepository.findByUsername(BUYER).isPresent()) {
            log.info("演示数据已存在（{} 已注册），跳过播种", BUYER);
            report();
            return;
        }
        log.info("开始播种演示数据……");
        long startedAt = System.currentTimeMillis();

        User buyer = register(BUYER, "林小满");
        User seller = register(SELLER, "周野");
        User escort = register(ESCORT, "陪跑账号");

        // 买家两笔充值共 510 元：两条原始悬赏 80 元、两条 5 元小法庭案件、
        // 5 元迟延案件，以及 8 元售后演示订单（该单已完成，钱已放给卖家）。
        // 陪跑账号 30 元够刷 18 笔 1 元订单（6 名陪审员 × 3 笔）
        paymentService.rechargeNow(buyer.getId(), new BigDecimal("500.00"), UUID.randomUUID().toString());
        paymentService.rechargeNow(buyer.getId(), new BigDecimal("10.00"), UUID.randomUUID().toString());
        paymentService.rechargeNow(escort.getId(), new BigDecimal("30.00"), UUID.randomUUID().toString());

        for (int i = 1; i <= JUROR_COUNT; i++) {
            User juror = register("demo_juror" + i, "陪审员" + i);
            seedCompletedOrders(escort, juror, i);
        }

        // 演示步骤 1：一条待接单悬赏，赏金已托管
        publishBounty(buyer, "整理近代史复习笔记", "近代史纲要 1-6 章，按考点整理成思维导图，周五前要。", "60.00");
        // 演示步骤 2：一条进行中订单，卖家待交付（演示提交交付凭证 + 核销码）
        TradeOrder inProgress = publishBountyAndAccept(buyer, seller,
                "帮忙取快递送到 3 号宿舍楼", "菜鸟驿站 3 号柜，取件码会私信发你。", "20.00");

        // 小法庭直接可演示：一条无人投票的待评案件，一条已有三票并公示的案件。
        TradeOrder openCaseOrder = publishBountyAndAccept(buyer, seller,
                "小法庭待评演示", "交付格式与悬赏约定存在分歧。", "5.00");
        DisputeCase openCase = openDemoCase(openCaseOrder, buyer, seller);
        juryService.openVoting(openCase.getId());
        TradeOrder publicCaseOrder = publishBountyAndAccept(buyer, seller,
                "小法庭公示演示", "双方已提交完整证据，供匿名评审与公示演示。", "5.00");
        DisputeCase publicCase = openDemoCase(publicCaseOrder, buyer, seller);
        juryService.openVoting(publicCase.getId());
        for (int i = 1; i <= 3; i++) {
            User juror = userRepository.findByUsername("demo_juror" + i).orElseThrow();
            juryService.vote(publicCase.getId(), juror.getId(), PartyRole.BUYER,
                    "交付内容与订单中的关键约定不一致，现有证据支持买家。");
        }

        // 演示步骤 5：迟延交付。LATE_1_TO_6H + PARTIAL_TIME 命中 LATE_MODERATE（退 30%），
        // 答辩时可现场调比例看差异。新字段给全，管理端才能演示「子原因 / 影响范围 / 诉求」。
        TradeOrder lateOrder = publishBountyAndAccept(buyer, seller,
                "宿舍代取快递（约定 18:00 前）", "约定 18:00 前送到，实际 22:00 才到。", "5.00");
        DisputeCase lateCase = disputeCaseService.open(lateOrder.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.LATE, DamageLevel.MODERATE,
                        "迟到 4 小时，当晚安排全部作废",
                        SubReasonCode.LATE_1_TO_6H, ImpactScope.PARTIAL_TIME, RemedyType.PARTIAL_REFUND));

        // 演示步骤 6：售后追索。先把订单走完完成流程，再在 7 天窗口内发起售后——
        // 售后的钱不在托管里，只能从卖家可用余额扣回，这条演示正是为了让这一点可见。
        TradeOrder afterSaleOrder = publishBountyAndAccept(buyer, seller,
                "PPT 美化（完成后发现母版被覆盖）", "交付后打开发现母版被覆盖，需重做。", "8.00");
        orderService.deliver(afterSaleOrder.getId(), seller.getId(), onlineDelivery());
        orderService.confirm(afterSaleOrder.getId(), buyer.getId());
        DisputeCase afterSaleCase = disputeCaseService.open(afterSaleOrder.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.AFTER_SALE, ReasonCode.QUALITY, DamageLevel.MAJOR,
                        "完成后发现母版被覆盖，与约定的版式要求不符",
                        SubReasonCode.NEEDS_REWORK, ImpactScope.PARTIAL_ITEM, RemedyType.PARTIAL_REFUND));

        seedStructuredReviews(seedCreditTiers(buyer), seller);
        seedTakers(buyer);
        seedS7Demo(seller);

        log.info("演示数据播种完成，耗时 {} ms；进行中订单 #{}，待评案件 #{}，公示案件 #{}，迟延案件 #{}，售后案件 #{}",
                System.currentTimeMillis() - startedAt, inProgress.getId(), openCase.getId(),
                publicCase.getId(), lateCase.getId(), afterSaleCase.getId());
        report();
    }

    /**
     * 五档履约分的演示账号。
     *
     * <p>分数一律走 {@code FulfilService.apply}，不用 SQL 直接改 {@code t_user_credit}：
     * 硬改会让 {@code 12 + Σ(delta)} 对不上当前分，答辩时评委只要翻事件明细就会发现
     * 演示库的账本是不可重建的——那等于自己把「可回溯」这条卖点拆掉。
     */
    private List<User> seedCreditTiers(User buyer) {
        Object[][] tiers = {
                {"demo_trusted", "信誉极好", "0"},
                {"demo_normal", "正常水平", "-4"},
                {"demo_watch", "需要留意", "-7"},
                {"demo_tight", "接近受限", "-10"},
                {"demo_blocked", "已经受限", "-13"},
        };
        List<User> created = new java.util.ArrayList<>();
        for (Object[] row : tiers) {
            String username = (String) row[0];
            User seller = register(username, (String) row[1]);
            created.add(seller);
            paymentService.rechargeNow(seller.getId(), new BigDecimal("100.00"), UUID.randomUUID().toString());
            BigDecimal delta = new BigDecimal((String) row[2]);
            if (delta.signum() < 0) {
                fulfilService.apply(seller.getId(), CreditEvent.EVENT_LIABLE, delta,
                        "DEMO", null, "演示数据：历史判责累计");
            }
            // 每人挂一条同价悬赏，才能在同一个列表里看出排序差异
            publishBounty(seller, "帮抢图书馆座位（" + row[1] + "）",
                    "演示数据：大厅按履约分分档排序，切换「按时间优先」即可看到账号差别。", "10.00");
        }
        // 让买家也掉一次分，演示「同一账号在两个轨上表现不同」
        fulfilService.apply(buyer.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-6"),
                "DEMO", null, "演示数据：作为服务方的一次判责");
        return created;
    }

    /**
     * 结构化评价演示：造四笔独立完成订单再各评一条。
     *
     * <p>不复用已有订单，因为「一人一单只能评一次」——复用同一条会在第二条就撞唯一键，
     * 结果演示库里只有一个评分，最小样本量（4 条）永远达不到，页面只会显示「暂无评分」。
     */
    /**
     * 结构化评价演示。
     *
     * <p>四条必须来自<b>不同买家</b>：同一对买卖双方每自然月只计前 3 次，
     * 一个买家连评四条时第 4 条权重归零，卖家就永远达不到最小样本量、页面只显示「暂无评分」。
     * 这不是要绕开的限制，而是它本来就该拦下的形态。
     */
    private void seedStructuredReviews(List<User> reviewers, User seller) {
        String[][] reviews = {
                {"5", "准时,专业", "按考点整理成思维导图，比自己翻书清楚很多。"},
                {"5", "准时,物超所值", "提前送到，还顺手帮忙拆了外包装。"},
                {"4", "好沟通", "中途发现问题沟通及时，补交版本当天就给了。"},
                {"4", "专业", "内容没问题，就是排版还想再细一点。"},
        };
        int limit = Math.min(reviews.length, reviewers.size());
        for (int index = 0; index < limit; index++) {
            User reviewer = reviewers.get(index);
            String[] row = reviews[index];
            TradeOrder order = publishBountyAndAccept(reviewer, seller,
                    "打印整理课件（评价演示 " + (index + 1) + "）",
                    "演示数据：不同买家各评一条，才能凑满最小样本量。", "8.00");
            orderService.deliver(order.getId(), seller.getId(), onlineDelivery());
            orderService.confirm(order.getId(), reviewer.getId());

            ReviewSubmitReq request = new ReviewSubmitReq();
            request.setScore(Integer.parseInt(row[0]));
            request.setTags(List.of(row[1].split(",")));
            request.setContent(row[2]);
            request.setImages(List.of("/uploads/demo-delivery-seller.svg"));
            reviewService.submit(order.getId(), reviewer.getId(), request);
        }
    }

    /**
     * 达人榜演示：三个接单人各用不同分类完成 4 单并收到评价。
     *
     * <p>四条评价必须来自不同买家：同一对买卖双方每月只计前 3 条，
     * 一个买家连评四条时第 4 条权重归零，达人永远达不到最小样本量、页面只会显示「暂无评分」。
     */
    private void seedTakers(User buyer) {
        Object[][] takers = {
                {"demo_taker1", "跑腿达人", "跑腿", "5", "5", "5", "5"},
                {"demo_taker2", "代取达人", "校园跑腿", "5", "5", "4", "4"},
                {"demo_taker3", "打印达人", "设计制作", "4", "4", "4", "4"},
        };
        for (Object[] row : takers) {
            User taker = register((String) row[0], (String) row[1]);
            paymentService.rechargeNow(taker.getId(), new BigDecimal("50.00"), UUID.randomUUID().toString());
            String category = (String) row[2];
            for (int index = 3; index < row.length; index++) {
                User reviewer = register(row[0] + "_buyer" + index, "演示买家" + index);
                paymentService.rechargeNow(reviewer.getId(), new BigDecimal("20.00"), UUID.randomUUID().toString());
                TradeOrder order = publishBountyAndAccept(reviewer, taker,
                        category + "演示 " + (index - 2), "演示数据：达人榜的成交分类。", "8.00", category);
                orderService.deliver(order.getId(), taker.getId(), onlineDelivery());
                orderService.confirm(order.getId(), reviewer.getId());
                ReviewSubmitReq request = new ReviewSubmitReq();
                request.setScore(Integer.parseInt((String) row[index]));
                request.setTags(List.of("准时"));
                request.setContent("演示数据：达人榜评价 " + (index - 2));
                reviewService.submit(order.getId(), reviewer.getId(), request);
            }
        }

        // 一条待接的定向邀请，演示「收到的邀请」与实时通知
        User invitee = userRepository.findByUsername("demo_taker1").orElseThrow();
        InviteReq invite = new InviteReq();
        invite.setInviteeId(invitee.getId());
        invite.setTitle("帮我取一次快递（定向邀请演示）");
        invite.setDescription("演示数据：只有被邀请的达人能接这条悬赏。");
        invite.setPrice(new BigDecimal("10.00"));
        invite.setCategory("跑腿");
        invite.setDeadline(LocalDateTime.now().plusDays(2));
        postService.publishInvite(buyer.getId(), invite, UUID.randomUUID());
    }

    /**
     * 给陪审员造「已完成的服务订单」。走的是真实链路：开店铺 → 挂服务 → 排档期 → 陪跑账号买 → 交付 → 确认。
     *
     * <p>必须<b>先开店再挂服务</b>：S8 之后发布服务要求 APPROVED 服务者，顺序反了会直接抛
     * 「发布技能服务需要先申请成为校内服务者」。
     *
     * <p>每个帖子排两个档期：第一个被这一单买走，第二个留着——大厅与店铺页要展示
     * 「最近可约」，全是已售罄的档期等于演示一个不能约的服务。
     */
    private void seedCompletedOrders(User escort, User juror, int jurorIndex) {
        for (int i = 0; i < MIN_COMPLETED_PER_JUROR; i++) {
            String[] row = SERVICE_CATALOG[(jurorIndex - 1 + i) % SERVICE_CATALOG.length];
            openShop(juror, row[3]);
            ServicePublishReq request = new ServicePublishReq();
            request.setTitle(row[0]);
            request.setDescription("演示数据：校内长期服务，按档期预约成交。");
            request.setPrice(new BigDecimal(row[2]));
            request.setCategory(row[1]);
            TradePost post = postService.publishService(juror.getId(), request);

            SlotView booked = slotService.create(post.getId(), juror.getId(), slotRequest(i + 1));
            slotService.create(post.getId(), juror.getId(), slotRequest(i + 8));

            TradeOrder order = orderService.buy(post.getId(), escort.getId(), booked.id());
            orderService.deliver(order.getId(), juror.getId(), onlineDelivery());
            orderService.confirm(order.getId(), escort.getId());
        }
    }

    /**
     * 开店。
     *
     * <p>这里是全篇唯一一处直接写表的地方，理由与 2026-12-01 迁移对存量服务的处理一致：
     * 自动初筛要求「3 条有效评价或 5 笔完成单」，而演示陪审员正是<b>为了拿到完成单</b>
     * 才需要先开店——这是一个只属于冷启动数据的先有鸡还是先有蛋的问题。
     * 业务链路上没有任何一条路能绕开它，所以只在播种器里直接写资格记录，
     * 且不触碰钱包与订单（那两样仍然全部走真实服务）。
     */
    private void openShop(User provider, String shopName) {
        if (providerRepository.findByUserId(provider.getId()).isPresent()) {
            return;
        }
        ServiceProvider shop = new ServiceProvider();
        shop.setUserId(provider.getId());
        shop.setStatus(ServiceProviderStatus.APPROVED);
        shop.setShopName(shopName);
        shop.setShopIntro("演示数据：校内长期服务，可按档期预约。");
        shop.setApplyReason("演示数据：校内服务者");
        shop.setSnapshotCreditScore(new BigDecimal("4.00"));
        shop.setSnapshotFulfilPoints(new BigDecimal("12.0"));
        shop.setAppliedAt(LocalDateTime.now());
        shop.setReviewedAt(LocalDateTime.now());
        shop.setReviewComment("演示数据：审核通过");
        providerRepository.save(shop);
    }

    /** 未来某个下午的两小时。按天错开，避免同一服务者的档期重叠 */
    private SlotCreateReq slotRequest(int daysAhead) {
        LocalDateTime start = LocalDateTime.now().plusDays(daysAhead)
                .withHour(14).withMinute(0).withSecond(0).withNano(0);
        SlotCreateReq request = new SlotCreateReq();
        request.setStartAt(start);
        request.setEndAt(start.plusHours(2));
        return request;
    }

    private TradePost publishBounty(User buyer, String title, String description, String price) {
        return publishBounty(buyer, title, description, price, "跑腿");
    }

    private TradePost publishBounty(User buyer, String title, String description, String price, String category) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription(description);
        request.setPrice(new BigDecimal(price));
        request.setCategory(category);
        request.setDeadline(LocalDateTime.now().plusDays(3));
        return postService.publish(buyer.getId(), request, UUID.randomUUID());
    }

    private TradeOrder publishBountyAndAccept(User buyer, User seller, String title, String description, String price) {
        return publishBountyAndAccept(buyer, seller, title, description, price, "跑腿");
    }

    private TradeOrder publishBountyAndAccept(User buyer, User seller, String title, String description,
                                              String price, String category) {
        TradePost post = publishBounty(buyer, title, description, price, category);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow(() -> new IllegalStateException("发布悬赏后未生成订单"));
        return orderService.accept(pending.getId(), seller.getId());
    }

    private DisputeCase openDemoCase(TradeOrder order, User buyer, User seller) {
        DisputeCase dispute = disputeCaseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.MISMATCH, DamageLevel.MINOR,
                        "交付格式与约定不符", SubReasonCode.MINOR_DIFF, ImpactScope.PARTIAL_ITEM,
                        RemedyType.PARTIAL_REFUND));
        disputeCaseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "订单要求可编辑文档，实际收到的是图片。", null));
        // 演示图随 jar 打包，由 WebMvcConfig 的 /uploads/** 兜底映射提供：
        // 举证在双端直接以图片展示，不再需要点开附件
        disputeCaseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.CHAT, null, "/uploads/demo-chat-buyer.svg"));
        disputeCaseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.IMAGE, null, "/uploads/demo-post-detail.svg"));
        disputeCaseService.submitEvidence(dispute.getId(), seller.getId(),
                new EvidenceReq(EvidenceType.IMAGE, null, "/uploads/demo-delivery-seller.svg"));
        return dispute;
    }

    private DeliverReq onlineDelivery() {
        return new DeliverReq("演示数据：已按要求完成交付",
                List.of("/uploads/demo-delivery-seller.svg"));
    }

    /**
     * S7 演示数据：大厅五档 30 条、二票案件、邀请五态、订阅与每日汇总。
     *
     * <p>全部资金动作都在<b>新账号</b>上发生（{@code demo_inviter} 与 {@code demo_case_buyer}），
     * 不碰演示主账号的钱包：那份余额被验收用例逐位断言，
     * 让主账号参与新演示会让「397.00 / 105.00」这种数字变成偶发失败。
     */
    private void seedS7Demo(User seller) {
        String[] categories = {"跑腿", "设计制作", "学习辅导", "生活互助", "物品借用"};
        String[] prices = {"5.00", "10.00", "15.00", "20.00", "10.00"};
        String[] tierNames = {"demo_trusted", "demo_normal", "demo_watch", "demo_tight", "demo_blocked"};
        for (String tierName : tierNames) {
            User tierSeller = userRepository.findByUsername(tierName).orElse(null);
            if (tierSeller == null) {
                continue;
            }
            for (int index = 2; index <= 6; index++) {
                int slot = index - 2;
                publishBounty(tierSeller, "演示大厅 " + index + "（" + categories[slot] + "）",
                        "演示数据：用于大厅分页、金额区间与分类筛选。", prices[slot], categories[slot]);
            }
        }

        // 二票案件：单边未达 3 票，必须继续投票——这是「2:1 不定案」的现场版
        User caseBuyer = register("demo_case_buyer", "二票案件买家");
        paymentService.rechargeNow(caseBuyer.getId(), new BigDecimal("20.00"), UUID.randomUUID().toString());
        TradeOrder twoVoteOrder = publishBountyAndAccept(caseBuyer, seller,
                "小法庭二票演示", "演示数据：只有两票，单边未达三票。", "5.00");
        DisputeCase twoVoteCase = openDemoCase(twoVoteOrder, caseBuyer, seller);
        juryService.openVoting(twoVoteCase.getId());
        for (int index = 1; index <= 2; index++) {
            juryService.vote(twoVoteCase.getId(), juror(index).getId(), PartyRole.BUYER,
                    "演示数据：证据指向交付与约定不符（仅两票，未定案）。");
        }

        // 邀请五态各一条 + 一条屏蔽关系。发布者用独立账号，避免动到主账号余额
        User inviter = register("demo_inviter", "邀请演示");
        paymentService.rechargeNow(inviter.getId(), new BigDecimal("200.00"), UUID.randomUUID().toString());
        postService.publishInvite(inviter.getId(), inviteRequest(1, "待回应"), UUID.randomUUID());
        TradePost accepted = postService.publishInvite(inviter.getId(), inviteRequest(2, "已接受"), UUID.randomUUID());
        orderService.accept(orderOf(accepted).getId(), juror(2).getId());
        TradePost rejected = postService.publishInvite(inviter.getId(), inviteRequest(3, "已拒绝"), UUID.randomUUID());
        inviteService.reject(orderOf(rejected).getId(), juror(3).getId(), true);
        TradePost expired = postService.publishInvite(inviter.getId(), inviteRequest(4, "已过期"), UUID.randomUUID());
        jdbcTemplate.update("update trade_post set invite_expire_at = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), expired.getId());
        inviteService.expireByPostId(expired.getId(), LocalDateTime.now());
        TradePost withdrawn = postService.publishInvite(inviter.getId(), inviteRequest(5, "已撤回"), UUID.randomUUID());
        inviteService.withdraw(orderOf(withdrawn).getId(), inviter.getId());

        // 订阅：一条命中后合并成汇总，演示每日上限；另一条演示「只按分类」
        User subscriber = juror(1);
        subscriptionService.create(subscriber.getId(), "订阅演示", null, null);
        subscriptionService.create(subscriber.getId(), null, "跑腿", new BigDecimal("5.00"));
        for (int index = 1; index <= 6; index++) {
            publishBounty(inviter, "订阅演示公告 " + index,
                    "演示数据：命中订阅，超过每日上限后合并为一条汇总。", "5.00", "其他");
        }
    }

    private User juror(int index) {
        return userRepository.findByUsername("demo_juror" + index)
                .orElseThrow(() -> new IllegalStateException("缺少演示陪审员 demo_juror" + index));
    }

    private InviteReq inviteRequest(int jurorIndex, String label) {
        InviteReq request = new InviteReq();
        request.setInviteeId(juror(jurorIndex).getId());
        request.setTitle("定向邀请演示（" + label + "）");
        request.setDescription("演示数据：邀请状态机五种去向之一。");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private TradeOrder orderOf(TradePost post) {
        return orderRepository.findByPostId(post.getId())
                .orElseThrow(() -> new IllegalStateException("定向帖缺少订单：" + post.getId()));
    }

    private User register(String username, String nickname) {
        return userService.register(username, PASSWORD, PASSWORD, nickname);
    }

    /** 播完把关键数字打出来，答辩前扫一眼日志就知道数据齐不齐。 */
    private void report() {
        userRepository.findByUsername(BUYER).ifPresent(buyer -> {
            var wallet = walletService.getOrCreate(buyer.getId());
            log.info("演示账号就绪：{} / {} / demo_juror1..{} / {}，初始密码 {}",
                    BUYER, SELLER, JUROR_COUNT, ESCORT, PASSWORD);
            log.info("买家钱包：可用 {} 冻结 {}", wallet.getBalance().toPlainString(), wallet.getFrozen().toPlainString());
            log.info("演示入口：#/login 登录 {}，管理端用 admin 账号查看争议案件与资金监管", BUYER);
        });
    }
}

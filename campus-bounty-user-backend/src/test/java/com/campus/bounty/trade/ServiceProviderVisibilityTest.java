package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.provider.ServiceProvider;
import com.campus.bounty.provider.ServiceProviderRepository;
import com.campus.bounty.provider.ServiceProviderStatus;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.search.SearchService;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.trade.dto.UpdatePostReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.jpa.repository.Query;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 未认证服务者的服务必须从所有买家入口消失。
 *
 * <p>发布链路本来就有 requireApproved，但那只挡住「新建」。服务者被暂停后如果帖子因为
 * 任何原因没有一起关掉（状态漂移、历史数据、并发窗口），大厅与搜索仍会把服务摆出来、
 * 详情仍可打开，买家点进去才发现买不了。这组用例直接把店铺状态改成 SUSPENDED
 * 而不碰帖子，逐个人口验证「未认证 = 不存在」。
 */
@SpringBootTest
@ActiveProfiles("test")
class ServiceProviderVisibilityTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradePostRepository postRepository;
    @Autowired ServiceProviderRepository providerRepository;
    @Autowired ServiceSlotService slotService;
    @Autowired SearchService searchService;
    @Autowired UserService userService;
    @Autowired WalletService walletService;

    @Test
    void suspended_provider_service_disappears_from_hall_facets_and_search() {
        User provider = register("visibility_provider");
        walletService.recharge(provider.getId(), new BigDecimal("50.00"));
        TradePost post = publishService(provider, "18.00");
        String keyword = "visibility" + SEQUENCE.incrementAndGet();
        post.setTitle(keyword + " 配音服务");
        postRepository.save(post);
        ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2);
        long studyFacetsBefore = studyFacetCount();
        suspend(provider);

        // 大厅两种排序
        for (String sort : List.of("rank", "time")) {
            var page = postService.hallPage(PostType.SERVICE, null, null, null, null, sort, null, 50);
            assertFalse(page.items().stream().anyMatch(item -> item.getId().equals(post.getId())),
                    "sort=" + sort + " 的大厅仍展示了未认证服务");
        }
        // 旧数组入口
        assertFalse(postService.hall(PostType.SERVICE, null, null).stream()
                        .anyMatch(item -> item.getId().equals(post.getId())),
                "旧大厅接口仍展示了未认证服务");

        // 分类计数必须与列表同口径，否则「分类 3 条点进去 2 条」
        assertEquals(studyFacetsBefore - 1, studyFacetCount(), "分类计数没有随服务一起减少");

        // 全站搜索两条排序
        for (String sort : new String[]{"relevance", "time"}) {
            var search = searchService.search(keyword, sort, 20, null, null);
            assertFalse(search.tradePosts().items().stream().anyMatch(item -> item.getId().equals(post.getId())),
                    "搜索 sort=" + sort + " 仍返回未认证服务");
        }
    }

    @Test
    void suspended_provider_service_detail_edit_and_buy_are_rejected() {
        User provider = register("visibility_detail_provider");
        User buyer = register("visibility_detail_buyer");
        walletService.recharge(provider.getId(), new BigDecimal("50.00"));
        walletService.recharge(buyer.getId(), new BigDecimal("50.00"));
        TradePost post = publishService(provider, "18.00");
        Long slotId = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2).id();
        suspend(provider);

        long ordersBefore = orderService.ordersAsBuyer(buyer.getId()).size();
        BizException detail = assertThrows(BizException.class, () -> postService.detail(post.getId()));
        assertTrue(detail.getMessage().contains("未开放"), detail.getMessage());

        BizException update = assertThrows(BizException.class,
                () -> postService.update(post.getId(), provider.getId(), updateRequest("18.00")));
        assertTrue(update.getMessage().contains("服务者资格"), update.getMessage());

        BizException buy = assertThrows(BizException.class,
                () -> orderService.buy(post.getId(), buyer.getId(), slotId));
        assertTrue(buy.getMessage().contains("不可接受预约"), buy.getMessage());
        assertEquals(ordersBefore, orderService.ordersAsBuyer(buyer.getId()).size(), "未认证服务不能被下单");
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));

        assertTrue(slotService.bookableSlots(post.getId()).isEmpty(), "未认证服务不应再暴露可约档期");
    }

    @Test
    void unapproved_provider_does_not_hide_their_bounties() {
        User user = register("visibility_bounty_user");
        walletService.recharge(user.getId(), new BigDecimal("50.00"));
        TradePost bounty = publishBounty(user, "visibility" + SEQUENCE.incrementAndGet());
        ProviderFixtures.openShop(providerRepository, user.getId());
        suspend(user);

        assertTrue(postService.hallPage(PostType.BOUNTY, null, null, null, null, "rank", null, 50).items()
                        .stream().anyMatch(item -> item.getId().equals(bounty.getId())),
                "认证门槛只约束服务，悬赏不受影响");
    }

    @Test
    void every_hall_and_search_query_filters_unapproved_providers() {
        Set<String> guarded = Set.of("search", "searchRanked", "searchRankedPage", "searchTimePage",
                "facets", "searchRelevance", "searchRecent");
        for (String name : guarded) {
            Optional<Method> method = Arrays.stream(TradePostRepository.class.getDeclaredMethods())
                    .filter(candidate -> candidate.getName().equals(name))
                    .filter(candidate -> candidate.getAnnotation(Query.class) != null)
                    .findFirst();
            assertTrue(method.isPresent(), name + " 缺少 @Query 方法");
            String jpql = method.get().getAnnotation(Query.class).value();
            assertTrue(jpql.contains("ServiceProviderStatus.APPROVED"),
                    name + " 没有过滤未认证服务者：" + jpql);
        }
    }

    // ---------------------------------------------------------------- helpers

    private long studyFacetCount() {
        return postService.facets(PostType.SERVICE, null, null, null).stream()
                .filter(facet -> "学习辅导".equals(facet.category()))
                .mapToLong(com.campus.bounty.trade.dto.HallFacetView::count)
                .findFirst().orElse(0L);
    }

    private void suspend(User provider) {
        ServiceProvider shop = providerRepository.findByUserId(provider.getId()).orElseThrow();
        shop.setStatus(ServiceProviderStatus.SUSPENDED);
        providerRepository.save(shop);
    }

    private TradePost publishService(User provider, String price) {
        ProviderFixtures.openShop(providerRepository, provider.getId());
        ServicePublishReq request = new ServicePublishReq();
        request.setTitle("批量配乐配音");
        request.setDescription("visibility 用例使用");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习辅导");
        return postService.publishService(provider.getId(), request);
    }

    private TradePost publishBounty(User user, String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("悬赏不受认证门槛影响");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(user.getId(), request, UUID.randomUUID());
    }

    private UpdatePostReq updateRequest(String price) {
        UpdatePostReq request = new UpdatePostReq();
        request.setTitle("批量配乐配音");
        request.setDescription("visibility 用例使用");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习");
        return request;
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "可见性测试");
    }
}
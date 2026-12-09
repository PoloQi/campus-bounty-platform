package com.campus.bounty.provider;

import com.campus.bounty.common.BizException;
import com.campus.bounty.provider.dto.ProviderUpdateReq;
import com.campus.bounty.provider.dto.ProviderView;
import com.campus.bounty.provider.dto.StoreView;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 店铺封面。
 *
 * <p>封面是公开页面上的一块大图，只能指向上传接口产出的 {@code /uploads/} 路径：
 * 允许外部 URL 等于让店铺页变成任意图片的代理，允许带 {@code ..} 的路径等于把上传目录
 * 当成文件系统入口。这组用例守住「只存平台内的相对路径」这一条。
 */
@SpringBootTest
@ActiveProfiles("test")
class ServiceProviderCoverTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired ServiceProviderService providerService;
    @Autowired ServiceProviderRepository providerRepository;
    @Autowired UserService userService;

    @Test
    void approved_provider_can_set_a_platform_cover_and_see_it_everywhere() {
        User provider = provider("cover_set");

        ProviderView view = providerService.updateShop(provider.getId(), update("/uploads/my-cover.jpg", null));

        assertEquals("/uploads/my-cover.jpg", view.coverUrl());
        StoreView store = providerService.store(provider.getId());
        assertEquals("/uploads/my-cover.jpg", store.coverUrl());
        assertEquals("/uploads/my-cover.jpg",
                providerRepository.findByUserId(provider.getId()).orElseThrow().getCoverUrl());
    }

    @Test
    void omitting_cover_keeps_the_existing_one_and_blank_clears_it() {
        User provider = provider("cover_keep");
        providerService.updateShop(provider.getId(), update("/uploads/first.png", null));

        // 老客户端只提交店铺名：不能顺手把封面清掉
        ProviderView kept = providerService.updateShop(provider.getId(), update(null, "改个店名"));
        assertEquals("/uploads/first.png", kept.coverUrl());
        assertEquals("改个店名", kept.shopName());

        ProviderView cleared = providerService.updateShop(provider.getId(), update("", null));
        assertNull(cleared.coverUrl(), "提交空串表示主动恢复默认封面");
    }

    @Test
    void covers_outside_the_platform_upload_path_are_rejected() {
        User provider = provider("cover_reject");

        for (String bad : new String[]{"https://evil.example/x.png", "/uploads/../secret.png",
                "/uploads/a b.png", "uploads/x.png"}) {
            BizException error = assertThrows(BizException.class,
                    () -> providerService.updateShop(provider.getId(), update(bad, null)),
                    "应当拒绝：" + bad);
            assertTrue(error.getMessage().contains("封面"), error.getMessage());
        }
        assertNull(providerRepository.findByUserId(provider.getId()).orElseThrow().getCoverUrl(),
                "被拒绝的地址不能落库");
    }

    @Test
    void pending_provider_cannot_change_the_cover() {
        User candidate = userService.register("cover_pending_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "封面测试");
        ServiceProvider pending = new ServiceProvider();
        pending.setUserId(candidate.getId());
        pending.setStatus(ServiceProviderStatus.PENDING);
        pending.setShopName("待审小店");
        providerRepository.save(pending);

        assertThrows(BizException.class,
                () -> providerService.updateShop(candidate.getId(), update("/uploads/x.png", null)));
    }

    private ProviderUpdateReq update(String coverUrl, String shopName) {
        ProviderUpdateReq request = new ProviderUpdateReq();
        request.setShopName(shopName == null ? "封面小铺" : shopName);
        request.setCoverUrl(coverUrl);
        return request;
    }

    private User provider(String prefix) {
        User user = userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "封面测试");
        ProviderFixtures.openShop(providerRepository, user.getId());
        return user;
    }
}
package com.campus.bounty.provider;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.provider.dto.ProviderApplyReq;
import com.campus.bounty.provider.dto.ProviderUpdateReq;
import com.campus.bounty.provider.dto.ProviderView;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.provider.dto.StoreView;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用户端的服务者入口。
 *
 * <p>路径放在 {@code /api/trade} 下而不是新建 {@code /api/provider}：
 * 服务者与悬赏共用同一套交易、资金与评价，前端也因此不需要为「服务者相关接口」
 * 再配一套鉴权与错误处理。
 */
@RestController
@RequestMapping("/api/trade/providers")
@RequiredArgsConstructor
public class ServiceProviderController {
    private final ServiceProviderService providerService;
    private final ServiceSlotService slotService;

    /** 我的状态 + 店铺资料 + 初筛缺口。未申请也能调，用于渲染「去申请」的入口 */
    @GetMapping("/me")
    public ApiResponse<ProviderView> me() {
        return ApiResponse.ok(providerService.me(CurrentUser.id()));
    }

    @PostMapping("/apply")
    public ApiResponse<ProviderView> apply(@Valid @RequestBody ProviderApplyReq request) {
        return ApiResponse.ok(providerService.apply(CurrentUser.id(), request));
    }

    @PutMapping("/me")
    public ApiResponse<ProviderView> updateShop(@Valid @RequestBody ProviderUpdateReq request) {
        return ApiResponse.ok(providerService.updateShop(CurrentUser.id(), request));
    }

    /**
     * 我的全部档期，按服务帖分组。
     *
     * <p>服务者中心的「档期管理」要一屏看完全部服务的时间安排；
     * 逐个帖子去拉会变成「先列服务、再为每个服务发一次请求」。
     */
    @GetMapping("/me/slots")
    public ApiResponse<Map<Long, List<SlotView>>> mySlots() {
        return ApiResponse.ok(slotService.slotsGroupedByPost(CurrentUser.id()));
    }

    /** 店铺主页：资料 + 信用/履约 + 在售服务 */
    @GetMapping("/{userId}")
    public ApiResponse<StoreView> store(@PathVariable Long userId) {
        return ApiResponse.ok(providerService.store(userId));
    }
}

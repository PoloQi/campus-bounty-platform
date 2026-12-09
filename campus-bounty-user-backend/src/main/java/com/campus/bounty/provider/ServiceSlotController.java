package com.campus.bounty.provider;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.provider.dto.SlotUpdateReq;
import com.campus.bounty.provider.dto.SlotView;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 服务档期。
 *
 * <p>同一个 GET 兼顾两种读者：买家看「还能约哪几个」，服务者看「哪些被约走了」。
 * 用 {@code mine=true} 区分而不是开两条路径，是因为两者返回的是同一个资源，
 * 差别只在可见范围——服务者能看到自己的全部档期，别人只能看到可约的那几个。
 */
@RestController
@RequestMapping("/api/trade/services/{postId}/slots")
@RequiredArgsConstructor
public class ServiceSlotController {
    private final ServiceSlotService slotService;

    @GetMapping
    public ApiResponse<List<SlotView>> slots(@PathVariable Long postId,
            @RequestParam(required = false, defaultValue = "false") boolean mine) {
        if (mine) {
            return ApiResponse.ok(slotService.slotsOfPost(postId, CurrentUser.id()));
        }
        return ApiResponse.ok(slotService.bookableSlots(postId));
    }

    @PostMapping
    public ApiResponse<SlotView> create(@PathVariable Long postId,
            @Valid @RequestBody SlotCreateReq request) {
        return ApiResponse.ok(slotService.create(postId, CurrentUser.id(), request));
    }

    /** 关闭未成交档期。已成交的档期只能由买家取消订单后释放 */
    @DeleteMapping("/{slotId}")
    public ApiResponse<Void> close(@PathVariable Long postId, @PathVariable Long slotId) {
        slotService.close(postId, slotId, CurrentUser.id());
        return ApiResponse.ok();
    }

    /** 调整未成交档期的时间：排错了、同学改约、临时有事，都走这一条 */
    @PutMapping("/{slotId}")
    public ApiResponse<SlotView> reschedule(@PathVariable Long postId, @PathVariable Long slotId,
            @Valid @RequestBody SlotUpdateReq request) {
        return ApiResponse.ok(slotService.reschedule(postId, slotId, CurrentUser.id(), request));
    }

    /**
     * 重新开放已关闭的档期。
     *
     * <p>用 POST 而不是把状态塞进 PUT：这是「执行一个动作」，不是「把某个字段设成某个值」，
     * 状态从 CLOSED 回到 OPEN 还要过时间与重叠两道检查，PUT 表达不了这些前置条件。
     */
    @PostMapping("/{slotId}/reopen")
    public ApiResponse<SlotView> reopen(@PathVariable Long postId, @PathVariable Long slotId) {
        return ApiResponse.ok(slotService.reopen(postId, slotId, CurrentUser.id()));
    }
}

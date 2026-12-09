package com.campus.bounty.trade;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.DeliveryView;
import com.campus.bounty.trade.dto.ExtendDeadlineReq;
import com.campus.bounty.trade.dto.HallFacetView;
import com.campus.bounty.trade.dto.HallPageView;
import com.campus.bounty.trade.dto.InviteQuotaView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.trade.dto.OrderDetailView;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.trade.dto.ServiceBuyReq;
import com.campus.bounty.trade.dto.UpdatePostReq;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/trade")
@RequiredArgsConstructor
public class TradeController {
    private static final Pattern REQUEST_ID = Pattern.compile(
            "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    private final TradePostService postService;
    private final TradeOrderService orderService;
    private final AppealService appealService;
    private final InviteService inviteService;
    private final RefundClaimService refundClaimService;

    @PostMapping("/posts")
    public ResponseEntity<ApiResponse<Long>> publish(@Valid @RequestBody PublishReq request,
            @RequestHeader(name = "Idempotency-Key", required = false) String requestId) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.fail(40000, "发布悬赏必须带有效的 Idempotency-Key（UUID）"));
        }
        return ResponseEntity.ok(ApiResponse.ok(postService.publish(CurrentUser.id(), request,
                UUID.fromString(requestId)).getId()));
    }

    @PostMapping("/services")
    public ApiResponse<Long> publishService(@Valid @RequestBody ServicePublishReq request) {
        return ApiResponse.ok(postService.publishService(CurrentUser.id(), request).getId());
    }

    /** 定向邀请：与发布悬赏同款幂等要求，返回新建帖子的 id */
    @PostMapping("/invites")
    public ResponseEntity<ApiResponse<Long>> invite(@Valid @RequestBody InviteReq request,
            @RequestHeader(name = "Idempotency-Key", required = false) String requestId) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.fail(40000, "发布邀请必须带有效的 Idempotency-Key（UUID）"));
        }
        return ResponseEntity.ok(ApiResponse.ok(postService.publishInvite(CurrentUser.id(), request,
                UUID.fromString(requestId)).getId()));
    }

    @GetMapping("/invites/mine")
    public ApiResponse<List<InviteView>> mineInvites(
            @RequestParam(required = false, defaultValue = "received") String box) {
        return ApiResponse.ok(inviteService.inbox(CurrentUser.id(), box));
    }

    /** 今日邀请配额：把「还剩几次」说清楚，比只回一句「已达上限」有用 */
    @GetMapping("/invites/quota")
    public ApiResponse<InviteQuotaView> inviteQuota() {
        return ApiResponse.ok(inviteService.quota(CurrentUser.id()));
    }

    /** 被邀请人打开邀请。重复打开不刷新首次已读时刻 */
    @PostMapping("/invites/posts/{postId}/read")
    public ApiResponse<Void> readInvite(@PathVariable Long postId) {
        inviteService.markRead(postId, CurrentUser.id());
        return ApiResponse.ok();
    }

    @PostMapping("/invites/orders/{orderId}/reject")
    public ApiResponse<Void> rejectInvite(@PathVariable Long orderId,
                                          @RequestBody(required = false) RejectInviteReq request) {
        inviteService.reject(orderId, CurrentUser.id(), request != null && Boolean.TRUE.equals(request.block()));
        return ApiResponse.ok();
    }

    record RejectInviteReq(Boolean block) {
    }

    @PostMapping("/invites/orders/{orderId}/withdraw")
    public ApiResponse<Void> withdrawInvite(@PathVariable Long orderId) {
        inviteService.withdraw(orderId, CurrentUser.id());
        return ApiResponse.ok();
    }

    /** 发布者在无人接单前修改悬赏/服务；悬赏赏金按差额多退少补 */
    @PutMapping("/posts/{id}")
    public ApiResponse<PostView> updatePost(@PathVariable Long id,
                                            @Valid @RequestBody UpdatePostReq request) {
        return ApiResponse.ok(postService.update(id, CurrentUser.id(), request));
    }

    @GetMapping("/posts")
    public ApiResponse<List<TradePost>> hall(
            @RequestParam(required = false) PostType type,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "rank") String sort) {
        return ApiResponse.ok(postService.hall(type, category, keyword, sort));
    }

    /**
     * 大厅分页。与 {@code GET /posts} 并存：旧接口按数组返回，首页与管理脚本都还依赖它，
     * 这个迭代只让大厅自己迁移，不顺手改其他页面。
     */
    @GetMapping("/hall")
    public ApiResponse<HallPageView> hallPage(
            @RequestParam(required = false) PostType type,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(required = false, defaultValue = "rank") String sort,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) Integer page) {
        return ApiResponse.ok(postService.hallPage(type, category, keyword, minPrice, maxPrice, sort, cursor, size, page));
    }

    /** 分类计数：一条聚合查询，避免前端「再拉一次全量自己数」 */
    @GetMapping("/posts/facets")
    public ApiResponse<List<HallFacetView>> facets(
            @RequestParam(required = false) PostType type,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice) {
        return ApiResponse.ok(postService.facets(type, keyword, minPrice, maxPrice));
    }

    @GetMapping("/posts/{id}")
    public ApiResponse<PostView> detail(@PathVariable Long id) {
        return ApiResponse.ok(postService.detailForViewer(id, CurrentUser.id()));
    }

    /**
     * 购买服务。请求体必带 {@code slotId}——买的是「哪个时段」，不是一个模糊的服务。
     *
     * <p>包体声明为可选是为了留住「旧客户端没有包体」这种情况：它仍会被拒绝，
     * 但拿到的是一句「请选择可预约的时段」，而不是一条 400 的框架报错。
     */
    @PostMapping("/posts/{postId}/buy")
    public ResponseEntity<ApiResponse<TradeOrder>> buy(@PathVariable Long postId,
            @RequestBody(required = false) ServiceBuyReq request,
            @RequestHeader(name = "Idempotency-Key", required = false) String requestId) {
        if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.fail(40000, "下单请求必须带有效的 Idempotency-Key（UUID）"));
        }
        return ResponseEntity.ok(ApiResponse.ok(orderService.buy(postId, CurrentUser.id(),
                request == null ? null : request.getSlotId(),
                request == null ? null : request.getItemCount(),
                UUID.fromString(requestId))));
    }

    @GetMapping("/orders/{id}")
    public ApiResponse<OrderDetailView> orderDetail(@PathVariable Long id) {
        return ApiResponse.ok(orderService.detailForParticipant(id, CurrentUser.id()));
    }

    @PostMapping("/orders/{id}/accept")
    public ApiResponse<TradeOrder> accept(@PathVariable Long id) {
        return ApiResponse.ok(orderService.accept(id, CurrentUser.id()));
    }

    @PostMapping("/orders/{id}/extend")
    public ApiResponse<TradeOrder> extend(@PathVariable Long id, @Valid @RequestBody ExtendDeadlineReq request) {
        return ApiResponse.ok(orderService.extendDeadline(id, CurrentUser.id(), request.deadline()));
    }

    @PostMapping("/orders/{id}/deliver")
    public ApiResponse<TradeOrder> deliver(@PathVariable Long id, @Valid @RequestBody DeliverReq request) {
        return ApiResponse.ok(orderService.deliver(id, CurrentUser.id(), request));
    }

    @GetMapping("/orders/{id}/delivery")
    public ApiResponse<DeliveryView> delivery(@PathVariable Long id) {
        return ApiResponse.ok(orderService.deliveryView(id, CurrentUser.id()));
    }

    @PostMapping("/orders/{id}/confirm")
    public ApiResponse<TradeOrder> confirm(@PathVariable Long id) {
        return ApiResponse.ok(orderService.confirm(id, CurrentUser.id()));
    }

    /** reason 可选：老客户端不带包体仍可取消，新客户端带上原因便于统计与核对 */
    @PostMapping("/orders/{id}/cancel")
    public ApiResponse<TradeOrder> cancel(@PathVariable Long id,
                                          @RequestBody(required = false) CancelReq request) {
        return ApiResponse.ok(orderService.cancel(id, CurrentUser.id(),
                request == null ? null : request.reason()));
    }

    record CancelReq(String reason) {}

    /** 旧申诉入口保留兼容，但同样要先协商：换个接口名不该绕过业务顺序 */
    @PostMapping("/orders/{id}/appeal")
    public ApiResponse<Appeal> appeal(@PathVariable Long id, @RequestBody AppealRequest request) {
        refundClaimService.assertNegotiatedBeforeCase(id, CurrentUser.id(), CaseType.APPEAL);
        return ApiResponse.ok(appealService.open(id, CurrentUser.id(), request.reason()));
    }

    @PostMapping("/appeals/{id}/withdraw")
    public ApiResponse<Appeal> withdrawAppeal(@PathVariable Long id) {
        return ApiResponse.ok(appealService.withdraw(id, CurrentUser.id()));
    }

    @GetMapping("/orders/{id}/appeal")
    public ApiResponse<Appeal> latestAppeal(@PathVariable Long id) {
        return ApiResponse.ok(appealService.viewLatest(id, CurrentUser.id()));
    }

    record AppealRequest(String reason) {}

    @GetMapping("/orders/mine")
    public ApiResponse<Map<String, Object>> mineOrders() {
        Long userId = CurrentUser.id();
        return ApiResponse.ok(Map.of(
                "asBuyer", orderService.ordersAsBuyer(userId),
                "asSeller", orderService.ordersAsSeller(userId),
                "published", postService.hallMine(userId)));
    }
}

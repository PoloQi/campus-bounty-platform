package com.campus.bounty.review;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.review.dto.ReviewAppealReq;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.review.dto.ReviewTextReq;
import com.campus.bounty.review.dto.ReviewView;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class ReviewController {
    private final ReviewService reviewService;
    private final ReviewAppealService reviewAppealService;

    @PostMapping
    public ApiResponse<Long> review(@Valid @RequestBody ReviewSubmitReq request) {
        return ApiResponse.ok(reviewService.submit(request.getOrderId(), CurrentUser.id(), request).getId());
    }

    @PostMapping("/{id}/append")
    public ApiResponse<Long> append(@PathVariable Long id, @RequestBody ReviewTextReq request) {
        return ApiResponse.ok(reviewService.append(id, CurrentUser.id(), request.getContent()).getId());
    }

    @PostMapping("/{id}/reply")
    public ApiResponse<Long> reply(@PathVariable Long id, @RequestBody ReviewTextReq request) {
        return ApiResponse.ok(reviewService.reply(id, CurrentUser.id(), request.getContent()).getId());
    }

    @PostMapping("/{id}/appeal")
    public ApiResponse<Long> appeal(@PathVariable Long id, @RequestBody ReviewAppealReq request) {
        return ApiResponse.ok(reviewAppealService.apply(id, CurrentUser.id(), request).getId());
    }

    @GetMapping("/user/{userId}")
    public ApiResponse<List<ReviewView>> ofUser(@PathVariable Long userId) {
        return ApiResponse.ok(reviewService.ofUser(userId));
    }

    @GetMapping("/order/{orderId}")
    public ApiResponse<List<ReviewView>> ofOrder(@PathVariable Long orderId) {
        return ApiResponse.ok(reviewService.ofOrder(orderId, CurrentUser.id()));
    }
}

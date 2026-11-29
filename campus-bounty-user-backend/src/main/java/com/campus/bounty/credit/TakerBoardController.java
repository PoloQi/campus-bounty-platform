package com.campus.bounty.credit;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.credit.dto.TakerRowView;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 悬赏达人榜接口。需登录（SecurityConfig 默认策略），与信用主页同一鉴权口径。
 */
@RestController
@RequestMapping("/api/credit")
@RequiredArgsConstructor
public class TakerBoardController {
    private final TakerBoardService takerBoardService;

    /** @param category 选填：只看做过该分类的人。筛选时该分类会排在其擅长分类首位 */
    @GetMapping("/takers")
    public ApiResponse<List<TakerRowView>> takers(@RequestParam(required = false) String category) {
        return ApiResponse.ok(takerBoardService.board(category));
    }
}
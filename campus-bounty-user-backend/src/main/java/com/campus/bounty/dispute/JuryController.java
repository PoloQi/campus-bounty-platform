package com.campus.bounty.dispute;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.dto.JuryTaskView;
import com.campus.bounty.dispute.dto.VoteReq;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/jury")
@RequiredArgsConstructor
public class JuryController {
    private final JuryService juryService;

    /** 我的待审案件。列表里没有票数、没有当事人身份 */
    @GetMapping("/tasks")
    public ApiResponse<List<JuryTaskView>> tasks() {
        return ApiResponse.ok(juryService.myTasks(CurrentUser.id()));
    }

    @PostMapping("/tasks/{id}/vote")
    public ApiResponse<JuryTask> vote(@PathVariable Long id, @RequestBody VoteReq request) {
        if (request.vote() == null) {
            throw new BizException("请选择支持买方还是卖方");
        }
        return ApiResponse.ok(juryService.vote(id, CurrentUser.id(), request.vote(), request.reason()));
    }
}

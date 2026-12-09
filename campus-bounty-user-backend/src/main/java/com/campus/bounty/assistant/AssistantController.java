package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantChatReq;
import com.campus.bounty.assistant.dto.AssistantChatResp;
import com.campus.bounty.assistant.dto.AssistantStatusView;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能助手接口。
 *
 * <p>不加 {@code @Valid}：请求体只有三个字段，其中两个可空，
 * 校验规则（长度、枚举、截断）都写在 Service 里，比一堆注解更容易和数据清洗放在一起读。
 *
 * <p>也不需要改 SecurityConfig：{@code /api/assistant/**} 落在现有
 * {@code anyRequest().authenticated()} 之下，未登录自然拿 401。
 * 这里再补一层「必须是学生」——助手对管理员没有意义，管理端也有自己的面板。
 */
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {
    private final AssistantService assistantService;

    @GetMapping("/status")
    public ApiResponse<AssistantStatusView> status() {
        return ApiResponse.ok(assistantService.status(studentId()));
    }

    @PostMapping("/chat")
    public ApiResponse<AssistantChatResp> chat(@RequestBody(required = false) AssistantChatReq request) {
        return ApiResponse.ok(assistantService.chat(studentId(), request));
    }

    /** 身份只取当前 token；请求体里的任何 userId 都不参与 */
    private Long studentId() {
        Long userId = CurrentUser.id();
        boolean student = SecurityContextHolder.getContext().getAuthentication() != null
                && SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_STUDENT".equals(authority.getAuthority()));
        if (!student) {
            throw new BizException(40300, "智能助手仅对学生账号开放");
        }
        return userId;
    }
}

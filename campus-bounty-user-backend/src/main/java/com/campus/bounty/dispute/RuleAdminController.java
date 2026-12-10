package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.dto.RuleUpdateReq;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端规则库。判责口径由这张表说了算，所以改它必须走审计。
 */
@RestController
@RequestMapping("/api/admin/rules")
@RequiredArgsConstructor
public class RuleAdminController {
    private final AdminService adminService;
    private final RuleAdminService ruleAdminService;

    /** 全部规则（含停用），管理端按争议类型分组展示 */
    @GetMapping
    public ApiResponse<List<RuleCatalog>> list() {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(ruleAdminService.list());
    }

    /** 某条规则的版本变更史，用于回答「当时是按什么比例判的」 */
    @GetMapping("/{code}/history")
    public ApiResponse<List<RuleCatalogHistory>> history(@PathVariable String code) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(ruleAdminService.history(code));
    }

    @PutMapping("/{code}")
    public ApiResponse<RuleCatalog> update(@PathVariable String code, @RequestBody RuleUpdateReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireAdmin(adminId);
        return ApiResponse.ok(ruleAdminService.update(code, request, adminId));
    }
}
